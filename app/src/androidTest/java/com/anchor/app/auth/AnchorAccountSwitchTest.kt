package com.anchor.app.auth

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.local.shouldClearAccountData
import com.anchor.app.testutil.LocalTestHttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnchorAccountSwitchTest {
    @Test
    fun sameAccountKeepsOfflineDataAndSecondAccountIsDetected() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val server = LocalTestHttpServer { path, body ->
            if (path.substringBefore("?") != "/auth/v1/token") {
                LocalTestHttpServer.Response(404, "{}")
            } else {
                val email = JSONObject(body).optString("email")
                val account = if (email == "first@example.com") "account-first" else "account-second"
                LocalTestHttpServer.Response(200, JSONObject()
                    .put("access_token", "access")
                    .put("refresh_token", "refresh")
                    .put("expires_at", 4102444800L)
                    .put("user", JSONObject().put("id", account).put("email", email))
                    .toString())
            }
        }.start()
        try {
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.baseUrl, "test-publishable-key")
            val dao = database.dao()
            auth.login("first@example.com", "test-password-123456")
            dao.saveLocalChange(
                RecordEntity("notes-app", "note", "offline-note", """{"text":"keep me"}""", 1),
                "upsert"
            )

            auth.logoutLocal()
            auth.login("first@example.com", "test-password-123456")
            val previousSame = dao.lastAccountId() ?: auth.lastAccountId()
            val sameChanged = auth.consumeAccountChanged()
            assertFalse(shouldClearAccountData(previousSame, auth.accountId(), sameChanged, dao.hasLocalData()))
            assertNotNull(dao.record("notes-app", "note", "offline-note"))

            auth.logoutLocal()
            val previousOther = dao.lastAccountId() ?: auth.lastAccountId()
            auth.login("second@example.com", "test-password-123456")
            val otherChanged = auth.consumeAccountChanged()
            assertTrue(shouldClearAccountData(previousOther, auth.accountId(), otherChanged, dao.hasLocalData()))
        } finally {
            server.close()
            database.close()
            context.deleteSharedPreferences("anchor_secrets")
            context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
