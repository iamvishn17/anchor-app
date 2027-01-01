package com.anchor.app.data.local

import android.content.Context
import androidx.work.WorkManager
import java.io.File

/**
 * Removes device-local account state without touching Supabase data.
 * Call only for an explicit sign-out or an actual account switch.
 */
suspend fun clearAccountData(context: Context, dao: AnchorDao) {
    val app = context.applicationContext
    WorkManager.getInstance(app).cancelUniqueWork("anchor-periodic-sync")
    WorkManager.getInstance(app).cancelUniqueWork("anchor-sync-now")
    clearLocalData(app, dao)
}

/** The same cleanup without stopping the workers, so that a sync can call it safely. */
internal suspend fun clearLocalData(app: Context, dao: AnchorDao) {
    dao.clearRecords()
    dao.clearOutbox()
    dao.clearSyncState()
    dao.clearPackageStates()
    File(app.filesDir, "installed-apps.json").delete()
    // With no app installed any more, everything that works in the background stops.
    com.anchor.app.AppCatalog.refreshAll(app, dao)
    File(app.filesDir, "extensions").deleteRecursively()
    File(app.filesDir, "packages").deleteRecursively()
    File(app.filesDir, "doc-images").deleteRecursively()
    File(app.filesDir, "market.json").delete()
    File(app.cacheDir, "shared").deleteRecursively()
    app.getSharedPreferences("anchor_account_state", Context.MODE_PRIVATE).edit().clear().apply()
}

/**
 * Prevents account-local records and installed packages from crossing account boundaries.
 * A same-account reauthentication keeps its unsent local state.
 */
internal fun shouldClearAccountData(
    previousAccount: String?,
    newAccount: String?,
    accountChanged: Boolean,
    hasLocalData: Boolean
): Boolean = accountChanged ||
    (previousAccount != null && previousAccount != newAccount) ||
    (previousAccount == null && hasLocalData)
