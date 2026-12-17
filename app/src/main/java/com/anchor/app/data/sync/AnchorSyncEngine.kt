package com.anchor.app.data.sync

import android.content.Context
import androidx.work.*
import com.anchor.app.auth.AnchorApiException
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class AnchorSyncEngine(private val context: Context, private val auth: AnchorAuth, private val dao: AnchorDao) {
    companion object { private val mutex = Mutex() }

    suspend fun sync() = mutex.withLock {
        val accountId = auth.accountId() ?: return@withLock
        var state = dao.syncState(accountId) ?: SyncStateEntity(accountId, auth.deviceId())
        dao.resetSending()
        if (!state.snapshotDone) {
            dao.clearSyncedRecords()
            state = snapshot(state)
        }
        push()
        pull(state)
    }

    private suspend fun snapshot(initial: SyncStateEntity): SyncStateEntity {
        var cursor: String? = null
        var snapshotSeq = 0L
        do {
            val path = "/sync/snapshot?limit=500" + (cursor?.let { "&cursor=$it" } ?: "")
            val response = authenticated(path)
            snapshotSeq = response.optLong("snapshot_seq", snapshotSeq)
            val records = response.optJSONArray("records") ?: JSONArray()
            for (i in 0 until records.length()) {
                val item = records.getJSONObject(i)
                val app = item.getString("app_id")
                val type = item.getString("record_type")
                val id = item.getString("id")
                val existing = dao.record(app, type, id)
                if (existing?.syncState == "pending" || existing?.syncState == "failed") continue
                dao.putRecord(item.toLocalRecord())
            }
            cursor = response.optString("next_cursor").takeIf { it.isNotBlank() && it != "null" }
        } while (cursor != null)
        val done = initial.copy(lastSeq = snapshotSeq, snapshotSeq = snapshotSeq, snapshotDone = true, lastError = null)
        dao.putSyncState(done)
        return done
    }

    private suspend fun push() {
        while (true) {
            val ops = dao.queued(System.currentTimeMillis())
            if (ops.isEmpty()) break
            val payload = JSONArray()
            ops.forEach { op ->
                dao.updateOutbox(op.opId, "sending", op.attempts, op.nextAttemptAt, null)
                val item = JSONObject()
                    .put("op_id", op.opId).put("action", op.action)
                    .put("app_id", op.appId).put("record_type", op.recordType)
                    .put("id", op.recordId).put("updated_at", op.updatedAt)
                if (op.action == "upsert") item.put("payload", JSONObject(op.payloadJson ?: "{}"))
                payload.put(item)
            }
            val response = try {
                authenticated("/sync/push", JSONObject().put("device_id", auth.deviceId()).put("ops", payload))
            } catch (e: Exception) {
                ops.forEach { op ->
                    val attempts = op.attempts + 1
                    val delay = when (attempts) { 1 -> 5_000L; 2 -> 15_000L; 3 -> 60_000L; 4 -> 300_000L; else -> 900_000L }
                    dao.updateOutbox(op.opId, "queued", attempts, System.currentTimeMillis() + delay, e.message)
                }
                throw e
            }
            val results = response.optJSONArray("results") ?: JSONArray()
            for (i in 0 until results.length()) {
                val result = results.getJSONObject(i)
                val op = ops.firstOrNull { it.opId == result.optString("op_id") } ?: continue
                when (result.optString("status")) {
                    "applied", "duplicate" -> {
                        dao.deleteOutbox(op.opId)
                        dao.markSynced(op.appId, op.recordType, op.recordId, result.optLong("version"), result.optLong("server_seq"))
                    }
                    "superseded" -> {
                        val record = result.optJSONObject("record")
                        if (record != null) dao.putRecord(record.toLocalRecord())
                        dao.deleteOutbox(op.opId)
                    }
                    "rejected" -> {
                        val message = result.optJSONObject("error")?.optString("message") ?: "This change was rejected."
                        dao.updateOutbox(op.opId, "failed", op.attempts, 0, message)
                        dao.markFailed(op.appId, op.recordType, op.recordId, message)
                    }
                }
            }
            if (ops.size < 100) break
        }
    }

    private suspend fun pull(initial: SyncStateEntity) {
        var state = dao.syncState(initial.accountId) ?: initial
        while (true) {
            val response = try {
                authenticated("/sync/changes?since=${state.lastSeq}&limit=500")
            } catch (e: AnchorApiException) {
                if (e.status == 410 || e.code == "cursor_expired") {
                    dao.putSyncState(state.copy(snapshotDone = false, lastSeq = 0))
                    snapshot(state.copy(snapshotDone = false, lastSeq = 0))
                    return
                }
                throw e
            }
            val changes = response.optJSONArray("changes") ?: JSONArray()
            for (i in 0 until changes.length()) {
                val item = changes.getJSONObject(i)
                val app = item.getString("app_id")
                val type = item.getString("record_type")
                val id = item.getString("id")
                val local = dao.record(app, type, id)
                if (local?.syncState == "pending" || local?.syncState == "failed") continue
                dao.putRecord(item.toLocalRecord())
            }
            state = state.copy(
                lastSeq = response.optLong("next_since", state.lastSeq),
                lastSuccessAt = System.currentTimeMillis(),
                lastError = null
            )
            dao.putSyncState(state)
            if (!response.optBoolean("has_more", false)) break
        }
    }

    private fun JSONObject.toLocalRecord(): RecordEntity = RecordEntity(
        appId = getString("app_id"),
        recordType = getString("record_type"),
        id = getString("id"),
        payloadJson = optJSONObject("payload")?.toString() ?: "{}",
        updatedAt = optLong("updated_at"),
        version = optLong("version"),
        serverSeq = optLong("server_seq"),
        deleted = optBoolean("deleted", false),
        syncState = "synced"
    )

    private fun authenticated(path: String, body: JSONObject? = null): JSONObject {
        val token = auth.token()
        return try {
            auth.request(path, body, token)
        } catch (e: AnchorApiException) {
            if (e.status != 401 || e.code != "token_expired") throw e
            auth.request(path, body, auth.refresh())
        }
    }
}

class AnchorSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        return try {
            val auth = AnchorAuth(applicationContext)
            if (!auth.isSignedIn()) return Result.success()
            AnchorSyncEngine(applicationContext, auth, AnchorDatabase.get(applicationContext).dao()).sync()
            Result.success()
        } catch (_: Exception) {
            Result.retry()
        }
    }
}

object AnchorSyncScheduler {
    fun schedule(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val periodic = PeriodicWorkRequestBuilder<AnchorSyncWorker>(15, TimeUnit.MINUTES)
            .setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("anchor-periodic-sync", ExistingPeriodicWorkPolicy.KEEP, periodic)
    }
    fun runNow(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val request = OneTimeWorkRequestBuilder<AnchorSyncWorker>().setConstraints(constraints).setInitialDelay(2, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("anchor-sync-now", ExistingWorkPolicy.REPLACE, request)
    }
}
