package com.anchor.app.auth

import android.content.Context
import android.content.SharedPreferences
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AnchorSession(val accountId: String, val username: String, val accessToken: String, val refreshToken: String)

class AnchorAuth(context: Context) {
    companion object {
        private const val DEFAULT_SUPABASE_URL = "https://mpjcrlhvhrrfaghvirns.supabase.co"
        private const val DEFAULT_PUBLISHABLE_KEY = "sb_publishable_Jm_k3ZXrVlqeexSr4xi0aA_5hq2Siao"
        @Volatile private var INSTANCE: AnchorAuth? = null
        fun get(context: Context): AnchorAuth = INSTANCE ?: synchronized(this) {
            // On an untrusted device every new start of the app begins signed out. The data on it stays.
            INSTANCE ?: AnchorAuth(context.applicationContext).also { INSTANCE = it; if (it.untrusted) it.clearSession() }
        }
    }
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE)
    private val secure: SharedPreferences = createSecurePreferences(app)
    private fun createSecurePreferences(context: Context): SharedPreferences {
        fun create() = EncryptedSharedPreferences.create(
            context, "anchor_secrets",
            MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        return try {
            create()
        } catch (_: Exception) {
            context.deleteSharedPreferences("anchor_secrets")
            create()
        }
    }
    private val http = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(25, TimeUnit.SECONDS).build()
    private val files = http.newBuilder().readTimeout(2, TimeUnit.MINUTES).writeTimeout(2, TimeUnit.MINUTES).build()
    @Volatile private var accessToken: String? = null
    @Volatile private var accountChanged = false
    @Volatile private var sessionExpired = false
    private val mutableAccountState = MutableStateFlow(secure.getString("account_id", null))
    val accountState: StateFlow<String?> = mutableAccountState.asStateFlow()

    var untrusted: Boolean
        get() = prefs.getBoolean("untrusted_device", false)
        set(value) { prefs.edit().putBoolean("untrusted_device", value).apply() }

    fun serverUrl(): String = prefs.getString("supabase_url", DEFAULT_SUPABASE_URL) ?: DEFAULT_SUPABASE_URL
    fun apiKey(): String = secure.getString("supabase_publishable_key", DEFAULT_PUBLISHABLE_KEY) ?: DEFAULT_PUBLISHABLE_KEY
    fun saveApiKey(value: String) { require(value.isNotBlank()) { "Enter your Supabase publishable key." }; secure.edit().putString("supabase_publishable_key", value.trim()).apply() }
    fun isConfigured(): Boolean = serverUrl().isNotBlank() && apiKey().isNotBlank()
    fun saveSupabaseConfig(url: String, key: String) { saveServerUrl(url); saveApiKey(key) }
    fun saveServerUrl(value: String) {
        val clean = value.trim().trimEnd('/')
        require(clean.startsWith("https://") || clean.startsWith("http://localhost") || clean.startsWith("http://10.0.2.2")) {
            "Use an HTTPS server address. HTTP is allowed only for local testing."
        }
        prefs.edit().putString("supabase_url", clean).apply()
    }
    fun deviceId(): String {
        val account = accountId() ?: "unbound"
        val key = "device_id_$account"
        val existing = prefs.getString(key, null)
        if (existing != null) return existing
        val created = UUID.randomUUID().toString().lowercase()
        prefs.edit().putString(key, created).apply()
        return created
    }
    fun username(): String? = secure.getString("email", null)
    fun accountId(): String? = secure.getString("account_id", null)
    fun lastAccountId(): String? = prefs.getString("last_account_id", null)
    fun hasRefreshToken(): Boolean = secure.getString("refresh_token", null) != null
    fun isSignedIn(): Boolean = hasRefreshToken()
    fun consumeAccountChanged(): Boolean { val changed = accountChanged; accountChanged = false; return changed }
    fun consumeSessionExpired(): Boolean { val expired = sessionExpired; sessionExpired = false; return expired }

    fun register(email: String, password: String, confirmation: String): AnchorSession {
        validateCredentials(email, password)
        require(password == confirmation) { "Passwords do not match." }
        val json = request("/auth/v1/signup", JSONObject().put("email", email.trim()).put("password", password), null, setOf(200, 201))
        if (!json.has("access_token")) throw IllegalStateException("Account created. Check your email if confirmation is enabled, then sign in.")
        return acceptSession(json)
    }
    fun login(email: String, password: String): AnchorSession {
        validateCredentials(email, password)
        return acceptSession(request("/auth/v1/token?grant_type=password",
            JSONObject().put("email", email.trim()).put("password", password), null, setOf(200)))
    }
    private fun acceptSession(json: JSONObject): AnchorSession {
        val user = json.optJSONObject("user") ?: JSONObject()
        val account = user.optString("id")
        val email = user.optString("email")
        val access = json.optString("access_token")
        val refresh = json.optString("refresh_token")
        require(account.isNotBlank() && access.isNotBlank() && refresh.isNotBlank()) { "Supabase did not return a complete session. Check email confirmation settings." }
        val previousAccount = prefs.getString("last_account_id", null)
        accountChanged = previousAccount != null && previousAccount != account
        prefs.edit().putString("last_account_id", account).apply()
        accessToken = access
        mutableAccountState.value = account
        secure.edit().putString("email", email).putString("account_id", account).putString("refresh_token", refresh)
            .putLong("expires_at", json.optLong("expires_at", System.currentTimeMillis() / 1000L + json.optLong("expires_in", 3600L))).apply()
        return AnchorSession(account, email, access, refresh)
    }
    @Synchronized fun refresh(): String {
        val refresh = secure.getString("refresh_token", null) ?: throw IllegalStateException("Please sign in again.")
        val body = JSONObject().put("refresh_token", refresh)
        val json = request("/auth/v1/token?grant_type=refresh_token", body, null, setOf(200))
        val access = json.getString("access_token")
        val rotated = json.getString("refresh_token")
        accessToken = access
        val expiry = json.optLong("expires_at", System.currentTimeMillis() / 1000L + json.optLong("expires_in", 3600L))
        secure.edit().putString("refresh_token", rotated).putLong("expires_at", expiry).apply()
        return access
    }
    @Synchronized fun token(): String {
        val expiry = secure.getLong("expires_at", 0L)
        val current = accessToken
        return if (current != null && System.currentTimeMillis() / 1000L < expiry - 60L) current else refresh()
    }
    fun rpc(name: String, args: JSONObject): JSONObject {
        require(name.matches(Regex("[a-z_]{2,48}"))) { "Invalid Supabase RPC name." }
        val path = "/rest/v1/rpc/$name"
        return try { request(path, args, token()) }
        catch (e: AnchorApiException) { if (e.status != 401) throw e else request(path, args, refresh()) }
    }
    fun registerDevice() {
        rpc("register_device", JSONObject().put("p_device", deviceId())
            .put("p_name", Build.MODEL?.take(100) ?: "Android device").put("p_platform", "android"))
    }
    fun uploadPackage(storagePath: String, bytes: ByteArray) = upload("anc-packages", storagePath, bytes)
    fun upload(bucket: String, storagePath: String, bytes: ByteArray) {
        val request = Request.Builder()
            .url(serverUrl() + "/storage/v1/object/$bucket/" + storagePath)
            .header("apikey", apiKey())
            .header("Authorization", "Bearer ${token()}")
            .header("Content-Type", "application/octet-stream")
            .post(bytes.toRequestBody("application/octet-stream".toMediaType()))
            .build()
        files.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            val alreadyStored = response.code == 409 || (response.code == 400 &&
                (body.contains("exist", ignoreCase = true) || body.contains("duplicate", ignoreCase = true)))
            if (!response.isSuccessful && !alreadyStored) {
                throw AnchorApiException(response.code, "storage_upload", "Could not upload the .anc package to Supabase Storage (HTTP ${response.code}).")
            }
        }
    }
    /** Downloads a private file. Stops when it is larger than a package may be. */
    fun download(bucket: String, storagePath: String, target: java.io.File) {
        require(storagePath.matches(Regex("[A-Za-z0-9._/-]{1,200}")) && ".." !in storagePath) { "The download address is not valid." }
        val request = Request.Builder().url(serverUrl() + "/storage/v1/object/authenticated/$bucket/" + storagePath)
            .header("apikey", apiKey()).header("Authorization", "Bearer ${token()}").build()
        files.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw AnchorApiException(response.code, "storage_download", "The app could not be downloaded (HTTP ${response.code}).")
            val input = response.body?.byteStream() ?: throw java.io.IOException("The download was empty.")
            target.outputStream().use { output ->
                val buffer = ByteArray(16_384)
                var total = 0L
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    total += read
                    require(total <= 50L * 1024 * 1024) { "The package is larger than 50 MB." }
                    output.write(buffer, 0, read)
                }
            }
        }
    }
    fun logoutLocal() = clearSession()
    fun revokeAndClear() {
        try {
            val currentToken = token()
            request("/auth/v1/logout", null, currentToken, setOf(200, 204))
        } catch (_: Exception) { }
        clearSession()
    }
    fun clearSession() {
        accountId()?.let { prefs.edit().putString("last_account_id", it).apply() }
        accessToken = null
        mutableAccountState.value = null
        secure.edit().remove("email").remove("account_id").remove("refresh_token")
            .remove("expires_at").apply()
    }

    fun request(path: String, body: JSONObject? = null, bearer: String? = null, accepted: Set<Int> = setOf(200)): JSONObject {
        val base = serverUrl()
        require(base.isNotBlank()) { "Set your ANCHOR server address first." }
        val key = apiKey()
        require(key.isNotBlank()) { "Enter your Supabase publishable key first." }
        val builder = Request.Builder().url(base + path)
            .header("Accept", "application/json")
            .header("apikey", key)
            .header("Authorization", "Bearer ${bearer ?: key}")
        if (body != null) builder.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
        else if (path.endsWith("/logout")) builder.post(ByteArray(0).toRequestBody(null))
        http.newCall(builder.build()).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val parsed = try {
                if (text.isBlank()) JSONObject() else JSONObject(text)
            } catch (_: Exception) {
                throw AnchorApiException(response.code, "invalid_response",
                    "Supabase returned a non-JSON response (HTTP ${response.code}).")
            }
            if (response.code !in accepted) {
                val code = parsed.optString("code")
                val message = parsed.optString("msg").ifBlank { parsed.optString("message").ifBlank {
                    parsed.optString("error_description").ifBlank { parsed.optString("error").ifBlank { "Supabase returned HTTP ${response.code}." } }
                } }
                if ((response.code == 400 || response.code == 401) && path.contains("grant_type=refresh_token")) {
                    sessionExpired = true
                    clearSession()
                }
                throw AnchorApiException(response.code, code, message)
            }
            return parsed
        }
    }
    private fun validateCredentials(username: String, password: String) {
        require(android.util.Patterns.EMAIL_ADDRESS.matcher(username.trim()).matches()) { "Enter a valid email address." }
        require(password.length >= 10) { "Password must contain at least 10 characters." }
    }
}

class AnchorApiException(val status: Int, val code: String, override val message: String) : Exception(message)
