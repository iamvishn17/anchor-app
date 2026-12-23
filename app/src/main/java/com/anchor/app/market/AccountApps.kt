package com.anchor.app.market

import android.content.Context
import com.anchor.app.InstalledApp
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.loadApps
import com.anchor.app.packages.PackageInstaller
import com.anchor.app.removeApp
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONObject

/** An app that some device of this account has installed. */
internal data class AccountApp(
    val id: String, val name: String, val version: String, val sha256: String, val storagePath: String,
    val platforms: List<String>, val installed: Boolean
) {
    val forAndroid get() = "android" in platforms
}

internal object AccountApps {
    fun observe(dao: AnchorDao): Flow<List<AccountApp>> =
        dao.observeRecords("anchor", "installed_app").map { rows -> rows.mapNotNull(::read).sortedBy { it.name.lowercase() } }

    fun read(row: RecordEntity): AccountApp? = runCatching {
        val json = JSONObject(row.payloadJson)
        val platforms = json.optJSONArray("platforms")
        AccountApp(
            json.getString("app_id"), json.optString("name").ifBlank { json.getString("app_id") }, json.optString("version"),
            json.optString("sha256"), json.optString("storage_path"),
            if (platforms == null) listOf("windows") else (0 until platforms.length()).map { platforms.optString(it) },
            json.optBoolean("installed", true) && !row.deleted
        )
    }.getOrNull()

    /** Apps from other devices that this phone could install or update. */
    fun waiting(account: List<AccountApp>, here: List<InstalledApp>): List<AccountApp> = account.filter { app ->
        val local = here.firstOrNull { it.id == app.id }
        app.installed && app.forAndroid && app.storagePath.isNotBlank() && app.sha256.isNotBlank() &&
            (local == null || (!local.sha256.equals(app.sha256, true) && compareVersions(app.version, local.version) >= 0))
    }

    /** Removes apps here that were uninstalled on another device. An app this phone still has to upload stays. */
    suspend fun removeUninstalled(context: Context, dao: AnchorDao) {
        val pending = dao.pendingPackageStates().map { it.appId }.toSet()
        for (app in loadApps(context)) {
            if (app.id in pending) continue
            val row = dao.record("anchor", "installed_app", com.anchor.app.data.local.AnchorIds.installedAppRecordId(app.id)) ?: continue
            if (row.syncState != "synced") continue
            if (row.deleted || read(row)?.installed == false) { removeApp(context, app.id); dao.deletePackageState(app.id) }
        }
    }

    suspend fun install(context: Context, auth: AnchorAuth, app: AccountApp) =
        downloadAndInstall(context, auth, "anc-packages", app.storagePath, PackageInstaller.Expected(app.id, app.version, app.sha256))
}

internal suspend fun downloadAndInstall(
    context: Context, auth: AnchorAuth, bucket: String, path: String, expected: PackageInstaller.Expected
) {
    val file = File(context.cacheDir, "download-${UUID.randomUUID()}.anc")
    try {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { auth.download(bucket, path, file) }
        PackageInstaller(context).install(file, expected)
    } finally { file.delete() }
}
