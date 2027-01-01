package com.anchor.app

import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.auth.AnchorAuthGate
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.PackageStateEntity
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.local.WidgetLayoutEditor
import com.anchor.app.data.sync.AnchorSyncScheduler
import com.anchor.app.packages.PackageInstaller
import com.anchor.app.ui.components.*
import java.io.File
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject

internal val localDateSaver = androidx.compose.runtime.saveable.Saver<java.time.LocalDate, String>(
    save = { it.toString() },
    restore = { java.time.LocalDate.parse(it) }
)

class MainActivity : ComponentActivity() {
    private lateinit var taskDb: TaskDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        taskDb = TaskDatabase(this)
        // A fresh start, not a rotation: also when Android kept the process after the app was swiped away.
        AnchorAuth.get(this).let { if (savedInstanceState == null && it.untrusted) it.clearSession() }
        setContent {
            AnchorTheme.Apply(this)
            val dark = AnchorTheme.dark
            SideEffect {
                window.decorView.setBackgroundColor(CanvasBg.toArgb())
                window.statusBarColor = TopBarBg.toArgb()
                window.navigationBarColor = CanvasBg.toArgb()
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = !dark
                bars.isAppearanceLightNavigationBars = !dark
                bars.show(WindowInsetsCompat.Type.statusBars())
            }
            MaterialTheme(
                colorScheme = (if (dark) darkColorScheme() else lightColorScheme()).copy(
                    primary = Ink, secondary = Accent, background = CanvasBg,
                    surface = CardBg, onSurface = Ink, onBackground = Ink, error = Red
                )
            ) {
                val auth = remember { AnchorAuth.get(this@MainActivity) }
                var signedIn by remember { mutableStateOf(auth.isSignedIn()) }
                var authMessage by remember { mutableStateOf<String?>(null) }
                LaunchedEffect(auth) {
                    auth.accountState.collect { account ->
                        if (account == null && auth.consumeSessionExpired()) {
                            authMessage = "Please sign in again. Your unsent changes are still on this phone."
                        }
                        // Signing in is reported by the sign-in page, after it has removed another
                        // account's local data. Reacting here would close that page too early.
                        if (account == null) signedIn = false
                    }
                }
                LaunchedEffect(signedIn) {
                    if (signedIn) {
                        AnchorSyncScheduler.schedule(this@MainActivity)
                        AnchorSyncScheduler.runNow(this@MainActivity)
                    }
                }
                Box(Modifier.fillMaxSize().background(TopBarBg).statusBarsPadding()) {
                    if (signedIn) {
                        AnchorApp(
                            taskDb = taskDb, auth = auth, onSignOut = { authMessage = null; signedIn = false },
                            install = { uri -> installAnc(uri) }
                        )
                    } else {
                        AnchorAuthGate(auth, sessionMessage = authMessage) { authMessage = null; signedIn = true }
                    }
                }
            }
        }
    }

    private suspend fun installAnc(uri: Uri): String = PackageInstaller(applicationContext).install(uri)

}

data class InstalledApp(
    val id: String, val name: String, val version: String,
    val description: String, val publisher: String, val androidSupport: Boolean,
    val packagePath: String, val sha256: String, val signer: String, val platforms: List<String>,
    val iconPath: String = ""
)

internal fun loadApps(context: android.content.Context): List<InstalledApp> {
    val f = File(context.filesDir, "installed-apps.json")
    if (!f.exists()) return emptyList()
    return try {
        val a = JSONArray(f.readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            InstalledApp(o.optString("id"), o.optString("name"), o.optString("version"),
                o.optString("description"), o.optString("publisher"), o.optBoolean("androidSupport"),
                o.optString("packagePath"), o.optString("sha256"), o.optString("signer"),
                (o.optJSONArray("platforms") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) } },
                o.optString("iconPath"))
        }
    } catch (_: Exception) { emptyList() }
}

internal fun removeApp(context: android.content.Context, id: String) {
    val root = File(context.filesDir, "extensions/$id")
    root.deleteRecursively()
    val f = File(context.filesDir, "installed-apps.json")
    if (f.exists()) {
        val old = JSONArray(f.readText())
        val next = JSONArray()
        for (i in 0 until old.length()) {
            val o = old.getJSONObject(i)
            if (o.optString("id") != id) next.put(o)
            else o.optString("packagePath").takeIf { it.isNotBlank() }?.let { File(it).delete() }
        }
        f.writeText(next.toString(2))
    }
}

class TaskDatabase(
    context: android.content.Context,
    private val dao: com.anchor.app.data.local.AnchorDao = AnchorDatabase.get(context).dao()
) {
    fun observeWidgetLayout(surface: String): Flow<List<String>> {
        val id = AnchorIds.anchorRecordId("layout:$surface")
        return dao.observeRecord("anchor", "layout", id).map { row ->
            WidgetLayoutEditor.placements(row?.payloadJson ?: defaultLayout(surface))
        }
    }
    private fun defaultLayout(surface: String): String = WidgetLayoutEditor.change(
        "{}", "task-tracker", if (surface == "dashboard") "today" else "open-tasks", add = true
    )
    suspend fun changeWidgetPlacement(surface: String, app: String, widget: String, add: Boolean) {
        val id = AnchorIds.anchorRecordId("layout:$surface")
        val current = dao.record("anchor", "layout", id)
        val payload = WidgetLayoutEditor.change(current?.payloadJson ?: defaultLayout(surface), app, widget, add)
        dao.saveLocalChange(
            RecordEntity("anchor", "layout", id, payload, System.currentTimeMillis()), "upsert"
        )
    }
    private val profileId = AnchorIds.anchorRecordId("profile")
    fun observeProfileName(): Flow<String> = dao.observeRecord("anchor", "profile", profileId).map { row ->
        if (row == null || row.deleted) "" else
            runCatching { JSONObject(row.payloadJson) }.getOrNull()?.takeUnless { it.isNull("name") }?.optString("name").orEmpty().trim()
    }
    suspend fun saveProfileName(name: String) {
        val current = dao.record("anchor", "profile", profileId)
        val payload = (current?.let { runCatching { JSONObject(it.payloadJson) }.getOrNull() } ?: JSONObject())
            .put("name", name.trim().take(80))
        dao.saveLocalChange(RecordEntity("anchor", "profile", profileId, payload.toString(), System.currentTimeMillis()), "upsert")
    }
    suspend fun registerInstalledApp(app: InstalledApp, auth: AnchorAuth) {
        val account = auth.accountId() ?: throw IllegalStateException("Sign in before syncing installed apps.")
        val storagePath = "$account/${app.sha256}.anc"
        dao.putPackageState(
            PackageStateEntity(
                appId = app.id,
                version = app.version,
                sha256 = app.sha256,
                localPath = app.packagePath,
                storagePath = storagePath,
                state = "publish_pending",
                updatedAt = System.currentTimeMillis()
            )
        )
    }
    suspend fun unregisterApp(appId: String) {
        dao.deletePackageState(appId)
        val recordId = AnchorIds.installedAppRecordId(appId)
        val current = dao.record("anchor", "installed_app", recordId) ?: return
        val payload = JSONObject(current.payloadJson).put("app_id", appId).put("installed", false)
        dao.saveLocalChange(current.copy(payloadJson = payload.toString(), updatedAt = System.currentTimeMillis()), "upsert")
    }
}
