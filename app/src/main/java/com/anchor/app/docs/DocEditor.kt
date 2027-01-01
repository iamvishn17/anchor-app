package com.anchor.app.docs

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PdfWriter
import android.print.PrintAttributes
import android.util.Base64
import android.view.inputmethod.InputMethodManager
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anchor.app.AppHost
import com.anchor.app.ui.components.*
import java.io.ByteArrayInputStream
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlin.coroutines.resume
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

private const val ORIGIN = "https://docs.anchor.invalid/"

/** Saving must finish even when the page is already closed. */
private val savingScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

internal data class DocLook(
    val bold: Boolean = false, val italic: Boolean = false, val underline: Boolean = false, val strike: Boolean = false, val style: String = "Normal text",
    val align: String = "left", val list: String = "", val size: Double = 11.0, val link: String = "", val canUndo: Boolean = false, val canRedo: Boolean = false,
    val pages: Int = 1, val words: Int = 0, val outline: List<Pair<Int, String>> = emptyList()
)

/** One open document: the page that shows it, and when it is saved. */
internal class DocSession(private val context: Context, private val store: DocStore, private val changed: () -> Unit, val id: String, firstTitle: String, private val firstFamily: String?, private val wide: Boolean = false) {
    private val prefs = context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE)
    var zoom by mutableIntStateOf(prefs.getInt("doc_zoom", 100))
    var title by mutableStateOf(firstTitle)
    var family by mutableStateOf(firstFamily)
    var starred by mutableStateOf(false)
    var state by mutableStateOf("")                       // what the small line under the title says
    var look by mutableStateOf(DocLook())
    var ready by mutableStateOf(false)
    var broken by mutableStateOf<String?>(null)
    var conflict by mutableStateOf<JSONObject?>(null)
    var textView by mutableStateOf(false)
    var editing by mutableStateOf(false)
    private var base: DocInfo? = null
    private var dirty = false
    private var saving = false
    private var pageLoaded = false
    private var pending: String? = null
    private var setup = DocPage.read(JSONObject())
    private var firstChange = 0L
    private var timer: Job? = null
    private val lock = Mutex()
    private val main = Handler(Looper.getMainLooper())
    var onLink: (String) -> Unit = {}
    val saved get() = base != null
    val info get() = base

    val web: WebView = makeWebView()

    @SuppressLint("SetJavaScriptEnabled")
    private fun makeWebView() = WebView(context).apply {
        settings.apply {
            javaScriptEnabled = true; useWideViewPort = true; loadWithOverviewMode = true
            builtInZoomControls = true; displayZoomControls = false; textZoom = 100
            allowFileAccess = false; allowContentAccess = false; setSupportMultipleWindows(false)
            setGeolocationEnabled(false); cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
        }
        setBackgroundColor(Desk.toArgb())
        addJavascriptInterface(Bridge(), "Host")
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            // Every request is answered here. A document can never load anything from the internet.
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse = answer(request.url)
            override fun onPageFinished(view: WebView, url: String) { pageLoaded = true; pending?.let { pending = null; view.evaluateJavascript(it, null) } }
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean { broken = "The page stopped working. Everything up to the last save is kept."; return true }
        }
    }

    private fun answer(url: Uri): WebResourceResponse {
        val refused = WebResourceResponse("text/plain", "utf-8", 403, "Refused", emptyMap(), ByteArrayInputStream(ByteArray(0)))
        if (!url.toString().startsWith(ORIGIN)) return refused
        val path = url.path.orEmpty().removePrefix("/")
        if (path.startsWith("img/")) {
            val bytes = runBlocking { store.image(path.removePrefix("img/"), id) }
                ?: return WebResourceResponse("text/plain", "utf-8", 404, "Not here yet", emptyMap(), ByteArrayInputStream(ByteArray(0)))
            return WebResourceResponse(if (bytes.size > 3 && bytes[0] == 0x89.toByte()) "image/png" else "image/jpeg", null, ByteArrayInputStream(bytes))
        }
        if (!path.matches(Regex("[a-z0-9-]+\\.(html|css|js|woff2)"))) return refused
        val type = when (path.substringAfterLast('.')) { "html" -> "text/html"; "css" -> "text/css"; "js" -> "text/javascript"; else -> "font/woff2" }
        val stream = context.assets.open("docwriter/$path")
        if (type != "text/html") return WebResourceResponse(type, "utf-8", stream)
        val viewport = if (wide || url.getQueryParameter("view") == "text") "width=device-width,initial-scale=1" else "width=${Math.ceil(setup.width + 28).toInt()}"
        return WebResourceResponse(type, "utf-8", ByteArrayInputStream(stream.use { it.readBytes() }.toString(Charsets.UTF_8).replace("VIEWPORT", viewport).toByteArray()))
    }

    private inner class Bridge {
        @JavascriptInterface fun changed() { main.post { touched() } }
        @JavascriptInterface fun state(json: String) { main.post { runCatching { JSONObject(json) }.getOrNull()?.let { o ->
            look = DocLook(o.optBoolean("bold"), o.optBoolean("italic"), o.optBoolean("underline"), o.optBoolean("strike"), o.optString("style"), o.optString("align"),
                o.optString("list"), o.optDouble("size", 11.0), o.optString("link"), o.optBoolean("canUndo"), o.optBoolean("canRedo"), o.optInt("pages", 1), o.optInt("words"),
                o.optJSONArray("outline")?.let { a -> (0 until a.length()).map { a.getJSONArray(it).getInt(0) to a.getJSONArray(it).getString(1) } }.orEmpty()) } } }
        @JavascriptInterface fun link(url: String) { main.post { onLink(url) } }
        @JavascriptInterface fun ready() { main.post { ready = true } }
        @JavascriptInterface fun addImage(data: String): String =
            runCatching { store.addImage(Base64.decode(data.substringAfter(","), Base64.DEFAULT)) }.getOrNull().orEmpty()
    }

    // ---------- opening ----------

    suspend fun open(): Boolean = withContext(Dispatchers.Main.immediate) {
        val doc = store.document(id) ?: return@withContext false
        val html = withContext(Dispatchers.Default) { store.html(doc) }
        take(doc); show(html)
        true
    }

    suspend fun openNew(html: String) = withContext(Dispatchers.Main.immediate) { state = "New"; show(html) }

    private fun take(doc: DocInfo) { base = doc; title = doc.title; family = doc.family; starred = doc.starred; setup = DocPage.read(doc.payload); if (!dirty) state = "Saved" }

    private fun show(html: String) {
        pageLoaded = false; ready = false
        pending = "document.documentElement.style.setProperty('--desk','#%06X');".format(Desk.toArgb() and 0xFFFFFF) + "DW.load(" + JSONObject().put("html", html).put("setup", setup.forEditor()).put("styles", store.styles)
            .put("view", if (textView) "text" else "page").put("edit", editing).put("wide", wide).put("zoom", zoom / 100.0) + ")"
        web.loadUrl(ORIGIN + "editor.html?view=" + if (textView) "text" else "page")
    }

    /** Follows changes that arrive from another device while nothing here is unsaved. */
    suspend fun arrived(doc: DocInfo?) = withContext(Dispatchers.Main.immediate) {
        val mine = base ?: return@withContext
        if (doc == null || saving || dirty || conflict != null) return@withContext
        if (doc.updatedAt == mine.updatedAt) { take(doc); return@withContext }
        val html = try { store.html(doc) } catch (_: IncompleteDocument) { return@withContext }
        if (!dirty && !saving) { take(doc); show(html) }
    }

    suspend fun switchView() = withContext(Dispatchers.Main.immediate) {
        save()
        val html = collect()?.optString("html") ?: return@withContext
        textView = !textView; show(html)
    }

    // ---------- saving ----------

    fun touched() {
        dirty = true; state = "Not saved yet"
        val now = System.currentTimeMillis()
        if (firstChange == 0L) firstChange = now
        timer?.cancel()
        // 1.5 seconds after the last change, and at least every 15 seconds.
        timer = savingScope.launch { delay(minOf(1500L, (firstChange + 15_000 - now).coerceAtLeast(0)))
            // A job of its own: the next letter stops the timer, and must never stop a save that has begun.
            savingScope.launch { save() }
        }
    }

    fun rename(text: String) { title = store.cleanTitle(text); touched() }

    private suspend fun collect(): JSONObject? = withTimeoutOrNull(8_000) { suspendCancellableCoroutine { next ->
        web.evaluateJavascript("DW.collect()") { answer ->
            next.resume(runCatching { JSONObject(JSONTokener(answer).nextValue() as String) }.getOrNull()) } } }

    suspend fun save(): Unit = withContext(Dispatchers.Main.immediate) {
        lock.withLock {
            if (!dirty || conflict != null || !ready) return@withContext
            firstChange = 0; dirty = false; saving = true
            val data = collect()
            if (data == null) { dirty = true; saving = false; return@withContext }
            try {
                val stored = store.document(id)
                if (base != null && stored != null && stored.updatedAt != base!!.updatedAt) { conflict = data; dirty = true; return@withContext }
                keepAs(id, data)
                store.addWords(data.optInt("typed"))
                if (!dirty) state = "Saved"
                changed()
            } catch (e: Exception) { dirty = true; state = "Could not be saved: ${e.message}" } finally { saving = false }
        }
    }

    private suspend fun keepAs(target: String, data: JSONObject, name: String = title) {
        val done = withContext(Dispatchers.Default) { store.save(target, data.getString("html"), id) {
            put("title", name).put("preview", data.optString("preview")).put("words", data.optInt("words"))
            if (data.optInt("pages") > 0) put("pages", data.optInt("pages")) else if (!has("pages")) put("pages", 1)
            if (!has("family_id")) put("family_id", firstFamily ?: JSONObject.NULL)
        } }
        if (target == id) { base = done; title = done.title }
    }

    suspend fun resolve(choice: String) = withContext(Dispatchers.Main.immediate) {
        val data = conflict ?: return@withContext
        when (choice) {
            "mine" -> keepAs(id, data)
            "both" -> { keepAs(UUID.randomUUID().toString(), data, title.take(110) + " (this phone)"); reload() }
            else -> reload()
        }
        dirty = false; conflict = null; state = "Saved"; changed()
    }

    private suspend fun reload() { val doc = store.document(id) ?: return; dirty = false; val html = try { store.html(doc) } catch (_: IncompleteDocument) { broken = "The other version is still downloading. Open the document again in a moment."; return }; take(doc); show(html) }

    fun close() { savingScope.launch {
        save()
        // Nobody is there to answer the question any more, so both versions are kept.
        conflict?.let { keepAs(UUID.randomUUID().toString(), it, title.take(110) + " (this phone)"); conflict = null; changed() }
        web.destroy()
    } }

    // ---------- commands ----------

    fun zoomTo(percent: Int) { zoom = percent.coerceIn(40, 200); prefs.edit().putInt("doc_zoom", zoom).apply(); js("DW.zoom(${zoom / 100.0})") }
    /** The largest size at which the whole width of the sheet can be seen. */
    fun fitWidth(widthDp: Float) = zoomTo(((widthDp - 28) / setup.width * 100).toInt())
    fun js(code: String) = web.evaluateJavascript(code, null)
    fun run(name: String, value: Any? = null) = js("DW.run(${JSONObject.quote(name)}, ${when (value) { null -> "null"; is String -> JSONObject.quote(value); else -> value.toString() }})")

    fun edit(on: Boolean) {
        editing = on
        val keyboard = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        if (on) web.requestFocus()
        js("DW.edit($on)")
        if (on) web.postDelayed({ keyboard.showSoftInput(web, 0) }, 150) else keyboard.hideSoftInputFromWindow(web.windowToken, 0)
    }

    /** The same sheets as on the screen, as a PDF with real text. */
    suspend fun pdf(): File = withContext(Dispatchers.Main.immediate) {
        val size = withTimeoutOrNull(10_000) { suspendCancellableCoroutine<JSONObject?> { next -> web.evaluateJavascript("DW.print(true)") { a -> next.resume(runCatching { JSONObject(JSONTokener(a).nextValue() as String) }.getOrNull()) } } }
            ?: throw IllegalStateException("The document is not ready yet.")
        try {
            withTimeoutOrNull(5_000) { suspendCancellableCoroutine<Unit> { next -> web.postVisualStateCallback(1, object : WebView.VisualStateCallback() { override fun onComplete(requestId: Long) { if (next.isActive) next.resume(Unit) } }) } }
            val folder = File(context.cacheDir, "shared").apply { deleteRecursively(); mkdirs() }
            val name = title.replace(Regex("[^\\p{L}\\p{N} ._-]"), "").trim().take(80).ifBlank { "Document" }
            val file = File(folder, "$name.pdf")
            fun mils(px: Double) = Math.round(px / 96 * 1000).toInt()
            val attributes = PrintAttributes.Builder().setMediaSize(PrintAttributes.MediaSize("anchor", "ANCHOR", mils(size.getDouble("w")), mils(size.getDouble("h"))))
                .setResolution(PrintAttributes.Resolution("anchor", "ANCHOR", 300, 300)).setMinMargins(PrintAttributes.Margins.NO_MARGINS).setColorMode(PrintAttributes.COLOR_MODE_COLOR).build()
            val problem = withTimeoutOrNull(60_000) { suspendCancellableCoroutine<String> { next ->
                val target = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE or ParcelFileDescriptor.MODE_READ_WRITE)
                PdfWriter.write(web.createPrintDocumentAdapter(name), attributes, target) { error -> runCatching { target.close() }; if (next.isActive) next.resume(error.orEmpty()) }
            } } ?: "It took too long."
            check(problem.isEmpty()) { problem }
            file
        } finally { js("DW.print(false)") }
    }
}

@Composable
internal fun DocEditorScreen(host: AppHost, store: DocStore, request: String, onOpen: (String) -> Unit, onClose: () -> Unit) {
    val typing = WindowInsets.ime.getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val parts = request.split(":")
    val isNew = parts[0] == "new"
    val id = rememberSaveable(request) { if (isNew) UUID.randomUUID().toString() else parts.getOrElse(1) { "" } }
    val template = store.templates.firstOrNull { it.id == parts.getOrNull(1) } ?: store.templates.first()
    val session = remember(id) { DocSession(context, store, host.changed, id, if (isNew) template.title else "", if (isNew) parts.getOrNull(2) else null, host.tablet) }
    val families by remember { store.observeFamilies() }.collectAsState(initial = emptyList())
    var problem by remember { mutableStateOf<String?>(null) }
    var more by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var moving by remember { mutableStateOf(false) }
    var counting by remember { mutableStateOf(false) }
    var finding by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf<String?>(null) }
    var working by remember { mutableStateOf(false) }
    var showSide by rememberSaveable { mutableStateOf(true) }

    LaunchedEffect(session) {
        session.onLink = { link = it }
        try {
            if (!session.open()) {
                if (isNew) { session.editing = true; session.openNew(template.html) } else problem = "This document was deleted."
            }
        } catch (_: IncompleteDocument) { problem = "Still downloading. Part of this document has not arrived yet. Sync and open it again." }
        store.observe(id).collect { session.arrived(it) }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(session) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_PAUSE) savingScope.launch { session.save() } }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer); session.close() }
    }
    fun leave() { if (session.editing) session.edit(false); savingScope.launch { session.save(); if (session.conflict == null) onClose() } }
    BackHandler { if (finding) finding = false else if (session.editing) session.edit(false) else leave() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            val picture = withContext(Dispatchers.IO) { runCatching { store.pick(uri) }.getOrNull() }
            if (picture == null) host.notice("That picture could not be read.")
            else session.run("image", JSONObject().put("sha", picture.first).put("w", picture.second).put("h", picture.third))
        }
    }

    Column(Modifier.fillMaxSize().imePadding()) {
        Row(Modifier.fillMaxWidth().background(CardBg).padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f).clickable(onClickLabel = "Rename") { renaming = true }.padding(vertical = 8.dp)) {
                Text(session.title.ifBlank { " " }, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val folder = families.firstOrNull { it.id == session.family }?.name
                Text(listOfNotNull(session.state.ifBlank { null }, folder).joinToString(" · ").ifBlank { " " }, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (session.ready) {
                if (session.editing) AnchorButton("Done", { session.edit(false); savingScope.launch { session.save() } }, kind = ButtonKind.Quiet)
                else AnchorButton("Edit", { session.edit(true) }, kind = ButtonKind.Secondary)
                Box {
                    IconButton(onClick = { more = true }) { Icon(Icons.Rounded.MoreVert, "More", tint = Ink) }
                    AnchorMenu(more, { more = false }, buildList {
                        add(AnchorMenuItem(if (session.textView) "Show pages" else "Fit text to screen") { scope.launch { session.switchView() } })
                        add(AnchorMenuItem("Find") { finding = true })
                        add(AnchorMenuItem("Share as PDF") { scope.launch {
                            working = true
                            try { share(context, session.pdf()) } catch (e: Exception) { host.notice("The PDF could not be made. ${e.message.orEmpty()}") } finally { working = false }
                        } })
                        add(AnchorMenuItem("Word count") { counting = true })
                        add(AnchorMenuItem("Rename") { renaming = true })
                        if (session.saved) {
                            add(AnchorMenuItem(if (session.starred) "Remove star" else "Star") { scope.launch { store.update(id) { put("starred", !session.starred) }; host.changed() } })
                            add(AnchorMenuItem("Move to family") { moving = true })
                            add(AnchorMenuItem("Duplicate") { savingScope.launch { session.save(); store.document(id)?.let { runCatching { store.duplicate(it) }.onSuccess { copy -> host.changed(); onOpen("open:$copy") } } } })
                            add(AnchorMenuItem("Move to trash", danger = true) { savingScope.launch { session.save(); store.update(id) { put("trashed_at", DocStore.now()) }; host.changed(); onClose() } })
                        }
                    })
                }
            }
        }
        if (finding) FindBar({ text, back -> session.js("DW.find(${JSONObject.quote(text)}, $back)") }) { finding = false }
        val picture = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
        if (host.tablet && session.editing && session.ready) DocToolbar(session, false, picture)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) { val room = maxWidth; Row(Modifier.fillMaxSize()) {
        val side = room >= 900.dp && showSide
        if (side) DocSide(session, families, remember { store.observeDocuments() }, id) { other -> savingScope.launch { session.save(); if (session.conflict == null) onOpen("open:$other") } }
        Box(Modifier.weight(1f).fillMaxHeight().background(Desk)) {
            if (problem == null) AndroidView({ session.web }, Modifier.fillMaxSize())
            if (problem != null || !session.ready || working) Box(Modifier.fillMaxSize().background(CanvasBg.copy(alpha = if (working) .8f else 1f)), contentAlignment = Alignment.Center) {
                Text(problem ?: if (working) "Making the PDF…" else "Opening…", Modifier.padding(30.dp), color = Muted, fontSize = 15.sp) }
        }
        } }
        if (host.tablet) { if (!typing) DocStatus(session, showSide) { showSide = !showSide } }       // the page needs the room while the keyboard is open
        else if (session.editing && session.ready) DocToolbar(session, true, picture)
        else Spacer(Modifier.navigationBarsPadding())
    }

    if (renaming) RenamePanel(session.title, { renaming = false }) { session.rename(it); renaming = false }
    if (moving) FamilyPanel(families, session.family, { moving = false }) { target -> scope.launch { store.update(id) { put("family_id", target ?: JSONObject.NULL) }; host.changed() }; moving = false }
    if (counting) AnchorPanel("Word count", { counting = false }, "${session.look.words} words" + if (session.textView) "" else "\n${session.look.pages} ${if (session.look.pages == 1) "page" else "pages"}",
        buttons = { AnchorButton("OK", { counting = false }) })
    link?.let { url -> AnchorPanel("Open this link?", { link = null }, url, buttons = {
        AnchorButton("Cancel", { link = null }, kind = ButtonKind.Quiet)
        AnchorButton("Open", { link = null; if (Regex("^(https?:|mailto:)", RegexOption.IGNORE_CASE).containsMatchIn(url)) runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } })
    }) }
    session.broken?.let { AnchorPanel("Doc Writer", { onClose() }, it, buttons = { AnchorButton("OK", { onClose() }) }) }
    if (session.conflict != null) AnchorPanel("This document changed on another device", {}, "You also changed it here. Which one do you want to keep?", buttons = {
        AnchorButton("Use the other one", { scope.launch { session.resolve("theirs") } }, kind = ButtonKind.Quiet)
        AnchorButton("Use mine", { scope.launch { session.resolve("mine") } }, kind = ButtonKind.Secondary)
        AnchorButton("Keep both", { scope.launch { session.resolve("both") } })
    })
}

private fun share(context: Context, file: File) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).setType("application/pdf").putExtra(Intent.EXTRA_STREAM, uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = android.content.ClipData.newRawUri(file.name, uri)
    context.startActivity(Intent.createChooser(send, "Share ${file.name}").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
}

@Composable
private fun FindBar(onFind: (String, Boolean) -> Unit, onClose: () -> Unit) {
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().background(CardBg).padding(start = 16.dp, end = 4.dp, bottom = 8.dp), verticalAlignment = Alignment.Bottom) {
        AnchorTextField(text, { text = it }, "Find", Modifier.weight(1f), onDone = { onFind(text, false) })
        IconButton(onClick = { onFind(text, true) }) { Icon(Icons.Rounded.KeyboardArrowUp, "Previous", tint = Ink) }
        IconButton(onClick = { onFind(text, false) }) { Icon(Icons.Rounded.KeyboardArrowDown, "Next", tint = Ink) }
        IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, "Close", tint = Muted) }
    }
}

private val TEXT_COLORS = listOf("#16191D", "#6B717A", "#E5484D", "#E8602C", "#D99A00", "#2E9E6B", "#0E9AA7", "#2F6BFF", "#8B5CF6", "#C0399F")
private val MARKERS = listOf("#FFF3B0", "#FFD9C7", "#FFD0D2", "#D3F2DF", "#D0E3FF", "#E7DBFF")

@Composable
private fun DocToolbar(session: DocSession, bottom: Boolean, onPicture: () -> Unit) {
    val look = session.look
    var menu by remember { mutableStateOf("") }
    var panel by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().background(CardBg).then(if (bottom) Modifier.navigationBarsPadding() else Modifier).horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        @Composable fun choice(key: String, text: String, options: List<Pair<String, () -> Unit>>) = Box {
            Box(Modifier.heightIn(min = 42.dp).clip(RoundedCornerShape(10.dp)).clickable { menu = key }.padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
                Text("$text ▾", color = Ink, fontSize = 14.sp, maxLines = 1) }
            AnchorMenu(menu == key, { menu = "" }, options.map { (label, run) -> AnchorMenuItem(label, onClick = run) }, takesFocus = false)
        }
        Tool(Icons.Rounded.Undo, "Undo", enabled = look.canUndo) { session.js("DW.undo()") }
        Tool(Icons.Rounded.Redo, "Redo", enabled = look.canRedo) { session.js("DW.redo()") }
        choice("style", look.style, listOf("Normal text", "Title", "Subtitle", "Heading 1", "Heading 2", "Heading 3", "Quote", "Code").map { it to { session.run("style", it) } })
        Tool(Icons.Rounded.FormatBold, "Bold", look.bold) { session.run("bold") }
        Tool(Icons.Rounded.FormatItalic, "Italic", look.italic) { session.run("italic") }
        Tool(Icons.Rounded.FormatUnderlined, "Underline", look.underline) { session.run("underline") }
        Tool(Icons.Rounded.CheckBox, "Checklist", look.list == "checks") { session.run("checks") }
        Tool(Icons.Rounded.FormatListBulleted, "Bullets", look.list == "bullets") { session.run("bullets") }
        Tool(Icons.Rounded.FormatListNumbered, "Numbers", look.list == "numbers") { session.run("numbers") }
        Tool(Icons.Rounded.FormatIndentDecrease, "Less indent") { session.run("outdent") }
        Tool(Icons.Rounded.FormatIndentIncrease, "More indent") { session.run("indent") }
        Tool(Icons.Rounded.FormatColorText, "Text colour") { panel = "color" }
        Tool(Icons.Rounded.BorderColor, "Highlight") { panel = "marker" }
        val size = if (look.size % 1 == 0.0) look.size.toInt().toString() else look.size.toString()
        choice("size", size, listOf(8, 9, 10, 11, 12, 14, 16, 18, 20, 24, 28, 36, 48).map { it.toString() to { session.run("size", it) } })
        choice("align", "Align", listOf("Left" to "left", "Centre" to "center", "Right" to "right", "Both sides" to "justify").map { (label, value) -> label to { session.run("align", value) } })
        choice("spacing", "Spacing", listOf("Single" to 1.0, "1.15" to 1.15, "1.5" to 1.5, "Double" to 2.0).map { (label, value) -> label to { session.run("spacing", value) } })
        Tool(Icons.Rounded.Image, "Picture", onClick = onPicture)
        Tool(Icons.Rounded.Link, "Link", look.link.isNotBlank()) { panel = "link" }
        choice("insert", "Insert", listOf(
            "Table, 2 columns" to { session.run("table", JSONObject().put("rows", 3).put("cols", 2)) },
            "Table, 3 columns" to { session.run("table", JSONObject().put("rows", 3).put("cols", 3)) },
            "Line" to { session.run("line") }, "New page" to { session.run("pagebreak") },
            "Today's date" to { session.run("text", LocalDate.now().format(DateTimeFormatter.ofPattern("d MMMM yyyy"))) }))
        Tool(Icons.Rounded.StrikethroughS, "Strike through", look.strike) { session.run("strike") }
        Tool(Icons.Rounded.FormatClear, "Clear formatting") { session.run("clear") }
    }
    if (panel == "color" || panel == "marker") AnchorPanel(if (panel == "color") "Text colour" else "Highlight", { panel = "" }, buttons = {
        AnchorButton(if (panel == "color") "Automatic" else "None", { session.run(if (panel == "color") "color" else "highlight", ""); panel = "" }, kind = ButtonKind.Quiet)
        AnchorButton("Cancel", { panel = "" }, kind = ButtonKind.Quiet)
    }) { ColorRow(if (panel == "color") TEXT_COLORS else MARKERS, "") { session.run(if (panel == "color") "color" else "highlight", it); panel = "" } }
    if (panel == "link") {
        var url by remember { mutableStateOf(look.link) }
        var text by remember { mutableStateOf("") }
        AnchorPanel("Link", { panel = "" }, buttons = {
            if (look.link.isNotBlank()) AnchorButton("Remove link", { session.run("unlink"); panel = "" }, kind = ButtonKind.Quiet)
            AnchorButton("Cancel", { panel = "" }, kind = ButtonKind.Quiet)
            AnchorButton("Save", {
                val address = url.trim().let { if (Regex("^(https?:|mailto:)", RegexOption.IGNORE_CASE).containsMatchIn(it)) it else if ("@" in it && "/" !in it) "mailto:$it" else "https://$it" }
                session.run("link", JSONObject().put("url", address).put("text", text.trim())); panel = ""
            }, enabled = url.isNotBlank())
        }) {
            AnchorTextField(url, { url = it }, "Address", placeholder = "example.com", keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri)
            Spacer(Modifier.height(10.dp))
            AnchorTextField(text, { text = it }, "Text to show", placeholder = "Only when no text is selected")
        }
    }
}

/** The left column of the PC: the headings of this document, or the other documents of its family. */
@Composable
private fun DocSide(session: DocSession, families: List<DocFamily>, documents: kotlinx.coroutines.flow.Flow<List<DocInfo>>, id: String, onOpen: (String) -> Unit) {
    var tab by rememberSaveable { mutableStateOf("Outline") }
    val docs by documents.collectAsState(initial = emptyList())
    Column(Modifier.width(236.dp).fillMaxHeight().background(CardBg).verticalScroll(rememberScrollState()).padding(12.dp)) {
        AnchorSegments(listOf("Outline" to "Outline", "Family" to "Family"), tab, { tab = it })
        Spacer(Modifier.height(10.dp))
        if (tab == "Outline") {
            if (session.look.outline.isEmpty()) Text("Headings appear here.", color = Muted, fontSize = 13.sp)
            session.look.outline.forEachIndexed { index, (level, text) ->
                Box(Modifier.fillMaxWidth().heightIn(min = 38.dp).clip(RoundedCornerShape(8.dp)).clickable { session.js("DW.go($index)") }.padding(start = (8 + 12 * (level - 1)).dp, end = 6.dp, top = 6.dp, bottom = 6.dp), contentAlignment = Alignment.CenterStart) {
                    Text(text, color = if (level == 1) Ink else Muted, fontSize = 13.sp, fontWeight = if (level == 1) FontWeight.SemiBold else FontWeight.Normal, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        } else {
            val family = families.firstOrNull { it.id == session.family }
            Text(family?.name ?: "This document has no family.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            if (family != null) docs.filter { it.family == family.id && !it.trashed }.forEach { doc ->
                Box(Modifier.fillMaxWidth().heightIn(min = 42.dp).clip(RoundedCornerShape(8.dp)).background(if (doc.id == id) AccentTint else Color.Transparent).clickable(enabled = doc.id != id) { onOpen(doc.id) }.padding(horizontal = 8.dp, vertical = 8.dp), contentAlignment = Alignment.CenterStart) {
                    Text(doc.title, color = Ink, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis) }
            }
        }
    }
}

/** The line at the bottom, as on the PC: pages, words and zoom. */
@Composable
private fun DocStatus(session: DocSession, side: Boolean, onSide: () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().background(CardBg).navigationBarsPadding()) {
        val width = maxWidth
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (width >= 900.dp) IconButton(onClick = onSide) { Icon(Icons.Rounded.ViewSidebar, if (side) "Hide side panel" else "Show side panel", tint = Ink) }
            val look = session.look
            Text((if (session.textView) "" else "${look.pages} ${if (look.pages == 1) "page" else "pages"} · ") + "${look.words} words", Modifier.weight(1f).padding(start = 8.dp), color = Muted, fontSize = 13.sp)
            if (!session.textView) {
                IconButton(onClick = { session.zoomTo(session.zoom - 10) }) { Icon(Icons.Rounded.Remove, "Zoom out", tint = Ink) }
                Box(Modifier.heightIn(min = 40.dp).widthIn(min = 56.dp).clip(RoundedCornerShape(10.dp)).clickable(onClickLabel = "Real size") { session.zoomTo(100) }, contentAlignment = Alignment.Center) { Text("${session.zoom}%", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold) }
                IconButton(onClick = { session.zoomTo(session.zoom + 10) }) { Icon(Icons.Rounded.Add, "Zoom in", tint = Ink) }
                AnchorButton("Fit width", { session.fitWidth((if (side && width >= 900.dp) width - 236.dp else width).value) }, kind = ButtonKind.Quiet)
            }
        }
    }
}

@Composable
private fun Tool(icon: ImageVector, label: String, on: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    Box(Modifier.size(42.dp).clip(RoundedCornerShape(10.dp)).background(if (on) AccentTint else Color.Transparent).clickable(enabled = enabled, onClickLabel = label, onClick = onClick), contentAlignment = Alignment.Center) {
        Icon(icon, label, Modifier.size(22.dp), tint = if (!enabled) BarFilled else if (on) Accent else Ink)
    }
}
