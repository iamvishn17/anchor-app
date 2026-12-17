package com.anchor.app.auth

import android.content.Context
import android.os.Build
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

data class AnchorSession(val accountId: String, val username: String, val accessToken: String, val refreshToken: String)

class AnchorAuth(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE)
    private val secure = EncryptedSharedPreferences.create(
        app, "anchor_secrets",
        MasterKey.Builder(app).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    @Volatile private var accessToken: String? = null

    fun serverUrl(): String = prefs.getString("server_url", "") ?: ""
    fun saveServerUrl(value: String) {
        val clean = value.trim().trimEnd('/')
        require(clean.startsWith("https://") || clean.startsWith("http://localhost") || clean.startsWith("http://10.0.2.2")) {
            "Use an HTTPS server address. HTTP is allowed only for local testing."
        }
        prefs.edit().putString("server_url", clean).apply()
    }
    fun deviceId(): String {
        val existing = prefs.getString("device_id", null)
        if (existing != null) return existing
        val created = UUID.randomUUID().toString().lowercase()
        prefs.edit().putString("device_id", created).apply()
        return created
    }
    fun username(): String? = secure.getString("username", null)
    fun accountId(): String? = secure.getString("account_id", null)
    fun hasRefreshToken(): Boolean = secure.getString("refresh_token", null) != null
    fun isSignedIn(): Boolean = hasRefreshToken()

    fun register(username: String, password: String, confirmation: String): AnchorSession {
        validateCredentials(username, password)
        require(password == confirmation) { "Passwords do not match." }
        return authenticate("/auth/register", username, password)
    }
    fun login(username: String, password: String): AnchorSession {
        validateCredentials(username, password)
        return authenticate("/auth/login", username, password)
    }
    private fun authenticate(path: String, username: String, password: String): AnchorSession {
        val device = JSONObject().put("id", deviceId()).put("name", Build.MODEL ?: "Android device").put("platform", "android")
        val body = JSONObject().put("username", username.trim()).put("password", password).put("device", device)
        val json = request(path, body, null, setOf(200, 201))
        return acceptSession(json)
    }
    private fun acceptSession(json: JSONObject): AnchorSession {
        val account = json.getString("account_id")
        val user = json.getString("username")
        val access = json.getString("access_token")
        val refresh = json.getString("refresh_token")
        accessToken = access
        secure.edit().putString("username", user).putString("account_id", account).putString("refresh_token", refresh).apply()
        return AnchorSession(account, user, access, refresh)
    }
    @Synchronized fun refresh(): String {
        val refresh = secure.getString("refresh_token", null) ?: throw IllegalStateException("Please sign in again.")
        val body = JSONObject().put("refresh_token", refresh).put("device_id", deviceId())
        val json = request("/auth/refresh", body, null, setOf(200))
        val access = json.getString("access_token")
        val rotated = json.getString("refresh_token")
        accessToken = access
        secure.edit().putString("refresh_token", rotated).apply()
        return access
    }
    fun token(): String = accessToken ?: refresh()
    fun logoutLocal() {
        accessToken = null
        secure.edit().clear().apply()
    }
    fun revokeAndClear() {
        try {
            val currentToken = token()
            request("/auth/logout", JSONObject().put("device_id", deviceId()), currentToken, setOf(204))
        } catch (_: Exception) { }
        clearSession()
    }
    fun clearSession() = logoutLocal()

    fun request(path: String, body: JSONObject? = null, bearer: String? = null, accepted: Set<Int> = setOf(200)): JSONObject {
        val base = serverUrl()
        require(base.isNotBlank()) { "Set your ANCHOR server address first." }
        val builder = Request.Builder().url(base + "/v1" + path)
            .header("Accept", "application/json")
        if (body != null) builder.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        if (bearer != null) builder.header("Authorization", "Bearer $bearer")
        http.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val parsed = if (text.isBlank()) JSONObject() else JSONObject(text)
            if (response.code !in accepted) {
                val error = parsed.optJSONObject("error")
                val code = error?.optString("code").orEmpty()
                val message = error?.optString("message").orEmpty().ifBlank { "Server returned HTTP ${response.code}." }
                if (code == "session_revoked") clearSession()
                throw AnchorApiException(response.code, code, message)
            }
            return parsed
        }
    }
    private fun validateCredentials(username: String, password: String) {
        require(username.matches(Regex("[A-Za-z0-9_]{3,32}"))) { "Username must be 3–32 characters: letters, numbers or underscores." }
        require(password.length >= 10) { "Password must contain at least 10 characters." }
    }
}

class AnchorApiException(val status: Int, val code: String, override val message: String) : Exception(message)
