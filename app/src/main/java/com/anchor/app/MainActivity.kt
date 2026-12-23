package com.anchor.app

import android.content.ContentValues
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.Uri
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.graphics.toArgb
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile
import kotlinx.coroutines.launch
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.auth.AnchorAuthGate
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.local.clearAccountData
import com.anchor.app.data.sync.AnchorSyncScheduler
import com.anchor.app.data.sync.AnchorSyncEngine
import com.anchor.app.runtime.AncAppWorkspace

internal var Ink = Color(0xFF17191C)
internal var Muted = Color(0xFF777D86)
internal val Accent = Color(0xFFEF6B3A)
internal var CanvasBg = Color(0xFFF4F5F6)
internal var Line = Color(0xFFE8EAED)
internal var Green = Color(0xFF27966F)
internal var Red = Color(0xFFD94B4B)
internal var CardBg = Color.White
internal var IsDark = false

private val localDateSaver = androidx.compose.runtime.saveable.Saver<java.time.LocalDate, String>(
    save = { it.toString() },
    restore = { java.time.LocalDate.parse(it) }
)

class MainActivity : ComponentActivity() {
    private lateinit var taskDb: TaskDatabase

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        taskDb = TaskDatabase(this)
        setContent {
            IsDark = false
            Ink = Color(0xFF17191C)
            Muted = Color(0xFF777D86)
            CanvasBg = Color(0xFFF4F5F6)
            CardBg = Color.White
            Line = Color(0xFFE8EAED)
            Green = Color(0xFF27966F)
            Red = Color(0xFFD94B4B)
            SideEffect {
                window.decorView.setBackgroundColor(CanvasBg.toArgb())
                window.statusBarColor = CanvasBg.toArgb()
                window.navigationBarColor = CanvasBg.toArgb()
                val bars = WindowCompat.getInsetsController(window, window.decorView)
                bars.isAppearanceLightStatusBars = true
                bars.isAppearanceLightNavigationBars = true
                bars.show(WindowInsetsCompat.Type.statusBars())
            }
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Ink, secondary = Accent, background = CanvasBg,
                    surface = CardBg, onSurface = Ink, onBackground = Ink, error = Red
                )
            ) {
                val auth = remember { AnchorAuth.get(this@MainActivity) }
                var signedIn by remember { mutableStateOf(auth.isSignedIn()) }
                LaunchedEffect(auth) {
                    auth.accountState.collect { account -> signedIn = account != null }
                }
                LaunchedEffect(signedIn) {
                    if (signedIn) {
                        AnchorSyncScheduler.schedule(this@MainActivity)
                        AnchorSyncScheduler.runNow(this@MainActivity)
                    }
                }
                Box(Modifier.fillMaxSize().statusBarsPadding()) {
                    if (signedIn) {
                        AnchorApp(
                            taskDb = taskDb, auth = auth, onSignOut = { signedIn = false },
                            install = { uri -> installAnc(uri) }
                        )
                    } else {
                        AnchorAuthGate(auth) { signedIn = true }
                    }
                }
            }
        }
    }

    private fun installAnc(uri: Uri): String {
        val temp = File(cacheDir, "incoming.anc")
        contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { output -> input.copyTo(output) } }
            ?: throw IllegalArgumentException("Could not read the selected package.")
        if (temp.length() > 50L * 1024 * 1024) throw IllegalArgumentException("Package exceeds the 50 MB limit.")

        ZipFile(temp).use { zip ->
            val manifestEntry = zip.getEntry("manifest.json")
                ?: throw IllegalArgumentException("This .anc package has no manifest.json.")
            val manifestText = zip.getInputStream(manifestEntry).bufferedReader().use { it.readText() }
            val manifest = JSONObject(manifestText)
            val id = manifest.optString("id")
            val name = manifest.optString("name", id)
            val version = manifest.optString("version", "")
            val publisher = manifest.optString("publisher", "")
            require(id.matches(Regex("[a-z0-9][a-z0-9-]{1,47}")) && id != "anchor") { "Invalid application ID." }
            require(version.matches(Regex("[0-9A-Za-z][0-9A-Za-z.+-]{0,31}"))) { "Invalid application version." }
            require(name.isNotBlank() && publisher.isNotBlank()) { "Package name and publisher are required." }
            require(manifest.optInt("format", 0) in 1..2) { "Unsupported .anc package format." }
            require(temp.length() <= 50L * 1024 * 1024) { "This package exceeds the 50 MB Supabase package limit." }

            val declared = manifest.optJSONArray("files") ?: JSONArray()
            require(declared.length() > 0) { "The package does not declare any files." }
            val declaredPaths = mutableSetOf<String>()
            var total = 0L
            for (i in 0 until declared.length()) {
                val item = declared.getJSONObject(i)
                val path = item.getString("path")
                require(declaredPaths.add(path)) { "The package lists $path more than once." }
                val pathParts = path.split("/")
                require(path.isNotBlank() && !path.startsWith("/") &&
                    pathParts.all { it.isNotEmpty() && it != "." && it != ".." } &&
                    !path.contains('\\') && !path.contains(':')) { "Unsafe package path: $path" }
                val extension = path.substringAfterLast('.', "").lowercase()
                require(extension in setOf("py", "json", "txt", "md", "qss", "png", "svg")) { "Unsupported package file type: $path" }
                if (manifest.optInt("format") == 2) {
                    require(path.startsWith("windows/app/") || path.startsWith("android/")) { "Invalid format-2 package path: $path" }
                } else {
                    require(path.startsWith("app/")) { "Legacy packages may only contain app/ files." }
                }
                val entry = zip.getEntry("files/$path") ?: zip.getEntry(path)
                    ?: throw IllegalArgumentException("Package file missing: $path")
                total += entry.size
                require(total <= 100L * 1024 * 1024) { "Unpacked package exceeds 100 MB." }
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                val expected = item.optString("sha256")
                if (manifest.optInt("format") == 2) require(expected.matches(Regex("[0-9a-fA-F]{64}"))) { "Missing checksum for $path." }
                if (expected.isNotBlank()) {
                    val actual = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
                    require(actual.equals(expected, ignoreCase = true)) { "Checksum failed for $path." }
                }
            }

            val extensionsRoot = File(filesDir, "extensions").canonicalFile
            val target = File(extensionsRoot, "$id/$version").canonicalFile
            require(target.parentFile?.parentFile == extensionsRoot &&
                target.parentFile?.name == id && target.name == version) {
                "Unsafe application installation folder."
            }
            if (target.exists()) target.deleteRecursively()
            require(target.mkdirs() || target.isDirectory) { "Could not create the application folder." }
            for (i in 0 until declared.length()) {
                val item = declared.getJSONObject(i)
                val path = item.getString("path")
                val entry = zip.getEntry("files/$path") ?: zip.getEntry(path)!!
                val out = File(target, path)
                require(out.canonicalPath.startsWith(target.canonicalPath + File.separator)) { "Unsafe output path." }
                out.parentFile?.mkdirs()
                zip.getInputStream(entry).use { input -> out.outputStream().use { output -> input.copyTo(output) } }
            }

            val packageDir = File(filesDir, "packages").apply { mkdirs() }
            val savedPackage = File(packageDir, "$id-$version.anc")
            temp.copyTo(savedPackage, overwrite = true)
            val packageSha = MessageDigest.getInstance("SHA-256").digest(savedPackage.readBytes())
                .joinToString("") { "%02x".format(it) }
            val signer = manifest.optJSONObject("signature")?.optString("key_id").orEmpty()
            val platformList = manifest.optJSONArray("platforms") ?: JSONArray().put("windows")
            val androidImplementation = manifest.optJSONObject("implementations")?.optJSONObject("android")
            val declaresAndroid = (0 until platformList.length()).any { platformList.optString(it) == "android" }
            val androidSupported = if (declaresAndroid && androidImplementation != null) {
                val androidEntryPath = androidImplementation.optString("entry")
                require(androidEntryPath in declaredPaths) { "The Android entry is not covered by the package checksum list." }
                require(androidImplementation.optString("runtime") == "anchor.compose-schema.v1" &&
                    androidEntryPath.startsWith("android/") && androidEntryPath.endsWith(".json")) {
                    "This package declares an unsupported Android runtime."
                }
                val androidEntry = zip.getEntry("files/$androidEntryPath")
                    ?: throw IllegalArgumentException("The Android implementation file is missing.")
                val appSpec = JSONObject(zip.getInputStream(androidEntry).bufferedReader().use { it.readText() })
                require(appSpec.optString("runtime") == "anchor.compose-schema.v1" &&
                    appSpec.optString("app_id") == id) {
                    "The Android descriptor must contain a supported runtime and matching app_id."
                }
                // The schema is platform-neutral. A package can be installed even when this
                // Android release has not yet implemented one of its declared screen types.
                true
            } else false
            require(!declaresAndroid || androidSupported) { "The package declares Android support but has no supported Android implementation." }
            val registry = File(filesDir, "installed-apps.json")
            val old = if (registry.exists()) JSONArray(registry.readText()) else JSONArray()
            val updated = JSONArray()
            for (i in 0 until old.length()) {
                val existing = old.getJSONObject(i)
                if (existing.optString("id") != id) updated.put(existing)
            }
            val declaredAndroidIcon = manifest.optJSONObject("icons")?.optString("android")
                ?.takeIf { it.isNotBlank() }
            val iconPath = declaredAndroidIcon
                ?: if (manifest.optInt("format") == 2 && declaredPaths.contains("android/icon.png")) "android/icon.png"
                else manifest.optString("icon")
            require(iconPath.isBlank() || iconPath in declaredPaths) {
                "The Android icon must be included in the package file list."
            }
            val app = JSONObject().put("id", id).put("name", name).put("version", version)
                .put("description", manifest.optString("description"))
                .put("publisher", manifest.optString("publisher"))
                .put("installedAt", System.currentTimeMillis())
                .put("path", "extensions/$id/$version")
                .put("packagePath", savedPackage.absolutePath)
                .put("sha256", packageSha).put("signer", signer).put("platforms", platformList)
                .put("androidSupport", androidSupported).put("iconPath", iconPath)
            updated.put(app)
            registry.writeText(updated.toString(2))
            temp.delete()
            return "$name installed successfully."
        }
    }
}

data class InstalledApp(
    val id: String, val name: String, val version: String,
    val description: String, val publisher: String, val androidSupport: Boolean,
    val packagePath: String, val sha256: String, val signer: String, val platforms: List<String>,
    val iconPath: String = ""
)

private fun loadApps(context: android.content.Context): List<InstalledApp> {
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

private fun removeApp(context: android.content.Context, id: String) {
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

class TaskDatabase(context: android.content.Context) {
    private val dao = AnchorDatabase.get(context).dao()
    private val localTime = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    suspend fun all(): List<TaskItem> = dao.allTasks().map { row ->
        val payload = JSONObject(row.payloadJson)
        TaskItem(row.id, payload.optString("title"), payload.optString("due").takeIf { it.isNotBlank() && it != "null" },
            payload.optInt("priority", 1), payload.optString("status", "todo"), payload.optString("notes", ""),
            payload.optString("created_at"), payload.optString("finished_at").takeIf { it.isNotBlank() && it != "null" })
    }
    suspend fun add(title: String, due: String, priority: Int) {
        val clean = TaskRules.cleanTitle(title)
        require(clean.isNotEmpty()) { "Give the task a title." }
        require(clean.length <= 200) { "Task titles must be 200 characters or fewer." }
        val dueDate = due.trim().takeIf { it.isNotEmpty() }?.let {
            try { java.time.LocalDate.parse(it).toString() }
            catch (_: Exception) { throw IllegalArgumentException("The due date must look like 2026-12-31, or be left empty.") }
        }
        val id = java.util.UUID.randomUUID().toString().lowercase()
        val now = System.currentTimeMillis()
        val stamp = java.time.LocalDateTime.now().format(localTime)
        val payload = JSONObject().put("title", clean).put("notes", "").put("priority", priority.coerceIn(0,2))
            .put("status", "todo").put("due", dueDate ?: JSONObject.NULL)
            .put("finished_at", JSONObject.NULL).put("created_at", stamp)
        dao.saveLocalChange(RecordEntity("task-tracker", "task", id, payload.toString(), now), "upsert")
    }
    suspend fun advance(id: String, status: String) {
        val current = dao.record("task-tracker", "task", id) ?: return
        val payload = JSONObject(current.payloadJson)
        val next = when(status) { "todo" -> "doing"; "doing" -> "done"; else -> "todo" }
        payload.put("status", next)
        payload.put("finished_at", if (next == "done") java.time.LocalDateTime.now().format(localTime) else JSONObject.NULL)
        dao.saveLocalChange(current.copy(payloadJson=payload.toString(), updatedAt=System.currentTimeMillis(), deleted=false), "upsert")
    }
    suspend fun complete(id: String) {
        val current = dao.record("task-tracker", "task", id) ?: return
        val payload = JSONObject(current.payloadJson)
        if (payload.optString("status") == "done") return
        payload.put("status", "done")
        payload.put("finished_at", java.time.LocalDateTime.now().format(localTime))
        dao.saveLocalChange(current.copy(payloadJson=payload.toString(), updatedAt=System.currentTimeMillis(), deleted=false), "upsert")
    }
    suspend fun delete(id: String) {
        val current = dao.record("task-tracker", "task", id) ?: return
        dao.saveLocalChange(current.copy(payloadJson="{}", updatedAt=System.currentTimeMillis(), deleted=true), "delete")
    }
    fun observeWidgetLayout(surface: String): Flow<List<String>> {
        val id = AnchorIds.anchorRecordId("layout:$surface")
        return dao.observeRecord("anchor", "layout", id).map { row ->
            if (row == null) return@map if (surface == "dashboard")
                listOf("task-tracker::today") else listOf("task-tracker::open-tasks")
            val widgets = JSONObject(row.payloadJson).optJSONArray("widgets") ?: JSONArray()
            (0 until widgets.length()).mapNotNull { index ->
                widgets.optJSONObject(index)?.let { item ->
                    val app = item.optString("app")
                    val widget = item.optString("widget")
                    if (app.isNotBlank() && widget.isNotBlank()) "$app::$widget" else null
                }
            }
        }
    }
    suspend fun changeWidgetPlacement(surface: String, app: String, widget: String, add: Boolean) {
        val id = AnchorIds.anchorRecordId("layout:$surface")
        val current = dao.record("anchor", "layout", id)
        val payload = runCatching { JSONObject(current?.payloadJson ?: "{}") }.getOrDefault(JSONObject())
        val existing = payload.optJSONArray("widgets") ?: JSONArray()
        val next = JSONArray()
        var found = false
        for (index in 0 until existing.length()) {
            val item = existing.opt(index)
            val matches = item is JSONObject &&
                item.optString("app") == app && item.optString("widget") == widget
            if (matches) {
                found = true
                if (!add) continue
            }
            next.put(item)
        }
        if (add && !found) next.put(JSONObject().put("app", app).put("widget", widget))
        payload.put("widgets", next)
        dao.saveLocalChange(
            RecordEntity("anchor", "layout", id, payload.toString(), System.currentTimeMillis()), "upsert"
        )
    }
    suspend fun productivityApps(): List<String> {
        val id = AnchorIds.anchorRecordId("productivity-apps")
        val row = dao.record("anchor", "productivity", id) ?: return listOf("task-tracker")
        val apps = JSONObject(row.payloadJson).optJSONArray("apps") ?: JSONArray()
        return (0 until apps.length()).map { apps.optString(it) }
    }
    suspend fun saveProductivityApps(apps: List<String>) {
        val id = AnchorIds.anchorRecordId("productivity-apps")
        val payload = JSONObject().put("apps", JSONArray(apps.distinct()))
        dao.saveLocalChange(RecordEntity("anchor", "productivity", id, payload.toString(), System.currentTimeMillis()), "upsert")
    }
    suspend fun registerInstalledApp(app: InstalledApp, auth: AnchorAuth) {
        val account = auth.accountId() ?: throw IllegalStateException("Sign in before syncing installed apps.")
        val storagePath = "$account/${app.sha256}.anc"
        auth.uploadPackage(storagePath, File(app.packagePath).readBytes())
        val payload = JSONObject().put("app_id", app.id).put("name", app.name).put("version", app.version)
            .put("sha256", app.sha256).put("storage_path", storagePath).put("signer", app.signer)
            .put("platforms", JSONArray(app.platforms)).put("installed", true)
        val recordId = AnchorIds.installedAppRecordId(app.id)
        dao.saveLocalChange(RecordEntity("anchor", "installed_app", recordId, payload.toString(), System.currentTimeMillis()), "upsert")
    }
    suspend fun unregisterApp(appId: String) {
        val recordId = AnchorIds.installedAppRecordId(appId)
        val current = dao.record("anchor", "installed_app", recordId) ?: return
        val payload = JSONObject(current.payloadJson).put("app_id", appId).put("installed", false)
        dao.saveLocalChange(current.copy(payloadJson = payload.toString(), updatedAt = System.currentTimeMillis()), "upsert")
    }
}
data class TaskItem(
    val id: String, val title: String, val due: String?, val priority: Int,
    val status: String, val notes: String, val createdAt: String = "", val finishedAt: String? = null
)

private enum class Section(val label: String) { APPS("Apps"), DASHBOARD("Dashboard"), SERVICES("Services") }

@Composable
private fun AnchorApp(taskDb: TaskDatabase, auth: AnchorAuth, onSignOut: () -> Unit, install: (Uri) -> String) {
    val context = LocalContext.current
    val appScope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val syncDao = remember { AnchorDatabase.get(context).dao() }
    val pendingCount by syncDao.observePendingCount().collectAsState(initial = 0)
    val failedCount by syncDao.observeFailedCount().collectAsState(initial = 0)
    var pendingChanges by remember { mutableIntStateOf(0) }
    var confirmSignOut by remember { mutableStateOf(false) }
    var showSettings by remember { mutableStateOf(false) }
    LaunchedEffect(showSettings) { if (showSettings) pendingChanges = syncDao.pendingCount() }
    BackHandler(enabled = showSettings || selectedApp != null || section != Section.DASHBOARD) {
        when {
            showSettings -> showSettings = false
            selectedApp != null -> selectedApp = null
            else -> section = Section.DASHBOARD
        }
    }
    var section by rememberSaveable { mutableStateOf(Section.DASHBOARD) }
    var apps by remember { mutableStateOf(loadApps(context)) }
    var selectedApp by rememberSaveable { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var taskVersion by remember { mutableIntStateOf(0) }
    var taskItems by remember { mutableStateOf<List<TaskItem>>(emptyList()) }
    LaunchedEffect(taskVersion) { taskItems = withContext(kotlinx.coroutines.Dispatchers.IO) { taskDb.all() } }
    var serverDraft by remember { mutableStateOf(auth.serverUrl()) }
    var keyDraft by remember { mutableStateOf(auth.apiKey()) }
    var syncRunning by remember { mutableStateOf(false) }
    var networkAvailable by remember { mutableStateOf(isNetworkAvailable(context)) }
    DisposableEffect(context) {
        val manager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { networkAvailable = true }
            override fun onLost(network: android.net.Network) { networkAvailable = isNetworkAvailable(context) }
        }
        manager.registerDefaultNetworkCallback(callback)
        onDispose { runCatching { manager.unregisterNetworkCallback(callback) } }
    }

    val syncStatus = when {
        syncRunning -> "Syncing"
        !networkAvailable -> "Offline"
        failedCount > 0 -> "Sync error"
        pendingCount > 0 -> "Waiting to sync"
        else -> "Synced"
    }
    fun manualSync(showResult: Boolean = false) {
        appScope.launch {
            if (syncRunning) return@launch
            syncRunning = true
            try {
                withContext(kotlinx.coroutines.Dispatchers.IO) { AnchorSyncEngine(context, auth, syncDao).sync() }
                taskVersion++
                apps = loadApps(context)
                if (showResult) notice = "All local changes are synced."
            } catch (e: Exception) {
                if (showResult) notice = if (!isNetworkAvailable(context)) "Saved on this device. Sync will resume when online."
                    else "Changes remain saved locally. Sync failed."
            } finally { syncRunning = false }
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) manualSync(showResult = false)
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                kotlinx.coroutines.delay(60_000)
                manualSync(showResult = false)
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                notice = install(uri)
                apps = loadApps(context)
                apps.lastOrNull()?.let { installed ->
                    appScope.launch {
                        try {
                            withContext(kotlinx.coroutines.Dispatchers.IO) { taskDb.registerInstalledApp(installed, auth) }
                            AnchorSyncScheduler.runNow(context)
                        } catch (e: Exception) {
                            error = "Installed locally, but package sync could not be completed: ${e.message ?: "connection error"}"
                        }
                    }
                }
                section = Section.APPS
            } catch (e: Exception) {
                error = e.message ?: "Installation failed."
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(CanvasBg)) {
        val tablet = maxWidth >= 760.dp
        Column(Modifier.fillMaxSize()) {
            if (tablet) {
                TabletHeader(section, onSelect = { section = it; selectedApp = null }, onSettings = { showSettings = true }, onAccount = { showSettings = true }, syncStatus = syncStatus, onSync = { manualSync(showResult = true) })
            } else {
                PhoneHeader(onAccount = { showSettings = true }, syncStatus = syncStatus, onSync = { manualSync() })
            }
            AnimatedContent(
                targetState = section to selectedApp,
                transitionSpec = {
                    val initialIndex = pageOrder(initialState.first, initialState.second)
                    val targetIndex = pageOrder(targetState.first, targetState.second)
                    val toEarlier = targetIndex < initialIndex
                    val enter = if (toEarlier) slideInHorizontally { width -> -width / 3 } else slideInHorizontally { width -> width / 3 }
                    val exit = if (toEarlier) slideOutHorizontally { width -> width / 3 } else slideOutHorizontally { width -> -width / 3 }
                    (enter + fadeIn()).togetherWith(exit + fadeOut())
                },
                label = "anchor-page-transition"
            ) { (activeSection, activeApp) ->
                when {
                    activeApp == "__productivity__" -> ProductivityScreen(taskDb, taskItems, apps, taskVersion, tablet, onChanged = { taskVersion++; AnchorSyncScheduler.runNow(context) }, onBack = { selectedApp = null })
                    activeApp == "task-tracker" -> TasksScreen(
                        taskDb, taskVersion, tablet,
                        onChanged = { taskVersion++; AnchorSyncScheduler.runNow(context) },
                        onBack = { selectedApp = null }
                    )
                    activeApp != null -> {
                        val runtimeApp = apps.firstOrNull { it.id == activeApp }
                        if (runtimeApp != null && runtimeApp.androidSupport) {
                            AncAppWorkspace(context, runtimeApp.id, runtimeApp.version, syncDao) { selectedApp = null }
                        } else {
                            Column(Modifier.fillMaxSize().padding(24.dp)) {
                                TextButton(onClick = { selectedApp = null }) { Text("Back") }
                                Text(runtimeApp?.name ?: "Application unavailable", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                                Text("This application does not provide a supported Android implementation.", color = Muted)
                            }
                        }
                    }
                    activeSection == Section.DASHBOARD -> DashboardScreen(taskDb, taskItems, apps, tablet, pendingCount, failedCount, onOpenTasks = { selectedApp = "task-tracker" }, onTaskComplete = { id -> appScope.launch { taskDb.complete(id); taskVersion++; AnchorSyncScheduler.runNow(context) } }, onOpenProductivity = { selectedApp = "__productivity__" })
                    activeSection == Section.APPS -> AppsScreen(
                        apps, tablet, context,
                        onInstall = { picker.launch(arrayOf("*/*")) },
                        onOpen = { app -> if (app.androidSupport) selectedApp = app.id else notice = "This package is installed, but it does not contain an Android implementation yet." },
                        onRemove = { app ->
                            removeApp(context, app.id)
                            apps = loadApps(context)
                            appScope.launch { taskDb.unregisterApp(app.id); AnchorSyncScheduler.runNow(context) }
                            notice = "${app.name} removed on this account's devices."
                        }
                    )
                    else -> ServicesScreen(taskDb, taskItems, apps, tablet, onTaskComplete = { id -> appScope.launch { taskDb.complete(id); taskVersion++; AnchorSyncScheduler.runNow(context) } }, onOpenTasks = { selectedApp = "task-tracker" })
                }
            }
        }
        if (!tablet && selectedApp == null) {
            PhoneFloatingControls(
                section = section,
                onSelect = { section = it; selectedApp = null },
                onSettings = { showSettings = true },
                onAccount = { showSettings = true },
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp)
            )
        }
    }

    notice?.let { message ->
        LaunchedEffect(message) { kotlinx.coroutines.delay(3200); notice = null }
        SnackbarHost(hostState = remember { SnackbarHostState() }, modifier = Modifier.padding(12.dp).wrapContentSize(Alignment.BottomCenter)) {
            Snackbar { Text(message) }
        }
    }
    error?.let { message ->
        AlertDialog(onDismissRequest = { error = null }, title = { Text("Installation failed") },
            text = { Text(message) }, confirmButton = { TextButton(onClick = { error = null }) { Text("OK") } })
    }
    if (showSettings) {
        AlertDialog(
            onDismissRequest = { showSettings = false },
            title = { Text("ANCHOR settings") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Account", fontWeight = FontWeight.SemiBold)
                    Text("Signed in as ${auth.username() ?: "ANCHOR user"}", color = Muted, fontSize = 13.sp)
                    OutlinedTextField(serverDraft, { serverDraft = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Supabase project URL") })
                    OutlinedTextField(keyDraft, { keyDraft = it }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Supabase publishable key") })
                    Text("Use a publishable key only. Never use a service_role or secret key.", color = Muted, fontSize = 11.sp)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    try { auth.saveSupabaseConfig(serverDraft, keyDraft); showSettings = false; AnchorSyncScheduler.runNow(context) }
                    catch (e: Exception) { error = e.message }
                }) { Text("Save") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = { showSettings = false }) { Text("Close") }
                    TextButton(onClick = { confirmSignOut = true }) { Text("Sign out", color = Red) }
                }
            }
        )
    }
    if (confirmSignOut) {
        AlertDialog(
            onDismissRequest = { confirmSignOut = false },
            title = { Text("Sign out of ANCHOR?") },
            text = {
                Text(if (pendingChanges > 0)
                    "$pendingChanges changes have not been uploaded. Signing out will delete this device's local account data and pending changes."
                else "This removes the account's local data from this device. Your server data remains available when you sign in again.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmSignOut = false
                    appScope.launch {
                        withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { AnchorSyncEngine(context, auth, syncDao).sync() }
                            clearAccountData(context, syncDao)
                            auth.revokeAndClear()
                        }
                        apps = emptyList()
                        selectedApp = null
                        onSignOut()
                    }
                }) { Text("Sign out", color = Red) }
            },
            dismissButton = { TextButton(onClick = { confirmSignOut = false }) { Text("Cancel") } }
        )
    }
}

@Composable
private fun TabletHeader(section: Section, onSelect: (Section) -> Unit, onSettings: () -> Unit, onAccount: () -> Unit, syncStatus: String, onSync: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 30.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("ANCHOR", color = Ink, fontSize = 19.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
        Spacer(Modifier.width(18.dp))
        Surface(shape = RoundedCornerShape(40.dp), color = CardBg, shadowElevation = 3.dp, modifier = Modifier.weight(1f).widthIn(max = 520.dp)) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(5.dp)) {
                val tabWidth = maxWidth / 3
                val index = Section.values().indexOf(section).coerceAtLeast(0)
                val capsuleX by animateDpAsState(tabWidth * index, tween(280), label = "tablet-nav-capsule")
                Box(Modifier.offset(x = capsuleX).width(tabWidth).height(42.dp).clip(RoundedCornerShape(30.dp)).background(Ink))
                Row(Modifier.fillMaxWidth()) {
                    Section.values().forEach { item ->
                        Box(Modifier.weight(1f).height(42.dp).clip(RoundedCornerShape(30.dp)).clickable { onSelect(item) }, contentAlignment = Alignment.Center) {
                            Text(item.label, color = if (section == item) (if (IsDark) Color(0xFF111316) else Color.White) else Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.width(12.dp))
        SyncStatusButton(syncStatus, onSync)
        IconButton(onClick = onSettings) { Icon(Icons.Rounded.Settings, "Settings", tint = Ink) }
        IconButton(onClick = onAccount) { Icon(Icons.Rounded.AccountCircle, "Account", tint = Ink) }
    }
}

@Composable
private fun PhoneHeader(onAccount: () -> Unit, syncStatus: String, onSync: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("ANCHOR", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp)
        Spacer(Modifier.weight(1f))
        SyncStatusButton(syncStatus, onSync)
        IconButton(onClick = onAccount) { Icon(Icons.Rounded.AccountCircle, "Account", tint = Ink) }
    }
}
@Composable
private fun SyncStatusButton(status: String, onClick: () -> Unit) {
    val tint = when (status) { "Synced" -> Green; "Syncing" -> Accent; "Sync error" -> Red; else -> Muted }
    IconButton(onClick = onClick) { Icon(Icons.Rounded.Wifi, "Sync status: $status. Tap to sync now.", tint = tint) }
}

private fun isNetworkAvailable(context: android.content.Context): Boolean {
    val manager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val network = manager.activeNetwork ?: return false
    val capabilities = manager.getNetworkCapabilities(network) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
        capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
}

private fun pageOrder(section: Section, app: String?): Int =
    if (app != null) 3 else when (section) { Section.APPS -> 0; Section.DASHBOARD -> 1; Section.SERVICES -> 2 }

@Composable
private fun PhoneFloatingControls(
    section: Section,
    onSelect: (Section) -> Unit,
    onSettings: () -> Unit,
    onAccount: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Surface(shape = RoundedCornerShape(32.dp), color = CardBg, shadowElevation = 12.dp, modifier = Modifier.weight(1f)) {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(5.dp)) {
                val tabWidth = maxWidth / 3
                val index = Section.values().indexOf(section).coerceAtLeast(0)
                val capsuleX by animateDpAsState(tabWidth * index, tween(280), label = "phone-nav-capsule")
                Box(Modifier.offset(x = capsuleX).width(tabWidth).height(46.dp).clip(RoundedCornerShape(26.dp)).background(Ink))
                Row(Modifier.fillMaxWidth()) {
                    Section.values().forEach { item ->
                        Box(Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(26.dp)).clickable { onSelect(item) }, contentAlignment = Alignment.Center) {
                            Text(item.label, color = if (section == item) (if (IsDark) Color(0xFF111316) else Color.White) else Muted, fontSize = 12.sp,
                                fontWeight = if (section == item) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1)
                        }
                    }
                }
            }
        }
        Surface(shape = CircleShape, color = CardBg, shadowElevation = 12.dp, modifier = Modifier.size(50.dp).clickable(onClick = onSettings)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Settings, "Settings", tint = Ink, modifier = Modifier.size(22.dp)) }
        }
        Surface(shape = CircleShape, color = CardBg, shadowElevation = 12.dp, modifier = Modifier.size(50.dp).clickable(onClick = onAccount)) {
            Box(contentAlignment = Alignment.Center) { Icon(Icons.Rounded.AccountCircle, "Account", tint = Ink, modifier = Modifier.size(25.dp)) }
        }
    }
}

@Composable
private fun PageFrame(tablet: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = if (tablet) 30.dp else 18.dp)
        .padding(top = if (tablet) 28.dp else 12.dp, bottom = if (tablet) 28.dp else 112.dp), content = content)
}

@Composable
private fun DashboardScreen(
    db: TaskDatabase, tasks: List<TaskItem>, apps: List<InstalledApp>, tablet: Boolean,
    pendingCount: Int, failedCount: Int, onOpenTasks: () -> Unit,
    onTaskComplete: (String) -> Unit, onOpenProductivity: () -> Unit
) {
    PageFrame(tablet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Dashboard", color = Ink, fontSize = if (tablet) 28.sp else 25.sp, fontWeight = FontWeight.Bold)
                Text("Your productivity and workspace at a glance.", color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(if (failedCount > 0) Red else if (pendingCount > 0) Accent else Green))
                    Spacer(Modifier.width(6.dp))
                    Text(when { failedCount > 0 -> "$failedCount changes need attention"; pendingCount > 0 -> "$pendingCount changes waiting to sync"; else -> "All changes saved" }, color = Muted, fontSize = 11.sp)
                }
            }
            Text("${apps.size} apps", color = Muted, fontSize = 11.sp)
        }
        Spacer(Modifier.height(18.dp))
        PermanentProductivitySection(tasks, tablet, onOpenProductivity)
        Spacer(Modifier.height(16.dp))
        WidgetArea("dashboard", db, tasks, apps, tablet, onOpenTasks, onTaskComplete, onOpenProductivity)
    }
}

@Composable
private fun PermanentProductivitySection(tasks: List<TaskItem>, tablet: Boolean, onOpen: () -> Unit) {
    val todayScore = TaskRules.score(tasks, TaskRules.today())
    val days = (6 downTo 0).map { java.time.LocalDate.now().minusDays(it.toLong()) }
    @Composable fun GraphCard() {
        Surface(shape = RoundedCornerShape(18.dp), color = CardBg, modifier = Modifier.fillMaxWidth().clickable { onOpen() }) {
            Column(Modifier.padding(16.dp)) {
                Text("Productivity", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Last seven days", color = Muted, fontSize = 11.sp)
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth().height(94.dp), horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.Bottom) {
                    days.forEach { day ->
                        val value = TaskRules.score(tasks, day.toString())
                        Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                                Box(Modifier.fillMaxWidth(.7f).height(((value ?: 0.0) * .72).toInt().coerceAtLeast(if (value == null) 0 else 3).dp).clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp)).background(if (value == null) Line else Accent))
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(day.dayOfWeek.name.take(1), fontSize = 9.sp, color = Muted)
                        }
                    }
                }
            }
        }
    }
    @Composable fun ScoreCard() {
        Surface(shape = RoundedCornerShape(18.dp), color = CardBg, modifier = Modifier.fillMaxWidth().clickable { onOpen() }) {
            Column(Modifier.padding(16.dp)) {
                Text("Productivity score", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                Text("Overall score today", color = Muted, fontSize = 11.sp)
                Spacer(Modifier.height(15.dp))
                Text(if (todayScore == null) "—" else String.format(java.util.Locale.US, "%.0f%%", todayScore), fontSize = 34.sp, fontWeight = FontWeight.Bold)
                Text(if (todayScore == null) "No tasks due today" else "Based on tasks due today", color = Muted, fontSize = 11.sp)
            }
        }
    }
    if (tablet) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) { Box(Modifier.weight(1.5f)) { GraphCard() }; Box(Modifier.weight(1f)) { ScoreCard() } }
    else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { GraphCard(); ScoreCard() }
}

@Composable
private fun StatCard(title: String, value: String, footer: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(20.dp), color = CardBg, shadowElevation = 2.dp) {
        Column(Modifier.padding(if (title.length > 12) 14.dp else 17.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Box(Modifier.size(28.dp).clip(CircleShape).background(CanvasBg), contentAlignment = Alignment.Center) {
                    Icon(when(title) { "Habit streak" -> Icons.Rounded.Check; "Journal entries" -> Icons.Rounded.EditNote; "Pages written" -> Icons.Rounded.Article; else -> Icons.Rounded.Apps }, null, tint = Ink, modifier = Modifier.size(15.dp))
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(value, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            Text(footer, fontSize = 10.sp, color = Muted, maxLines = 1)
        }
    }
}

@Composable
private fun PerformanceCard(modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(20.dp), color = CardBg, shadowElevation = 2.dp) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Performance Overview", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.weight(1f))
                Text("Last 7 days  ⌄", color = Muted, fontSize = 11.sp)
            }
            Spacer(Modifier.height(18.dp))
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(start = 24.dp, end = 8.dp, top = 4.dp, bottom = 28.dp)) {
                    for (i in 0..4) {
                        val y = size.height * i / 4f
                        drawLine(Line, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    }
                    val labels = listOf("Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed")
                    labels.forEachIndexed { i, _ ->
                        val x = size.width * i / 6f
                        drawCircle(if (IsDark) Color(0xFF343B44) else Color(0xFFE5E7EA), 3.dp.toPx(), Offset(x, size.height))
                    }
                }
                Text("No activity recorded for this period yet", color = Muted, fontSize = 12.sp)
            }
        }
    }
}

@Composable
private fun ProductivityCard(modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(20.dp), color = CardBg, shadowElevation = 2.dp) {
        Column(Modifier.padding(20.dp)) {
            Text("Productivity Score", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 10.dp)) {
                    val stroke = 13.dp.toPx()
                    val diameter = size.width.coerceAtMost(size.height * 1.8f)
                    val top = (size.height - diameter / 2f) / 2f
                    val rect = androidx.compose.ui.geometry.Rect((size.width-diameter)/2f, top, (size.width+diameter)/2f, top+diameter)
                    for (i in 0 until 36) {
                        drawArc(if (IsDark) Color(0xFF343B44) else Color(0xFFF0F1F2), 180f + i * 5f, 3f, false, rect.topLeft, Size(rect.width, rect.height), style = Stroke(stroke, cap = StrokeCap.Butt))
                    }
                }
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("0.0%", fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    Text("Productivity", color = Muted, fontSize = 11.sp)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MiniMetric("Habits done", "0", Modifier.weight(1f))
                MiniMetric("Pages written", "0", Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun MiniMetric(title: String, value: String, modifier: Modifier = Modifier) {
    Surface(modifier, shape = RoundedCornerShape(16.dp), color = CardBg, border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(13.dp)) {
            Text(title, color = Muted, fontSize = 11.sp)
            Text(value, fontSize = 23.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun AppsScreen(
    apps: List<InstalledApp>, tablet: Boolean, context: android.content.Context,
    onInstall: () -> Unit, onOpen: (InstalledApp) -> Unit, onRemove: (InstalledApp) -> Unit
) {
    var uninstallTarget by remember { mutableStateOf<InstalledApp?>(null) }
    PageFrame(tablet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Apps", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Text("Your installed ANCHOR applications.", color = Muted, fontSize = 13.sp)
            }
            Button(onClick = onInstall, shape = RoundedCornerShape(14.dp),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp)) {
                Icon(Icons.Rounded.Add, null); Spacer(Modifier.width(6.dp)); Text("Install .anc")
            }
        }
        Spacer(Modifier.height(22.dp))
        if (apps.isEmpty()) {
            Surface(shape = RoundedCornerShape(20.dp), color = CardBg, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.fillMaxWidth().padding(vertical = 42.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Rounded.Apps, null, tint = Muted, modifier = Modifier.size(42.dp))
                    Spacer(Modifier.height(10.dp))
                    Text("Your app drawer is empty", fontWeight = FontWeight.SemiBold)
                    Text("Install an .anc package to add an application.", color = Muted, fontSize = 12.sp)
                }
            }
        } else {
            val columns = if (tablet) 5 else 3
            apps.chunked(columns).forEach { rowApps ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    rowApps.forEach { app ->
                        var menuExpanded by remember(app.id) { mutableStateOf(false) }
                        Column(
                            Modifier.weight(1f).clip(RoundedCornerShape(18.dp))
                                .combinedClickable(onClick = { onOpen(app) }, onLongClick = { menuExpanded = true })
                                .padding(horizontal = 5.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                                DropdownMenuItem(text = { Text("Open") }, onClick = {
                                    menuExpanded = false
                                    onOpen(app)
                                })
                                DropdownMenuItem(text = { Text("Uninstall", color = Red) }, onClick = {
                                    menuExpanded = false
                                    uninstallTarget = app
                                })
                            }
                            val iconFile = remember(app.id, app.version, app.iconPath) {
                                File(context.filesDir, "extensions/${app.id}/${app.version}/${app.iconPath}")
                            }
                            val iconBitmap = remember(iconFile.absolutePath, app.version) {
                                if (iconFile.isFile) try {
                                    android.graphics.BitmapFactory.decodeFile(iconFile.absolutePath)?.asImageBitmap()
                                } catch (_: Exception) { null } else null
                            }
                            Box(Modifier.size(if (tablet) 66.dp else 58.dp).clip(RoundedCornerShape(18.dp))
                                .background(if (IsDark) Color(0xFF30343B) else Color(0xFFFFF0E9)),
                                contentAlignment = Alignment.Center) {
                                if (iconBitmap != null) {
                                    Image(iconBitmap, contentDescription = app.name, modifier = Modifier.fillMaxSize().padding(5.dp))
                                } else {
                                    Text(app.name.take(1).uppercase(), color = Accent,
                                        fontSize = 26.sp, fontWeight = FontWeight.Bold)
                                }
                            }
                            Spacer(Modifier.height(8.dp))
                            Text(app.name, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(if (app.androidSupport) "Installed" else "Not on Android yet",
                                color = Muted, fontSize = 9.sp, maxLines = 1)
                        }
                    }
                    repeat(columns - rowApps.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
        Spacer(Modifier.height(18.dp))
        uninstallTarget?.let { app ->
            AlertDialog(
                onDismissRequest = { uninstallTarget = null },
                title = { Text("Uninstall ${app.name}?") },
                text = { Text("It is removed from all your devices. Its data stays in your account.") },
                confirmButton = {
                    TextButton(onClick = {
                        uninstallTarget = null
                        onRemove(app)
                    }) { Text("Uninstall", color = Red) }
                },
                dismissButton = { TextButton(onClick = { uninstallTarget = null }) { Text("Cancel") } }
            )
        }
        Surface(shape = RoundedCornerShape(18.dp), color = CardBg, modifier = Modifier.fillMaxWidth()) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.Security, null, tint = Green)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text("Private installation", fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    Text("Packages are extracted into ANCHOR's private app storage. Package paths and declared SHA-256 checksums are validated.",
                        color = Muted, fontSize = 11.sp)
                }
            }
        }
    }
}

@Composable
private fun ServicesScreen(
    db: TaskDatabase, tasks: List<TaskItem>, apps: List<InstalledApp>, tablet: Boolean,
    onTaskComplete: (String) -> Unit, onOpenTasks: () -> Unit
) {
    PageFrame(tablet) {
        Text("Services", fontSize = 27.sp, fontWeight = FontWeight.Bold)
        Text("Quick actions and live services from your installed apps.", color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(18.dp))
        WidgetArea("services", db, tasks, apps, tablet, onOpenTasks, onTaskComplete, onOpenTasks)
    }
}

@Composable
private fun TasksScreen(db: TaskDatabase, revision: Int, tablet: Boolean, onChanged: () -> Unit, onBack: () -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var due by rememberSaveable { mutableStateOf("") }
    var priority by rememberSaveable { mutableIntStateOf(1) }
    var filter by rememberSaveable { mutableStateOf("Open") }
    var validation by remember { mutableStateOf<String?>(null) }
    var tasks by remember { mutableStateOf<List<TaskItem>>(emptyList()) }
    var windowStart by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(TaskRules.weekStart()) }
    var selectedDay by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(java.time.LocalDate.now()) }
    var showDatePanel by rememberSaveable { mutableStateOf(false) }
    var dateDraft by rememberSaveable { mutableStateOf(windowStart.toString()) }
    var deleteTarget by remember { mutableStateOf<TaskItem?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) { tasks = db.all() }
    val today = TaskRules.today()
    val open = tasks.filter { it.status != "done" }
    val overdue = TaskRules.overdue(tasks)
    val done = tasks.count { it.status == "done" }
    val weekEnd = windowStart.plusDays(6)
    PageFrame(tablet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back") }
            Column {
                Text("Tasks", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Text("See what you finished each day. Select a day to inspect its tasks.", color = Muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        Surface(color = CardBg, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(17.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Completed tasks", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Text("${windowStart.format(java.time.format.DateTimeFormatter.ofPattern("dd MMM"))} – ${weekEnd.format(java.time.format.DateTimeFormatter.ofPattern("dd MMM"))}", color = Muted, fontSize = 11.sp)
                    }
                    TextButton(onClick = { windowStart = TaskRules.weekStart(); selectedDay = java.time.LocalDate.now() }) { Text("This week", fontSize = 11.sp) }
                    TextButton(onClick = { dateDraft = windowStart.toString(); showDatePanel = true }) { Text("Change dates", fontSize = 11.sp) }
                }
                Spacer(Modifier.height(12.dp))
                TasksWeekGraph(tasks, windowStart, selectedDay) { selectedDay = it }
            }
        }
        Spacer(Modifier.height(12.dp))
        Surface(color = CardBg, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(17.dp)) {
                Text("Completed on ${selectedDay.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, dd MMMM"))}", fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                val completed = TaskRules.completed(tasks, selectedDay.toString())
                if (completed.isEmpty()) Text("No tasks completed on this day.", color = Muted, fontSize = 12.sp, modifier = Modifier.padding(vertical = 15.dp))
                completed.forEach { task ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.CheckCircle, null, tint = Green, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(9.dp))
                        Text(task.title, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(task.finishedAt?.drop(11)?.take(5) ?: "", fontSize = 11.sp, color = Muted)
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Surface(color = CardBg, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(17.dp)) {
                Text("New task", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
                Spacer(Modifier.height(10.dp))
                OutlinedTextField(title, { title = it; validation = null }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("What needs doing?") })
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(due, { due = it; validation = null }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Due YYYY-MM-DD") })
                    var expanded by remember { mutableStateOf(false) }
                    Box {
                        OutlinedButton(onClick = { expanded = true }) { Text(listOf("Low", "Normal", "High")[priority]) }
                        DropdownMenu(expanded, { expanded = false }) {
                            listOf("Low", "Normal", "High").forEachIndexed { i, label ->
                                DropdownMenuItem(text = { Text(label) }, onClick = { priority = i; expanded = false })
                            }
                        }
                    }
                }
                if (validation != null) Text(validation!!, color = Red, fontSize = 12.sp)
                Spacer(Modifier.height(8.dp))
                Button(onClick = {
                    scope.launch {
                        try {
                            db.add(title, due, priority)
                            title = ""; due = ""; validation = null
                            onChanged()
                        } catch (e: Exception) { validation = e.message ?: "Could not add task." }
                    }
                }, modifier = Modifier.align(Alignment.End), shape = RoundedCornerShape(999.dp)) { Text("Add task") }
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            MiniMetric("Open", open.size.toString(), Modifier.weight(1f))
            MiniMetric("Overdue", overdue.toString(), Modifier.weight(1f))
            MiniMetric("Done", done.toString(), Modifier.weight(1f))
        }
        Spacer(Modifier.height(14.dp))
        Surface(color = CardBg, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(17.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("All tasks", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.weight(1f))
                    listOf("Open", "Done", "All").forEach { item ->
                        TextButton(onClick = { filter = item }, contentPadding = PaddingValues(horizontal = 5.dp)) {
                            Text(item, color = if (filter == item) Ink else Muted, fontWeight = if (filter == item) FontWeight.Bold else FontWeight.Normal, fontSize = 11.sp)
                        }
                    }
                }
                val shown = tasks.filter { filter == "All" || (filter == "Open" && it.status != "done") || (filter == "Done" && it.status == "done") }
                    .sortedWith(compareBy<TaskItem> { if (it.status == "done") 1 else 0 }.thenBy { it.due ?: "9999-12-31" }.thenByDescending { it.priority })
                if (shown.isEmpty()) Text("Nothing here yet.", color = Muted, modifier = Modifier.padding(vertical = 24.dp))
                shown.forEach { task ->
                    HorizontalDivider(color = Line)
                    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(task.title, fontWeight = FontWeight.SemiBold, color = if (task.status == "done") Muted else Ink)
                            val status = when(task.status) { "todo" -> "To do"; "doing" -> "In progress"; else -> "Done" }
                            Text(buildString {
                                append(status); append(" · "); append(listOf("Low", "Normal", "High")[task.priority.coerceIn(0,2)])
                                task.due?.let { append(" · "); append(if (it < today && task.status != "done") "Overdue " else "Due "); append(it) }
                            }, color = if (task.due != null && task.due < today && task.status != "done") Red else Muted, fontSize = 11.sp)
                        }
                        TextButton(onClick = { scope.launch { db.advance(task.id, task.status); onChanged() } }) {
                            Text(when(task.status) { "todo" -> "Start"; "doing" -> "Finish"; else -> "Reopen" }, fontSize = 11.sp)
                        }
                        IconButton(onClick = { deleteTarget = task }) { Icon(Icons.Rounded.DeleteOutline, "Delete", tint = Muted) }
                    }
                }
            }
        }
    }
    if (showDatePanel) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showDatePanel = false }) {
            Surface(shape = RoundedCornerShape(20.dp), color = CardBg) {
                Column(Modifier.padding(20.dp)) {
                    Text("Choose the first day", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("The graph will show this day and the following six days.", color = Muted, fontSize = 12.sp)
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(dateDraft, { dateDraft = it }, label = { Text("YYYY-MM-DD") }, singleLine = true)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { showDatePanel = false }) { Text("Cancel") }
                        TextButton(onClick = {
                            try {
                                windowStart = java.time.LocalDate.parse(dateDraft)
                                if (selectedDay < windowStart || selectedDay > windowStart.plusDays(6)) selectedDay = windowStart
                                showDatePanel = false
                            } catch (_: Exception) { validation = "Enter a valid date in YYYY-MM-DD format." }
                        }) { Text("Show these 7 days") }
                    }
                }
            }
        }
    }
    deleteTarget?.let { task ->
        androidx.compose.ui.window.Dialog(onDismissRequest = { deleteTarget = null }) {
            Surface(shape = RoundedCornerShape(20.dp), color = CardBg) {
                Column(Modifier.padding(20.dp)) {
                    Text("Delete task?", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("Delete “${task.title}”? This change will sync to your other devices.", color = Muted, fontSize = 13.sp)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { deleteTarget = null }) { Text("Cancel") }
                        TextButton(onClick = {
                            scope.launch { db.delete(task.id); deleteTarget = null; onChanged() }
                        }) { Text("Delete", color = Red) }
                    }
                }
            }
        }
    }
}


@Composable
private fun ProductivityScreen(
    db: TaskDatabase, tasks: List<TaskItem>, apps: List<InstalledApp>, revision: Int,
    tablet: Boolean, onChanged: () -> Unit, onBack: () -> Unit
) {
    var selectedDay by remember { mutableStateOf(java.time.LocalDate.now()) }
    var period by remember { mutableIntStateOf(7) }
    var selectedApps by remember { mutableStateOf(listOf("task-tracker")) }
    var showApps by remember { mutableStateOf(false) }
    var dateDraft by remember { mutableStateOf(selectedDay.toString()) }
    var dateError by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) { selectedApps = db.productivityApps() }
    fun dayScore(day: java.time.LocalDate): Double? {
        val values = selectedApps.mapNotNull { app -> if (app == "task-tracker") TaskRules.score(tasks, day.toString()) else null }
        return if (values.isEmpty()) null else values.average()
    }
    PageFrame(tablet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back") }
            Column {
                Text("Productivity", fontSize = 27.sp, fontWeight = FontWeight.Bold)
                Text("Each productivity app scores a day out of 100. The overall score is their average.", color = Muted, fontSize = 12.sp)
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = { showApps = true }) { Text("Productivity apps") }
            Spacer(Modifier.weight(1f))
            listOf(7 to "Last 7 days", 30 to "Last 30 days").forEach { (days, label) ->
                FilterChip(selected = period == days, onClick = { period = days }, label = { Text(label, fontSize = 10.sp) })
            }
        }
        Spacer(Modifier.height(12.dp))
        Surface(color = CardBg, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(17.dp)) {
                Text("Daily score", fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(12.dp))
                val days = (period - 1 downTo 0).map { java.time.LocalDate.now().minusDays(it.toLong()) }
                Row(Modifier.fillMaxWidth().height(150.dp), horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                    days.forEach { day ->
                        val value = dayScore(day)
                        Column(Modifier.weight(1f).fillMaxHeight().clickable { selectedDay = day }, horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(value?.let { "%.0f".format(java.util.Locale.US, it) } ?: "–", fontSize = 8.sp, color = if (day == selectedDay) Ink else Muted)
                            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                                Box(Modifier.fillMaxWidth(.7f).height((value?.toInt() ?: 0).coerceAtLeast(if (value == null) 0 else 3).dp)
                                    .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                                    .background(if (day == selectedDay) Accent else if (value == null) Line else Color(0xFFC4C9D1)))
                            }
                            Text(if (period == 7) day.format(java.time.format.DateTimeFormatter.ofPattern("EEE")) else day.dayOfMonth.toString(),
                                fontSize = 8.sp, color = if (day == selectedDay) Ink else Muted)
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Surface(color = CardBg, shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(17.dp)) {
                Text("Day details", fontWeight = FontWeight.SemiBold)
                Text(selectedDay.format(java.time.format.DateTimeFormatter.ofPattern("EEEE, dd MMMM yyyy")), color = Muted, fontSize = 12.sp)
                Spacer(Modifier.height(12.dp))
                val score = dayScore(selectedDay)
                Text(score?.let { "%.1f%%".format(java.util.Locale.US, it) } ?: "No data",
                    fontSize = 30.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(10.dp))
                selectedApps.forEach { appId ->
                    val appName = apps.firstOrNull { it.id == appId }?.name ?: if (appId == "task-tracker") "Tasks" else appId
                    val value = if (appId == "task-tracker") TaskRules.score(tasks, selectedDay.toString()) else null
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(appName, fontSize = 12.sp, modifier = Modifier.weight(1f))
                        Text(value?.let { "%.1f%%".format(java.util.Locale.US, it) } ?: "no data", color = Muted, fontSize = 11.sp)
                    }
                    LinearProgressIndicator(progress = { ((value ?: 0.0) / 100.0).toFloat() }, modifier = Modifier.fillMaxWidth().padding(vertical = 7.dp))
                }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(dateDraft, { dateDraft = it; dateError = null }, label = { Text("Select day · YYYY-MM-DD") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                if (dateError != null) Text(dateError!!, color = Red, fontSize = 11.sp)
                TextButton(onClick = {
                    try { selectedDay = java.time.LocalDate.parse(dateDraft); dateError = null }
                    catch (_: Exception) { dateError = "Enter a valid date in YYYY-MM-DD format." }
                }, modifier = Modifier.align(Alignment.End)) { Text("Show day") }
            }
        }
    }
    if (showApps) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { showApps = false }) {
            Surface(shape = RoundedCornerShape(20.dp), color = CardBg) {
                Column(Modifier.padding(20.dp)) {
                    Text("Productivity apps", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Text("Choose installed apps that contribute to the overall score.", color = Muted, fontSize = 12.sp)
                    apps.filter { it.androidSupport }.forEach { app ->
                        Row(Modifier.fillMaxWidth().clickable {
                            selectedApps = if (app.id in selectedApps) selectedApps - app.id else selectedApps + app.id
                        }.padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(checked = app.id in selectedApps, onCheckedChange = { checked ->
                                selectedApps = if (checked) selectedApps + app.id else selectedApps - app.id
                            })
                            Text(app.name, fontSize = 13.sp)
                        }
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = { showApps = false }) { Text("Cancel") }
                        TextButton(onClick = {
                            scope.launch { db.saveProductivityApps(selectedApps); showApps = false; onChanged() }
                        }) { Text("Save") }
                    }
                }
            }
        }
    }
}
