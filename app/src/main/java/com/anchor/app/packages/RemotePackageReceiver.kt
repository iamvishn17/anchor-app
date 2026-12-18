package com.anchor.app.packages

import android.content.Context
import com.anchor.app.auth.AnchorAuth
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.security.MessageDigest
import java.util.Base64
import java.util.zip.ZipFile

/**
 * Receives app-install records published by ANCHOR PC 0.7.0.
 *
 * Android never executes the Windows/Python implementation. It only enables a
 * built-in app whose manifest points at the supported Compose schema runtime.
 */
class RemotePackageReceiver(
    private val context: Context,
    private val auth: AnchorAuth
) {
    companion object {
        // Add the owner's Ed25519 public keys here after matching key_id/public_key
        // with app/anchor_trust.py from the PC 0.7.0 source. Empty is deliberately
        // fail-closed: every downloaded package remains approval-gated.
        private val TRUSTED_ED25519_KEYS: Map<String, String> = emptyMap()
        private val KNOWN_ANDROID_APPS = setOf("task-tracker")
        private const val MAX_PACKAGE_BYTES = 50L * 1024L * 1024L
    }

    data class Pending(
        val appId: String,
        val name: String,
        val version: String,
        val sha256: String,
        val storagePath: String,
        val signer: String,
        val localFile: String,
        val reason: String
    )

    fun pending(): List<Pending> {
        val file = pendingFile()
        if (!file.exists()) return emptyList()
        return try {
            val array = JSONArray(file.readText())
            (0 until array.length()).map { i ->
                val o = array.getJSONObject(i)
                Pending(o.getString("app_id"), o.optString("name"), o.optString("version"),
                    o.getString("sha256"), o.getString("storage_path"), o.optString("signer"),
                    o.getString("local_file"), o.optString("reason"))
            }
        } catch (_: Exception) { emptyList() }
    }

    /** Called for every anchor/installed_app row received by snapshot or pull. */
    suspend fun receive(payload: JSONObject) {
        val appId = payload.optString("app_id")
        if (appId.isBlank()) return
        if (!payload.optBoolean("installed", false)) {
            removeInstalled(appId)
            removePending(appId)
            return
        }
        val platforms = payload.optJSONArray("platforms") ?: JSONArray()
        if ((0 until platforms.length()).none { platforms.optString(it) == "android" }) {
            markNotAvailable(appId, payload.optString("name", appId), payload.optString("version"))
            return
        }
        if (appId !in KNOWN_ANDROID_APPS) {
            markNotAvailable(appId, payload.optString("name", appId), payload.optString("version"))
            return
        }

        val expected = payload.optString("sha256").lowercase()
        val storagePath = payload.optString("storage_path")
        require(expected.matches(Regex("[0-9a-f]{64}"))) { "Invalid package checksum for $appId." }
        require(storagePath.startsWith(auth.accountId() + "/") &&
            !storagePath.contains("..") && !storagePath.startsWith("/")) {
            "Package path is outside this account's private Storage folder."
        }

        val installed = registry().optArray()
        val existing = installed?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.firstOrNull { it.optString("id") == appId }
        }
        if (existing != null && existing.optString("sha256") == expected && existing.optBoolean("androidSupport")) return
        if (pending().any { it.appId == appId && it.sha256 == expected }) return

        val bytes = auth.downloadPackage(storagePath)
        require(bytes.size.toLong() <= MAX_PACKAGE_BYTES) { "Package exceeds the 50 MB limit." }
        val actual = sha256(bytes)
        require(actual == expected) { "Package checksum mismatch for $appId. The download was rejected." }

        val cache = File(context.filesDir, "pending-packages").apply { mkdirs() }
        val local = File(cache, "$appId-$expected.anc")
        local.writeBytes(bytes)
        val manifest = readManifest(local)
        require(manifest.optString("id") == appId) { "Package ID does not match the installed-app record." }
        val signature = manifest.optJSONObject("signature")
        val keyId = signature?.optString("key_id").orEmpty()
        val trusted = signature != null && verifyTrustedManifest(manifest, keyId, signature)
        val reason = if (trusted) "Trusted signature" else if (signature == null) "Unsigned package" else "Untrusted signer"
        if (trusted) installAndroidImplementation(local, manifest, payload, expected, keyId)
        else addPending(Pending(appId, payload.optString("name", appId), payload.optString("version"),
            expected, storagePath, keyId, local.absolutePath, reason))
    }

    fun approve(appId: String) {
        val item = pending().firstOrNull { it.appId == appId } ?: return
        val file = File(item.localFile)
        require(file.isFile && sha256(file.readBytes()) == item.sha256) { "The pending package is missing or has changed." }
        val manifest = readManifest(file)
        val payload = JSONObject().put("app_id", item.appId).put("name", item.name)
            .put("version", item.version).put("sha256", item.sha256)
            .put("storage_path", item.storagePath).put("signer", item.signer)
            .put("installed", true).put("platforms", JSONArray().put("android"))
        installAndroidImplementation(file, manifest, payload, item.sha256, item.signer)
        removePending(appId)
    }

    private fun installAndroidImplementation(file: File, manifest: JSONObject, payload: JSONObject, packageHash: String, signer: String) {
        val appId = manifest.getString("id")
        require(appId in KNOWN_ANDROID_APPS) { "Not on Android yet." }
        val platforms = manifest.optJSONArray("platforms") ?: JSONArray()
        require((0 until platforms.length()).any { platforms.optString(it) == "android" }) { "This app is not published for Android." }
        val implementation = manifest.optJSONObject("implementations")?.optJSONObject("android")
            ?: throw IllegalArgumentException("Not on Android yet.")
        val entry = implementation.optString("entry")
        require(implementation.optString("runtime") == "anchor.compose-schema.v1" &&
            entry == "android/app.json") { "Unsupported Android app runtime." }
        ZipFile(file).use { zip ->
            val entryFile = zip.getEntry("files/$entry") ?: zip.getEntry(entry)
                ?: throw IllegalArgumentException("Android app definition is missing.")
            val definition = JSONObject(zip.getInputStream(entryFile).bufferedReader().use { it.readText() })
            require(definition.optString("runtime") == "anchor.compose-schema.v1" &&
                definition.optInt("schema") == 1 && definition.optString("app_id") == appId) {
                "Unsupported Android app definition."
            }
            when (appId) {
                "task-tracker" -> require(definition.optString("screen") == "tasks" &&
                    definition.optString("record_type") == "task") { "Tasks definition is incompatible." }
                else -> throw IllegalArgumentException("Not on Android yet.")
            }
        }

        val packageDir = File(context.filesDir, "packages").apply { mkdirs() }
        val saved = File(packageDir, "$appId-${payload.optString("version")}.anc")
        file.copyTo(saved, overwrite = true)
        val appsFile = registryFile()
        val old = if (appsFile.exists()) JSONArray(appsFile.readText()) else JSONArray()
        val updated = JSONArray()
        for (i in 0 until old.length()) if (old.getJSONObject(i).optString("id") != appId) updated.put(old.getJSONObject(i))
        updated.put(JSONObject().put("id", appId).put("name", payload.optString("name", appId))
            .put("version", payload.optString("version")).put("description", manifest.optString("description"))
            .put("publisher", manifest.optString("publisher")).put("packagePath", saved.absolutePath)
            .put("sha256", packageHash).put("signer", signer).put("platforms", payload.optJSONArray("platforms") ?: JSONArray())
            .put("androidSupport", true).put("remote", true).put("installStatus", "installed"))
        appsFile.writeText(updated.toString(2))
    }

    private fun verifyTrustedManifest(manifest: JSONObject, keyId: String, signatureObject: JSONObject): Boolean {
        val publicKey = TRUSTED_ED25519_KEYS[keyId] ?: return false
        return try {
            val signatureText = signatureObject.optString("value").ifBlank { signatureObject.optString("signature") }
            val sigBytes = Base64.getDecoder().decode(signatureText)
            val keyBytes = Base64.getDecoder().decode(publicKey)
            val key = KeyFactory.getInstance("Ed25519").generatePublic(X509EncodedKeySpec(keyBytes))
            val unsigned = JSONObject(manifest.toString()).apply { remove("signature") }
            val verifier = Signature.getInstance("Ed25519")
            verifier.initVerify(key)
            verifier.update(canonicalJson(unsigned).toByteArray(Charsets.UTF_8))
            verifier.verify(sigBytes)
        } catch (_: Exception) { false }
    }

    private fun canonicalJson(value: Any?): String = when (value) {
        is JSONObject -> value.keys().asSequence().toList().sorted().joinToString(",", "{", "}") { key ->
            JSONObject.quote(key) + ":" + canonicalJson(value.get(key))
        }
        is JSONArray -> (0 until value.length()).joinToString(",", "[", "]") { canonicalJson(value.get(it)) }
        JSONObject.NULL -> "null"
        is String -> JSONObject.quote(value)
        else -> value.toString()
    }

    private fun readManifest(file: File): JSONObject = ZipFile(file).use { zip ->
        val entry = zip.getEntry("manifest.json") ?: throw IllegalArgumentException("Package manifest missing.")
        JSONObject(zip.getInputStream(entry).bufferedReader().use { it.readText() })
    }

    private fun markNotAvailable(id: String, name: String, version: String) {
        val old = if (registryFile().exists()) JSONArray(registryFile().readText()) else JSONArray()
        val updated = JSONArray()
        for (i in 0 until old.length()) if (old.getJSONObject(i).optString("id") != id) updated.put(old.getJSONObject(i))
        updated.put(JSONObject().put("id", id).put("name", name).put("version", version)
            .put("androidSupport", false).put("installStatus", "Not on Android yet").put("remote", true))
        registryFile().writeText(updated.toString(2))
    }

    private fun removeInstalled(id: String) {
        File(context.filesDir, "extensions/$id").deleteRecursively()
        val old = if (registryFile().exists()) JSONArray(registryFile().readText()) else JSONArray()
        val updated = JSONArray()
        for (i in 0 until old.length()) if (old.getJSONObject(i).optString("id") != id) updated.put(old.getJSONObject(i))
        registryFile().writeText(updated.toString(2))
    }

    private fun addPending(item: Pending) {
        val array = JSONArray()
        pending().filterNot { it.appId == item.appId }.forEach { array.put(it.toJson()) }
        array.put(item.toJson())
        pendingFile().writeText(array.toString(2))
    }

    private fun removePending(id: String) {
        val array = JSONArray()
        pending().filterNot { it.appId == id }.forEach { array.put(it.toJson()) }
        pendingFile().writeText(array.toString(2))
    }

    private fun Pending.toJson() = JSONObject().put("app_id", appId).put("name", name).put("version", version)
        .put("sha256", sha256).put("storage_path", storagePath).put("signer", signer)
        .put("local_file", localFile).put("reason", reason)

    private fun registry() = if (registryFile().exists()) JSONObject().put("apps", JSONArray(registryFile().readText())) else JSONObject()
    private fun registryFile() = File(context.filesDir, "installed-apps.json")
    private fun pendingFile() = File(context.filesDir, "pending-remote-apps.json")
    private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
