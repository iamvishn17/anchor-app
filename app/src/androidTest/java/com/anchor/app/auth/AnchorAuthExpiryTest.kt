package com.anchor.app.auth

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnchorAuthExpiryTest {
    @Test
    fun invalidRefreshTokenEndsSessionAndPublishesExpiry() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"access_token":"access","refresh_token":"refresh","expires_at":0,"user":{"id":"account-1","email":"user@example.com"}}"""
            ))
            server.enqueue(MockResponse().setResponseCode(400).setBody(
                """{"error":"invalid_grant","error_description":"Invalid Refresh Token"}"""
            ))
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.url("/").toString(), "test-publishable-key")
            auth.login("user@example.com", "correct-horse-battery")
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
            server.shutdown()
            context.deleteSharedPreferences("anchor_secrets")
            context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @Test
    fun serverErrorsDoNotClearAnOtherwiseValidSession() = runBlocking(Dispatchers.IO) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(MockResponse().setResponseCode(200).setBody(
                """{"access_token":"access","refresh_token":"refresh","expires_at":0,"user":{"id":"account-2","email":"user@example.com"}}"""
            ))
            server.enqueue(MockResponse().setResponseCode(503).setBody("temporarily unavailable"))
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.url("/").toString(), "test-publishable-key")
            auth.login("user@example.com", "correct-horse-battery")
            try {
                auth.token()
            } catch (_: AnchorApiException) {
                // The network/server failure is expected; the session must remain usable.
            }
            assertTrue(auth.isSignedIn())
            assertEquals("account-2", auth.accountState.value)
            assertFalse(auth.consumeSessionExpired())
        } finally {
            server.shutdown()
            context.deleteSharedPreferences("anchor_secrets")
            context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
}
