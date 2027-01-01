package com.anchor.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anchor.app.TaskDatabase
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.local.SyncStateEntity
import com.anchor.app.testutil.LocalTestHttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnchorDataSafetyTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    private fun note(id: String, text: String, at: Long = 1) =
        RecordEntity("notes-app", "note", id, JSONObject().put("text", text).toString(), at)

    private fun withDao(block: suspend (AnchorDao) -> Unit) = runBlocking(Dispatchers.IO) {
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java).build()
        try { block(database.dao()) } finally { database.close() }
    }

    private fun clearSettings() {
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    /** Signs in as "account-b" and answers every RPC with [rpc]. */
    private suspend fun withServer(
        rpc: (String, JSONObject) -> LocalTestHttpServer.Response, block: suspend (AnchorAuth) -> Unit
    ) {
        clearSettings()
        val server = LocalTestHttpServer { path, body ->
            val name = path.substringBefore("?")
            if (name == "/auth/v1/token") LocalTestHttpServer.Response(200,
                """{"access_token":"a","refresh_token":"r","expires_at":4102444800,"user":{"id":"account-b","email":"b@example.com"}}""")
            else rpc(name.substringAfterLast('/'), if (body.isBlank()) JSONObject() else JSONObject(body))
        }.start()
        try {
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.baseUrl, "test-publishable-key")
            auth.login("b@example.com", "test-password-123456")
            block(auth)
        } finally {
            server.close()
            clearSettings()
        }
    }

    private fun ok(json: String = "{}") = LocalTestHttpServer.Response(200, json)

    @Test
    fun editAfterALostAnswerGetsItsOwnOperation() = withDao { dao ->
        dao.saveLocalChange(note("n", "first"), "upsert")
        val sent = dao.queued(Long.MAX_VALUE).single()
        dao.updateOutbox(sent.opId, "sending", 0, 0, null)
        dao.resetSending()
        dao.saveLocalChange(note("n", "second", 2), "upsert")
        val next = dao.queued(Long.MAX_VALUE).single()
        assertNotEquals("The server would ignore a reused op_id as a duplicate.", sent.opId, next.opId)
        assertEquals("second", JSONObject(next.payloadJson!!).getString("text"))
    }

    /** Finished in flight mode on its last day. The PC started first and let it run out. */
    @Test
    fun aFinishThatCameTooLateIsNotLost() = withDao { dao ->
        val today = java.time.LocalDate.now()
        val made = "${today.minusDays(3)}T09:00:00"
        val finished = "${today.minusDays(1)}T21:30:00"
        val gone = com.anchor.app.rules.Tasks.fixed("gone:t1")
        dao.putSyncState(SyncStateEntity("account-b", "device", lastSeq = 5, snapshotDone = true, lastSuccessAt = 1))
        dao.saveLocalChange(RecordEntity("task-tracker", "task", "t1", """{"title":"Pay rent","priority":1,"status":"done","created_at":"$made","finished_at":"$finished","due":null}""", 5), "upsert")
        val sent = mutableListOf<JSONObject>()
        withServer({ name, body ->
            when (name) {
                "sync_push" -> {
                    val ops = JSONObject(body).getJSONArray("p_ops")
                    ok(JSONObject().put("results", org.json.JSONArray((0 until ops.length()).map { ops.getJSONObject(it) }.map { op ->
                        sent += op
                        if (op.getString("id") == "t1") JSONObject("""{"status":"superseded","record":{"app_id":"task-tracker","record_type":"task","id":"t1","payload":{},"updated_at":9,"version":2,"server_seq":6,"deleted":true}}""").put("op_id", op.getString("op_id"))
                        else JSONObject("""{"status":"applied","version":1,"server_seq":9}""").put("op_id", op.getString("op_id"))
                    })).toString())
                }
                "sync_changes" -> ok("""{"changes":[{"app_id":"task-tracker","record_type":"gone","id":"$gone","payload":{"title":"Pay rent","start":"${today.minusDays(3)}","made":"${today.minusDays(3)}","shown_from":"${today.minusDays(3)}","priority":1},"updated_at":9,"version":1,"server_seq":7},
                    {"app_id":"task-tracker","record_type":"settings","id":"${com.anchor.app.rules.Tasks.fixed("settings")}","payload":{"since":"${today.minusDays(20)}"},"updated_at":9,"version":1,"server_seq":8}],"next_since":8,"has_more":false}""")
                else -> ok()
            }
        }) { auth -> AnchorSyncEngine(context, auth, dao).sync() }
        val saved = JSONObject(dao.records("task-tracker", "task").single().payloadJson)
        assertEquals("done", saved.getString("status")); assertEquals(finished, saved.getString("finished_at")); assertEquals("Pay rent", saved.getString("title"))
        assertEquals("It did not run out.", 0, dao.records("task-tracker", "gone").size)
        assertEquals("Both changes reached the server.", setOf("delete gone", "upsert task"), sent.drop(1).map { "${it.getString("action")} ${it.getString("record_type")}" }.toSet())
    }

    @Test
    fun addingTheFirstWidgetKeepsTheDefaultOne() = withDao { dao ->
        val tasks = TaskDatabase(context, dao)
        tasks.changeWidgetPlacement("dashboard", "other-app", "tile", add = true)
        assertEquals(listOf("task-tracker::today", "other-app::tile"), tasks.observeWidgetLayout("dashboard").first())
    }

    @Test
    fun useTheServersVersionReplacesTheRefusedEdit() = withDao { dao ->
        dao.putSyncState(SyncStateEntity("account-b", "device", lastSeq = 50, snapshotDone = true, lastSuccessAt = 1))
        for (id in listOf("known", "never-accepted")) {
            dao.saveLocalChange(note(id, "refused"), "upsert")
            val op = dao.queued(Long.MAX_VALUE).single()
            dao.rejectOperation(op.opId, op.appId, op.recordType, op.recordId, 1, "refused")
            dao.useServerVersionForFailedOperation(op.opId)
        }
        withServer({ name, _ ->
            when (name) {
                "sync_snapshot" -> ok("""{"snapshot_seq":50,"records":[{"app_id":"notes-app","record_type":"note","id":"known","payload":{"text":"server"},"updated_at":1,"version":4,"server_seq":20}]}""")
                "sync_changes" -> ok("""{"changes":[],"next_since":50,"has_more":false}""")
                else -> ok()
            }
        }) { auth -> AnchorSyncEngine(context, auth, dao).sync() }
        val known = dao.record("notes-app", "note", "known")!!
        assertEquals("server", JSONObject(known.payloadJson).getString("text"))
        assertEquals("synced", known.syncState)
        assertNull(dao.record("notes-app", "note", "never-accepted"))
        assertEquals(0, dao.pendingCount())
    }

    @Test
    fun aSnapshotThatFailsKeepsTheRecordsOnThePhone() = withDao { dao ->
        dao.putRecord(note("kept", "still here").copy(syncState = "synced"))
        withServer({ name, _ ->
            if (name == "sync_snapshot") LocalTestHttpServer.Response(503, "{}") else ok()
        }) { auth -> assertTrue(runCatching { AnchorSyncEngine(context, auth, dao).sync() }.isFailure) }
        assertNotNull(dao.record("notes-app", "note", "kept"))
    }

    @Test
    fun anotherAccountsUnsentChangesAreNeverUploaded() = withDao { dao ->
        dao.putSyncState(SyncStateEntity("account-a", "device-a", snapshotDone = true, lastSuccessAt = 1))
        dao.saveLocalChange(note("private", "belongs to A"), "upsert")
        var pushed = false
        withServer({ name, body ->
            when (name) {
                "sync_push" -> {
                    if ((body.optJSONArray("p_ops") ?: JSONArray()).length() > 0) pushed = true
                    ok("""{"results":[]}""")
                }
                "sync_snapshot" -> ok("""{"snapshot_seq":0,"records":[]}""")
                "sync_changes" -> ok("""{"changes":[],"next_since":0,"has_more":false}""")
                else -> ok()
            }
        }) { auth -> AnchorSyncEngine(context, auth, dao).sync() }
        assertFalse(pushed)
        assertNull(dao.record("notes-app", "note", "private"))
        assertEquals("account-b", dao.lastAccountId())
    }
}
