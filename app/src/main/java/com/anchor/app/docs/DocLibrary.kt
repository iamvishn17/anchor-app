package com.anchor.app.docs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.AppHost
import com.anchor.app.NativeApp
import com.anchor.app.NativeWidgetSpec
import com.anchor.app.PageFrame
import com.anchor.app.productivity.WritingScore
import com.anchor.app.ui.components.*
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import org.json.JSONObject

internal object DocWriterApp : NativeApp {
    override val id = DocStore.APP
    override val score = WritingScore
    override val widgets = listOf(
        NativeWidgetSpec("last", "dashboard", "Last document", "Carry on where you stopped."),
        NativeWidgetSpec("words", "dashboard", "Words today", "Today's words, your goal and the last seven days."),
        NativeWidgetSpec("new", "services", "New document", "Start from a template."),
        NativeWidgetSpec("recent", "services", "Recent documents", "Open one of your last documents.")
    )

    /** A request is "open:<document id>" or "new:<template id>". */
    @Composable
    override fun Screen(host: AppHost, request: String?) {
        val context = LocalContext.current
        val store = remember { DocStore(context.applicationContext, host.dao) }
        var open by rememberSaveable(request) { mutableStateOf(request) }
        val page = open
        if (page == null) DocLibraryScreen(host, store) { open = it }
        else key(page) { DocEditorScreen(host, store, page, onOpen = { open = it }, onClose = { open = null }) }
    }

    @Composable
    override fun Widget(id: String, host: AppHost) {
        val context = LocalContext.current
        val store = remember { DocStore(context.applicationContext, host.dao) }
        fun go(request: String) = host.open(DocStore.APP, request)
        if (id == "words") {
            val words by remember { store.observeWords() }.collectAsState(initial = emptyMap())
            val goal by remember { store.observeGoal() }.collectAsState(initial = 300)
            val today = LocalDate.now()
            Text((words[today] ?: 0).toString(), color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
            Text("of $goal words", color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(6.dp))
            val days = (6L downTo 0L).map { today.minusDays(it) }
            val peak = days.maxOf { words[it] ?: 0 }.coerceAtLeast(1)
            Row(Modifier.fillMaxWidth().height(54.dp), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
                days.forEach { day -> Box(Modifier.weight(1f).fillMaxHeight(((words[day] ?: 0).toFloat() / peak).coerceAtLeast(.05f))
                    .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(if (day == today) Accent else if (words[day] == null) BarEmpty else BarFilled)) }
            }
            return
        }
        if (id == "new") {
            store.templates.forEach { TileLine(it.label) { go("new:${it.id}") } }
            return
        }
        val docs by remember { store.observeDocuments().flowOn(Dispatchers.Default) }.collectAsState(initial = null)
        val live = docs?.filter { !it.trashed } ?: return
        if (live.isEmpty()) { Text("Nothing written yet.", color = Muted, fontSize = 13.sp); return }
        if (id == "last") {
            val doc = live.first()
            Text(doc.title, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(DocStore.whenText(doc.updatedAt), color = Muted, fontSize = 12.sp)
            Spacer(Modifier.height(10.dp))
            AnchorButton("Continue", { go("open:${doc.id}") }, kind = ButtonKind.Secondary)
        } else live.take(12).forEach { doc -> TileLine(doc.title) { go("open:${doc.id}") } }
    }
}

@Composable
private fun TileLine(text: String, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 38.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = onClick), contentAlignment = Alignment.CenterStart) {
        Text(text, color = Ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun familyColor(text: String): Color = runCatching { Color(android.graphics.Color.parseColor(text)) }.getOrDefault(Muted)

private const val ALL = "all"
private const val STARRED = "starred"
private const val TRASH = "trash"

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DocLibraryScreen(host: AppHost, store: DocStore, onOpen: (String) -> Unit) {
    val docs by remember { store.observeDocuments().flowOn(Dispatchers.Default) }.collectAsState(initial = null)
    val families by remember { store.observeFamilies() }.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()
    var view by rememberSaveable { mutableStateOf(ALL) }
    var search by rememberSaveable { mutableStateOf("") }
    var sort by rememberSaveable { mutableStateOf("Last edited") }
    var sortMenu by remember { mutableStateOf(false) }
    var newPanel by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<DocInfo?>(null) }
    var moving by remember { mutableStateOf<DocInfo?>(null) }
    var deleting by remember { mutableStateOf<DocInfo?>(null) }
    var family by remember { mutableStateOf<DocFamily?>(null) }
    var makeFamily by remember { mutableStateOf(false) }
    if (families.none { it.id == view } && view !in setOf(ALL, STARRED, TRASH) && docs != null) view = ALL
    fun act(work: suspend () -> Unit) { scope.launch { try { work(); host.changed() } catch (_: IncompleteDocument) { host.notice("This document is still downloading. Sync and try again.") } } }

    PageFrame(host.tablet) {
        AnchorTextField(search, { search = it }, "Search", placeholder = "Title or text")
        Spacer(Modifier.height(10.dp))
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("All", view == ALL) { view = ALL }
            Chip("Starred", view == STARRED) { view = STARRED }
            families.forEach { item -> Chip(item.name, view == item.id, familyColor(item.color), onLong = { family = item }) { view = item.id } }
            Chip("+ Family", false) { makeFamily = true }
            Chip("Trash", view == TRASH) { view = TRASH }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                AnchorButton(sort, { sortMenu = true }, kind = ButtonKind.Quiet)
                AnchorMenu(sortMenu, { sortMenu = false }, listOf("Last edited", "Newest", "Name").map { AnchorMenuItem(it) { sort = it } })
            }
            AnchorButton("New document", { newPanel = true })
        }
        Spacer(Modifier.height(12.dp))
        val all = docs ?: return@PageFrame
        val shown = all.filter { doc -> when (view) { TRASH -> doc.trashed; STARRED -> !doc.trashed && doc.starred; ALL -> !doc.trashed; else -> !doc.trashed && doc.family == view } }
            .filter { search.isBlank() || it.title.contains(search.trim(), true) || it.preview.contains(search.trim(), true) }
            .let { list -> when (sort) { "Name" -> list.sortedBy { it.title.lowercase() }; "Newest" -> list.sortedByDescending { it.createdAt }; else -> list } }
        if (shown.isEmpty()) Text(when { search.isNotBlank() -> "No document found."; view == TRASH -> "The trash is empty."; view == ALL -> "No documents yet. Start your first one."; else -> "Nothing here yet." },
            Modifier.padding(vertical = 40.dp).align(Alignment.CenterHorizontally), color = Muted, fontSize = 15.sp)
        val columns = if (host.tablet) 4 else 2
        shown.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { doc ->
                    var menu by remember(doc.id) { mutableStateOf(false) }
                    val color = families.firstOrNull { it.id == doc.family }?.color?.let(::familyColor)
                    Box(Modifier.weight(1f)) {
                        Column(Modifier.clip(RoundedCornerShape(12.dp)).combinedClickable(onLongClick = { menu = true }) { if (doc.trashed) menu = true else onOpen("open:${doc.id}") }) {
                            Surface(Modifier.fillMaxWidth().aspectRatio(.92f), shape = RoundedCornerShape(12.dp), color = CardBg, border = BorderStroke(1.dp, Line)) {
                                Box {
                                    Text(doc.preview.ifBlank { "Empty page" }, Modifier.padding(start = 14.dp, end = 14.dp, top = 16.dp), color = if (doc.preview.isBlank()) Muted else Ink, fontSize = 9.sp, lineHeight = 13.sp, overflow = TextOverflow.Ellipsis)
                                    if (color != null) Box(Modifier.fillMaxWidth().height(5.dp).background(color))
                                    if (doc.starred) Icon(Icons.Rounded.Star, "Starred", Modifier.align(Alignment.BottomEnd).padding(8.dp).size(18.dp), tint = Amber)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(doc.title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(DocStore.whenText(doc.updatedAt) + if (doc.pages > 0) " · ${doc.pages} ${if (doc.pages == 1) "page" else "pages"}" else "", color = Muted, fontSize = 12.sp, maxLines = 1)
                        }
                        AnchorMenu(menu, { menu = false }, if (doc.trashed) listOf(
                            AnchorMenuItem("Restore") { act { store.update(doc.id) { put("trashed_at", JSONObject.NULL) } } },
                            AnchorMenuItem("Delete for ever", danger = true) { deleting = doc }
                        ) else listOf(
                            AnchorMenuItem("Open") { onOpen("open:${doc.id}") },
                            AnchorMenuItem("Rename") { renaming = doc },
                            AnchorMenuItem(if (doc.starred) "Remove star" else "Star") { act { store.update(doc.id) { put("starred", !doc.starred) } } },
                            AnchorMenuItem("Move to family") { moving = doc },
                            AnchorMenuItem("Duplicate") { act { store.duplicate(doc) } },
                            AnchorMenuItem("Move to trash", danger = true) { act { store.update(doc.id) { put("trashed_at", DocStore.now()) } } }
                        ))
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }

    if (newPanel) AnchorPanel("New document", { newPanel = false }, buttons = { AnchorButton("Cancel", { newPanel = false }, kind = ButtonKind.Quiet) }) {
        val folder = families.firstOrNull { it.id == view }
        if (folder != null) Text("It goes into ${folder.name}.", color = Muted, fontSize = 13.sp)
        store.templates.forEach { template ->
            Box(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { newPanel = false; onOpen("new:${template.id}" + (folder?.let { ":" + it.id } ?: "")) }, contentAlignment = Alignment.CenterStart) {
                Text(template.label, color = Ink, fontSize = 15.sp) }
        }
    }
    renaming?.let { doc -> RenamePanel(doc.title, { renaming = null }) { act { store.rename(doc.id, it) }; renaming = null } }
    moving?.let { doc -> FamilyPanel(families, doc.family, { moving = null }) { target -> act { store.update(doc.id) { put("family_id", target ?: JSONObject.NULL) } }; moving = null } }
    deleting?.let { doc -> AnchorPanel("Delete for ever?", { deleting = null }, "“${doc.title}” is deleted from all your devices. This cannot be undone.", buttons = {
        AnchorButton("Cancel", { deleting = null }, kind = ButtonKind.Quiet)
        AnchorButton("Delete", { act { store.deleteForever(doc) }; deleting = null }, kind = ButtonKind.Danger)
    }) }
    if (makeFamily || family != null) {
        val old = family
        var name by remember(old) { mutableStateOf(old?.name.orEmpty()) }
        var color by remember(old) { mutableStateOf(old?.color ?: store.familyColors.first()) }
        var problem by remember(old) { mutableStateOf<String?>(null) }
        fun close() { makeFamily = false; family = null }
        AnchorPanel(if (old == null) "New family" else "Family", ::close, if (old == null) "A family keeps related documents together." else null, buttons = {
            if (old != null) AnchorButton("Delete family", { act { store.deleteFamily(old.id) }; close() }, kind = ButtonKind.Quiet)
            AnchorButton("Cancel", ::close, kind = ButtonKind.Quiet)
            AnchorButton("Save", { scope.launch { try { store.saveFamily(old?.id, name, color); host.changed(); close() } catch (e: IllegalArgumentException) { problem = e.message } } })
        }) {
            AnchorTextField(name, { name = it; problem = null }, "Name")
            Spacer(Modifier.height(12.dp))
            ColorRow(store.familyColors, color) { color = it }
            problem?.let { Spacer(Modifier.height(8.dp)); Text(it, color = ErrorText, fontSize = 13.sp) }
            if (old != null) { Spacer(Modifier.height(8.dp)); Text("Deleting a family keeps its documents.", color = Muted, fontSize = 12.sp) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ColorRow(colors: List<String>, chosen: String, onPick: (String) -> Unit) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        colors.forEach { color ->
            Box(Modifier.size(40.dp).clip(CircleShape).clickable { onPick(color) }.semantics { contentDescription = "Colour $color" }
                .border(2.dp, if (color.equals(chosen, true)) Ink else Color.Transparent, CircleShape).padding(5.dp)) {
                Box(Modifier.fillMaxSize().clip(CircleShape).background(familyColor(color)).border(1.dp, Line, CircleShape)) }
        }
    }
}

@Composable
internal fun RenamePanel(title: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by remember { mutableStateOf(title) }
    AnchorPanel("Name", onDismiss, buttons = {
        AnchorButton("Cancel", onDismiss, kind = ButtonKind.Quiet)
        AnchorButton("Save", { onSave(text) }, enabled = text.isNotBlank())
    }) { AnchorTextField(text, { text = it }, "Document name", onDone = { if (text.isNotBlank()) onSave(text) }) }
}

@Composable
internal fun FamilyPanel(families: List<DocFamily>, current: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    AnchorPanel("Move to family", onDismiss, buttons = { AnchorButton("Cancel", onDismiss, kind = ButtonKind.Quiet) }) {
        (listOf<DocFamily?>(null) + families).forEach { family ->
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { onPick(family?.id) }, verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(14.dp).clip(CircleShape).background(family?.let { familyColor(it.color) } ?: BarEmpty))
                Spacer(Modifier.width(12.dp))
                Text(family?.name ?: "No family", color = Ink, fontSize = 15.sp, fontWeight = if (family?.id == current) FontWeight.Bold else FontWeight.Normal)
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Chip(text: String, on: Boolean, dot: Color? = null, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(Modifier.heightIn(min = 38.dp).clip(RoundedCornerShape(50)).background(if (on) Ink else CardBg).border(1.dp, if (on) Ink else Line, RoundedCornerShape(50))
        .combinedClickable(onLongClick = onLong, onClick = onClick).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (dot != null) { Box(Modifier.size(9.dp).clip(CircleShape).background(dot)); Spacer(Modifier.width(7.dp)) }
        Text(text, color = if (on) Color.White else Ink, fontSize = 13.sp, maxLines = 1)
    }
}
