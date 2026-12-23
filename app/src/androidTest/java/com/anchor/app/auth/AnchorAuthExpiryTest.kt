package com.anchor.app.auth

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.runner.RunWith

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.anchor.app.testutil.LocalTestHttpServer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@RunWith(AndroidJUnit4::class)
class AnchorAuthExpiryTest {
    @Test
    fun invalidRefreshTokenEndsSessionAndPublishesExpiry() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        var tokenRequests = 0
        val server = LocalTestHttpServer { path, _ ->
            if (path.substringBefore("?") == "/auth/v1/token") {
                tokenRequests++
                if (tokenRequests == 1) LocalTestHttpServer.Response(200,
                    """{"access_token":"access","refresh_token":"refresh","expires_at":0,"user":{"id":"account-1","email":"user@example.com"}}""")
                else LocalTestHttpServer.Response(400,
                    """{"error":"invalid_grant","error_description":"Invalid Refresh Token"}""")
            } else LocalTestHttpServer.Response(404, "{}")
        }.start()
        try {
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.baseUrl, "test-publishable-key")
            auth.login("user@example.com", "test-password-123456")
            assertTrue(auth.isSignedIn())

            var failed = false
            try {
                auth.token()
            } catch (_: AnchorApiException) {
                failed = true
            }
            assertTrue(failed)
            assertFalse(auth.isSignedIn())
            assertEquals(null, auth.accountState.value)
            assertTrue(auth.consumeSessionExpired())
            assertFalse(auth.consumeSessionExpired())
        } finally {
            server.close()
            context.deleteSharedPreferences("anchor_secrets")
            context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun serverErrorsDoNotClearAnOtherwiseValidSession() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        var tokenRequests = 0
        val server = LocalTestHttpServer { path, _ ->
            if (path.substringBefore("?") == "/auth/v1/token") {
                tokenRequests++
                if (tokenRequests == 1) LocalTestHttpServer.Response(200,
                    """{"access_token":"access","refresh_token":"refresh","expires_at":0,"user":{"id":"account-2","email":"user@example.com"}}""")
                else LocalTestHttpServer.Response(503, "temporarily unavailable", "text/plain")
            } else LocalTestHttpServer.Response(404, "{}")
        }.start()
        try {
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.baseUrl, "test-publishable-key")
            auth.login("user@example.com", "test-password-123456")
            try {
                auth.token()
            } catch (_: AnchorApiException) {
                // Expected transient server failure.
            }
            assertTrue(auth.isSignedIn())
            assertEquals("account-2", auth.accountState.value)
            assertFalse(auth.consumeSessionExpired())
        } finally {
            server.close()
            context.deleteSharedPreferences("anchor_secrets")
            context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
