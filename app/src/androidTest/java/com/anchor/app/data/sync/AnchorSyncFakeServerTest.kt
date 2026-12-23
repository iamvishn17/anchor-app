package com.anchor.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.local.WidgetLayoutEditor
import com.anchor.app.testutil.LocalTestHttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnchorSyncFakeServerTest {
    @Test
    fun inFlightEditAndPhoneWidgetRemovalSurviveDelayedFakeServerAcknowledgements() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val dao = database.dao()
        val first = RecordEntity(
            appId = "notes-app", recordType = "note", id = "note-1",
            payloadJson = """{"text":"first edit"}""", updatedAt = 100
        )
        val second = first.copy(payloadJson = """{"text":"second edit"}""", updatedAt = 200)
        dao.saveLocalChange(first, "upsert")

        val layoutId = AnchorIds.anchorRecordId("layout:dashboard")
        val originalLayout = """{"widgets":[
            {"app":"focuslog","widget":"timer"},
            {"app":"task-tracker","widget":"today"},
            {"app":"usage-tracker","widget":"today"}
        ]}"""
        val expectedLayout = WidgetLayoutEditor.change(
            originalLayout, "task-tracker", "today", add = false
        )
        val layoutRecord = RecordEntity(
            appId = "anchor", recordType = "layout", id = layoutId,
            payloadJson = expectedLayout, updatedAt = 300
        )

        var secondEditMade = false
        val server = LocalTestHttpServer { path, body ->
            when (path.substringBefore("?")) {
                "/auth/v1/token" -> LocalTestHttpServer.Response(200,
                    """{"access_token":"access","refresh_token":"refresh","expires_at":4102444800,"user":{"id":"account-sync","email":"sync@example.com"}}""")
                "/rest/v1/rpc/register_device" -> LocalTestHttpServer.Response(200, "{}")
                "/rest/v1/rpc/sync_snapshot" -> LocalTestHttpServer.Response(200,
                    """{"snapshot_seq":0,"records":[]}""")
                "/rest/v1/rpc/sync_push" -> {
                    val requestJson = JSONObject(body)
                    val operations = requestJson.getJSONArray("p_ops")
                    if (!secondEditMade) {
                        secondEditMade = true
                        runBlocking {
                            dao.saveLocalChange(second, "upsert")
                            dao.saveLocalChange(layoutRecord, "upsert")
                        }
                    }
                    val results = JSONArray()
                    for (index in 0 until operations.length()) {
                        val operation = operations.getJSONObject(index)
                        val updatedAt = operation.optLong("updated_at")
                        val sequence = when (updatedAt) { 100L -> 1L; 200L -> 2L; else -> 3L }
                        results.put(JSONObject()
                            .put("op_id", operation.getString("op_id"))
                            .put("status", "applied")
                            .put("version", sequence)
                            .put("server_seq", sequence))
                    }
                    LocalTestHttpServer.Response(200, JSONObject().put("results", results).toString())
                }
                "/rest/v1/rpc/sync_changes" -> LocalTestHttpServer.Response(200,
                    """{"changes":[],"next_since":3,"has_more":false}""")
                else -> LocalTestHttpServer.Response(404, "{}")
            }
        }.start()
        try {
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.baseUrl, "test-publishable-key")
            auth.login("sync@example.com", "test-password-123456")
            AnchorSyncEngine(context, auth, dao).sync()

            val stored = dao.record("notes-app", "note", "note-1")!!
            assertEquals(second.payloadJson, stored.payloadJson)
            assertEquals("synced", stored.syncState)
            assertEquals(2L, stored.version)
            assertEquals(2L, stored.serverSeq)
            assertEquals(expectedLayout, dao.record("anchor", "layout", layoutId)!!.payloadJson)
            assertTrue(dao.queued(System.currentTimeMillis()).isEmpty())
        } finally {
            server.close()
            database.close()
            context.deleteSharedPreferences("anchor_secrets")
            context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
