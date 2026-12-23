package com.anchor.app.market

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.anchor.app.InstalledApp
import com.anchor.app.auth.AnchorApiException
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.loadApps
import com.anchor.app.packages.PackageInstaller
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import org.json.JSONArray
import org.json.JSONObject

internal data class MarketApp(
    val id: String, val version: String, val name: String, val publisher: String, val description: String,
    val platforms: List<String>, val icon: String, val sha256: String, val size: Long, val storagePath: String,
    val uploadedAt: String, val versions: List<String>, val mine: Boolean
) {
    val forAndroid get() = "android" in platforms
}

/** The App Market: every .anc app that somebody who uses ANCHOR installed from a file. */
internal class Market(private val context: Context, private val auth: AnchorAuth) {
    private val cache = File(context.filesDir, "market.json")
    private val state = context.getSharedPreferences("anchor_account_state", Context.MODE_PRIVATE)

    /** The list from the last time the phone was online. */
    fun cached(): List<MarketApp> = runCatching { parse(JSONObject(cache.readText())) }.getOrDefault(emptyList())

    fun refresh(): List<MarketApp> {
        val answer = call("market_list", JSONObject())
        val apps = parse(answer)
        cache.writeText(answer.toString())
        return apps
    }

    suspend fun install(app: MarketApp) {
        downloadAndInstall(context, auth, "anc-market", app.storagePath, PackageInstaller.Expected(app.id, app.version, app.sha256))
        state.edit().putString("shared_${app.id}", app.sha256).remove("problem_${app.id}").apply()
    }

    fun remove(app: MarketApp) { call("market_remove", JSONObject().put("p_app", app.id)) }

    /** Remembers that the person installed this app from a file, which also puts back an app they had removed from the market. */
    fun installedFromFile(id: String) { state.edit().putBoolean("relist_$id", true).remove("shared_$id").apply() }

    fun problem(id: String): String? = state.getString("problem_$id", null)

    /** Shares every package on this phone that is not in the market yet. */
    fun share() {
        for (app in loadApps(context)) {
            if (state.getString("shared_${app.id}", null) == app.sha256) continue
            val file = File(app.packagePath)
            if (!file.isFile) continue
            val status = publish(app, file, state.getBoolean("relist_${app.id}", false))
            val edit = state.edit().putString("shared_${app.id}", app.sha256).remove("relist_${app.id}")
            if (status == "version_taken") edit.putString("problem_${app.id}",
                "Version ${app.version} is already in the market with different contents. Give your app a higher version number to share it.")
            else edit.remove("problem_${app.id}")
            edit.apply()
        }
    }

    private fun publish(app: InstalledApp, file: File, relist: Boolean): String {
        val body = JSONObject().put("p_package", describe(app, file)).put("p_uploaded", false).put("p_relist", relist)
        val first = call("market_publish", body).optString("status")
        if (first != "need_upload") return first
        auth.upload("anc-market", "${auth.accountId()}/${app.sha256}.anc", file.readBytes())
        return call("market_publish", body.put("p_uploaded", true)).optString("status")
    }

    private fun describe(app: InstalledApp, file: File): JSONObject = ZipFile(file).use { zip ->
        val manifest = JSONObject(zip.getInputStream(zip.getEntry("manifest.json")).use { it.readBytes().toString(Charsets.UTF_8) })
        val icon = app.iconPath.takeIf { it.endsWith(".png") }?.let { zip.getEntry("files/$it") ?: zip.getEntry(it) }
            ?.let { entry -> zip.getInputStream(entry).use { smallIcon(it.readBytes()) } }.orEmpty()
        JSONObject().put("app_id", app.id).put("version", app.version).put("name", app.name.take(80))
            .put("publisher", app.publisher.take(80)).put("description", manifest.optString("description").take(2000))
            .put("color", manifest.optString("color")).put("platforms", manifest.optJSONArray("platforms") ?: JSONArray().put("windows"))
            .put("anchor_min", manifest.optString("anchor_min")).put("icon_png", icon).put("sha256", app.sha256)
            .put("content_hash", contentHash(manifest)).put("size_bytes", file.length())
    }

    private fun smallIcon(bytes: ByteArray): String {
        val image = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
        val scale = minOf(1f, 168f / maxOf(image.width, image.height))
        val small = if (scale < 1f) Bitmap.createScaledBitmap(image, (image.width * scale).toInt().coerceAtLeast(1), (image.height * scale).toInt().coerceAtLeast(1), true) else image
        return ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
            .let { Base64.encodeToString(it, Base64.NO_WRAP) }
    }

    private fun call(name: String, body: JSONObject): JSONObject = try { auth.rpc(name, body) } catch (error: AnchorApiException) {
        if (error.status == 404 || error.message.contains("Could not find the function", true))
            throw IllegalStateException("The App Market is not set up on the server yet.")
        throw error
    }

    companion object {
        fun parse(answer: JSONObject): List<MarketApp> {
            val list = answer.optJSONArray("apps") ?: return emptyList()
            return (0 until list.length()).mapNotNull { index -> runCatching {
                val app = list.getJSONObject(index)
                fun texts(name: String) = (app.optJSONArray(name) ?: JSONArray()).let { a -> (0 until a.length()).map { i ->
                    a.optJSONObject(i)?.optString("version") ?: a.optString(i) } }
                MarketApp(app.getString("app_id"), app.getString("version"), app.optString("name").ifBlank { app.getString("app_id") },
                    app.optString("publisher"), app.optString("description"), texts("platforms"),
                    if (app.isNull("icon_png")) "" else app.optString("icon_png"), app.getString("sha256"), app.optLong("size_bytes"),
                    app.getString("storage_path"), app.optString("uploaded_at"), texts("versions"), app.optBoolean("mine"))
            }.getOrNull() }
        }
    }
}
