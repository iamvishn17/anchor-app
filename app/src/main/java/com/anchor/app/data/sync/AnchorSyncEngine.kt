package com.anchor.app.data.sync

import android.content.Context
import androidx.work.*
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import com.anchor.app.data.local.AnchorIds
import java.util.concurrent.TimeUnit

class AnchorSyncEngine(private val context: Context, private val auth: AnchorAuth, private val dao: AnchorDao) {
    companion object {
        private val mutex = Mutex()
        private const val ZERO_UUID = "00000000-0000-0000-0000-000000000000"
    }

    suspend fun sync() = mutex.withLock {
        val account = auth.accountId() ?: return@withLock
        // Last line of defence: never send one account's records or changes to another account.
        val owner = dao.lastAccountId()
        if (owner != null && owner != account) clearLocalData(context.applicationContext, dao)
        auth.registerDevice()
        var state = dao.syncState(account) ?: SyncStateEntity(account, auth.deviceId())
        dao.resetSending()
        if (!state.snapshotDone) {
            state = snapshot(state)
        }
        push()
        publishPendingPackages()
        push()
        pull(state)
        // Only now, with everything the other devices did: tasks that ran out leave the list.
        runCatching { if (com.anchor.app.hub.TaskKeeper.afterPull(context.applicationContext, dao, account)) push() }
        // Neither of these may make a sync fail.
        runCatching { com.anchor.app.market.AccountApps.removeUninstalled(context.applicationContext, dao) }
        runCatching { com.anchor.app.AppCatalog.refreshAll(context.applicationContext, dao) }
        runCatching { com.anchor.app.market.Market(context.applicationContext, auth).share() }
        Unit
    }

    private suspend fun publishPendingPackages() {
        val account = auth.accountId() ?: return
        val registryFile = File(context.filesDir, "installed-apps.json")
        val registry = runCatching { JSONArray(registryFile.readText()) }.getOrDefault(JSONArray())
        for (packageState in dao.pendingPackageStates()) {
            try {
                val packageFile = File(packageState.localPath)
                require(packageFile.isFile) { "The locally installed package archive is missing." }
                val storagePath = packageState.storagePath ?: "$account/${packageState.sha256}.anc"
                auth.uploadPackage(storagePath, packageFile.readBytes())
                val app = (0 until registry.length()).mapNotNull { registry.optJSONObject(it) }
                    .firstOrNull { it.optString("id") == packageState.appId }
                    ?: throw IllegalStateException("The installed app registry entry is missing.")
                val platforms = app.optJSONArray("platforms") ?: JSONArray()
                val recordId = AnchorIds.installedAppRecordId(packageState.appId)
                val current = dao.record("anchor", "installed_app", recordId)
                val payload = (current?.let { runCatching { JSONObject(it.payloadJson) }.getOrNull() } ?: JSONObject())
                    .put("app_id", packageState.appId)
                    .put("name", app.optString("name"))
                    .put("version", packageState.version)
                    .put("sha256", packageState.sha256)
                    .put("storage_path", storagePath)
                    .put("signer", app.optString("signer"))
                    .put("platforms", platforms)
                    .put("installed", true)
                dao.saveLocalChange(
                    RecordEntity("anchor", "installed_app", recordId, payload.toString(), System.currentTimeMillis()),
                    "upsert"
                )
                dao.updatePackageState(packageState.appId, "installed", storagePath, null, System.currentTimeMillis())
            } catch (error: Exception) {
                dao.updatePackageState(
                    packageState.appId, "publish_pending", packageState.storagePath,
                    error.message ?: "Package publishing is waiting to retry.", System.currentTimeMillis()
                )
            }
        }
    }

    private suspend fun snapshot(initial: SyncStateEntity): SyncStateEntity {
        var app = ""
        var type = ""
        var id = ZERO_UUID
        var seq = 0L
        val seen = HashSet<RecordKey>()
        while (true) {
            val result = auth.rpc("sync_snapshot", JSONObject().put("p_limit", 500)
                .put("p_app", app).put("p_type", type).put("p_id", id))
            seq = result.optLong("snapshot_seq", seq)
            val rows = result.optJSONArray("records") ?: JSONArray()
            for (i in 0 until rows.length()) {
                val record = rows.getJSONObject(i).toRecord()
                seen += RecordKey(record.appId, record.recordType, record.id)
                dao.applyServerRecord(record)
            }
            val next = result.optString("next_app")
            if (next.isBlank() || next == "null") break
            app = next
            type = result.optString("next_type")
            id = result.optString("next_id")
        }
        // Only now: a snapshot that breaks off half-way must not empty the phone.
        dao.removeSyncedExcept(seen)
        return initial.copy(lastSeq = seq, snapshotSeq = seq, snapshotDone = true,
            lastSuccessAt = System.currentTimeMillis(), lastError = null).also { dao.putSyncState(it) }
    }

    private suspend fun push() {
        while (true) {
            val ops = dao.queued(System.currentTimeMillis())
            if (ops.isEmpty()) break
            val payload = JSONArray()
            ops.forEach { op ->
                dao.updateOutbox(op.opId, "sending", op.attempts, op.nextAttemptAt, null)
                val item = JSONObject().put("op_id", op.opId).put("action", op.action)
                    .put("app_id", op.appId).put("record_type", op.recordType)
                    .put("id", op.recordId).put("updated_at", op.updatedAt)
                if (op.action == "upsert") item.put("payload", JSONObject(op.payloadJson ?: "{}"))
                payload.put(item)
            }
            val response = try {
                auth.rpc("sync_push", JSONObject().put("p_device", auth.deviceId()).put("p_ops", payload))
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
                val item = results.getJSONObject(i)
                val op = ops.firstOrNull { it.opId == item.optString("op_id") } ?: continue
                when (item.optString("status")) {
                    "applied", "duplicate" -> {
                        dao.acknowledgeOperation(
                            op.opId, op.appId, op.recordType, op.recordId,
                            item.optLong("version"), item.optLong("server_seq")
                        )
                    }
                    "superseded" -> {
                        val newer = item.optJSONObject("record")?.toRecord()
                        com.anchor.app.hub.TaskKeeper.noteLost(context, op, newer?.deleted == true)
                        dao.applySupersededOperation(op.opId, newer)
                    }
                    "rejected" -> {
                        val message = item.optJSONObject("error")?.optString("message")?.takeIf { it.isNotBlank() }
                            ?: "This change was rejected by Supabase."
                        dao.rejectOperation(
                            op.opId, op.appId, op.recordType, op.recordId, op.attempts, message
                        )
                    }
                }
            }
            if (ops.size < 100) break
        }
    }

    private suspend fun pull(initial: SyncStateEntity) {
        var state = dao.syncState(initial.accountId) ?: initial
        while (true) {
            val result = auth.rpc("sync_changes", JSONObject().put("p_since", state.lastSeq).put("p_limit", 500))
            val changes = result.optJSONArray("changes") ?: JSONArray()
            for (i in 0 until changes.length()) {
                val row = changes.getJSONObject(i)
                dao.applyServerRecord(row.toRecord())
            }
            state = state.copy(lastSeq = result.optLong("next_since", state.lastSeq),
                lastSuccessAt = System.currentTimeMillis(), lastError = null)
            dao.putSyncState(state)
            if (!result.optBoolean("has_more", false)) break
        }
    }

    private fun JSONObject.toRecord() = RecordEntity(
        appId = getString("app_id"), recordType = getString("record_type"), id = getString("id"),
        payloadJson = optJSONObject("payload")?.toString() ?: "{}", updatedAt = optLong("updated_at"),
        version = optLong("version"), serverSeq = optLong("server_seq"),
        deleted = optBoolean("deleted", false), syncState = "synced"
    )
}

class AnchorSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = try {
        val auth = AnchorAuth.get(applicationContext)
        if (!auth.isSignedIn()) Result.success() else {
            AnchorSyncEngine(applicationContext, auth, AnchorDatabase.get(applicationContext).dao()).sync()
            Result.success()
        }
    } catch (_: Exception) { Result.retry() }
}

object AnchorSyncScheduler {
    fun schedule(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val work = PeriodicWorkRequestBuilder<AnchorSyncWorker>(15, TimeUnit.MINUTES).setConstraints(constraints).build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork("anchor-periodic-sync", ExistingPeriodicWorkPolicy.KEEP, work)
    }
    fun runNow(context: Context) {
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()
        val work = OneTimeWorkRequestBuilder<AnchorSyncWorker>().setConstraints(constraints)
            .setInitialDelay(2, TimeUnit.SECONDS).build()
        WorkManager.getInstance(context).enqueueUniqueWork("anchor-sync-now", ExistingWorkPolicy.REPLACE, work)
    }
}
