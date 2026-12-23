package com.anchor.app.data.sync

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.RecordEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnchorSyncFakeServerTest {
    @Test
    fun editMadeDuringPushIsSentAfterTheOlderOperationIsAcknowledged() = runBlocking(Dispatchers.IO) {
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

        val server = MockWebServer()
        var secondEditMade = false
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/auth/v1/token" -> MockResponse().setResponseCode(200).setBody(
                        """{"access_token":"access","refresh_token":"refresh","expires_at":4102444800,"user":{"id":"account-sync","email":"sync@example.com"}}"""
                    )
                    "/rest/v1/rpc/register_device" -> MockResponse().setBody("{}")
                    "/rest/v1/rpc/sync_snapshot" -> MockResponse().setBody(
                        """{"snapshot_seq":0,"records":[]}"""
                    )
                    "/rest/v1/rpc/sync_push" -> {
                        val requestJson = JSONObject(request.body.readUtf8())
                        val operation = requestJson.getJSONArray("p_ops").getJSONObject(0)
                        if (!secondEditMade) {
                            secondEditMade = true
                            runBlocking { dao.saveLocalChange(second, "upsert") }
                        }
                        val result = JSONObject()
                            .put("op_id", operation.getString("op_id"))
                            .put("status", "applied")
                            .put("version", if (secondEditMade && operation.optLong("updated_at") == 200L) 2 else 1)
                            .put("server_seq", if (operation.optLong("updated_at") == 200L) 2 else 1)
                        MockResponse().setBody(JSONObject().put("results", JSONArray().put(result)).toString())
                    }
                    "/rest/v1/rpc/sync_changes" -> MockResponse().setBody(
                        """{"changes":[],"next_since":2,"has_more":false}"""
                    )
                    else -> MockResponse().setResponseCode(404).setBody("{}")
                }
            }
        }
        server.start()
        try {
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.url("/").toString(), "test-publishable-key")
            auth.login("sync@example.com", "correct-horse-battery")
            AnchorSyncEngine(context, auth, dao).sync()

            val stored = dao.record("notes-app", "note", "note-1")!!
            assertEquals(second.payloadJson, stored.payloadJson)
            assertEquals("synced", stored.syncState)
            assertTrue(dao.queued(System.currentTimeMillis()).isEmpty())
            assertEquals(2L, stored.version)
            assertEquals(2L, stored.serverSeq)
        } finally {
            server.shutdown()
            database.close()
            context.deleteSharedPreferences("anchor_secrets")
            context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
