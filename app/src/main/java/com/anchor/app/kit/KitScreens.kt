package com.anchor.app.kit

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.AppHost
import com.anchor.app.NativeApp
import com.anchor.app.NativeWidgetSpec
import com.anchor.app.PageFrame
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.productivity.dayOf
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

private val WEEKDAYS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

/** An app of the kit, behaving like any app that is built into ANCHOR. */
internal class KitApp(private val definition: KitDefinition) : NativeApp {
    override val id = definition.appId
    override val widgets = definition.widgets.map { NativeWidgetSpec(it.id, it.surface, it.title, it.description) }

    @Composable
    override fun Screen(host: AppHost, request: String?) {
        val screens = definition.screens
        var current by rememberSaveable { mutableStateOf(screens.firstOrNull { it.id == request }?.id ?: screens.first().id) }
        val screen = screens.firstOrNull { it.id == current } ?: screens.first()
        PageFrame(host.tablet) {
            if (screens.size > 1) {
                AnchorSegments(screens.map { it.id to it.title }, screen.id, { current = it })
                Spacer(Modifier.height(12.dp))
            }
            key(screen.id) { KitBlocks(definition, screen.blocks, host, tile = false) }
        }
    }

    /** The names of its pages, for apps that bring their own first page and keep the others. */
    val pages get() = definition.screens.map { it.id to it.title }
    @Composable
    fun Page(id: String, host: AppHost) { definition.screens.firstOrNull { it.id == id }?.let { screen -> key(id) { KitBlocks(definition, screen.blocks, host, tile = false) } } }

    @Composable
    override fun Widget(id: String, host: AppHost) {
        definition.widgets.firstOrNull { it.id == id }?.let { KitBlocks(definition, it.blocks, host, tile = true) }
    }
}

private class KitStore(private val app: KitDefinition, private val dao: AnchorDao, private val changed: () -> Unit) {
    fun observe() = app.records.keys.map { dao.observeRecords(app.appId, it) }
        .let { flows -> if (flows.isEmpty()) flowOf(emptyList()) else combine(flows) { lists -> lists.flatMap { it }.mapNotNull(KitMath::row) } }

    suspend fun save(type: String, id: String, change: (JSONObject) -> Unit) {
        val old = dao.record(app.appId, type, id)?.takeIf { !it.deleted }
        val data = old?.let { runCatching { JSONObject(it.payloadJson) }.getOrNull() } ?: JSONObject().put("created_at", LocalDateTime.now().withNano(0).toString())
        change(data)
        dao.saveLocalChange(RecordEntity(app.appId, type, id, data.toString(), System.currentTimeMillis()), "upsert")
        changed()
    }

    suspend fun delete(row: KitRow) {
        dao.record(app.appId, row.type, row.id)?.let { dao.saveLocalChange(it.copy(payloadJson = "{}", deleted = true, updatedAt = System.currentTimeMillis()), "delete") }
        changed()
    }
}

@Composable
private fun KitBlocks(app: KitDefinition, blocks: List<JSONObject>, host: AppHost, tile: Boolean) {
    val store = remember(app) { KitStore(app, host.dao, host.changed) }
    val rows by remember(app) { store.observe() }.collectAsState(initial = null)
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<Pair<KitRecord, KitRow?>?>(null) }
    val all = rows ?: return
    val today = LocalDate.now()

    @Composable fun frame(title: String, content: @Composable ColumnScope.() -> Unit) {
        if (tile) Column(Modifier.fillMaxWidth().padding(bottom = 6.dp), content = content)
        else {
            AnchorCard {
                if (title.isNotBlank()) { Text(title, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(8.dp)) }
                content()
            }
            Spacer(Modifier.height(12.dp))
        }
    }
    val small = if (tile) 13.sp else 15.sp

    blocks.forEach { block ->
        val label = block.optString("label")
        when (block.optString("type")) {
            "text" -> Text(block.optString("text"), Modifier.padding(bottom = 12.dp), color = Muted, fontSize = if (tile) 12.sp else 14.sp)
            "add" -> app.records[block.optString("record")]?.let { record ->
                AnchorButton(label.ifBlank { "Add ${record.label.lowercase()}" }, { editing = record to null }, Modifier.fillMaxWidth(), if (tile) ButtonKind.Secondary else ButtonKind.Primary)
                Spacer(Modifier.height(12.dp))
            }
            "value" -> frame("") {
                val spec = block.optJSONObject("value") ?: JSONObject()
                val number = KitMath.value(spec, all, today)
                Text(label, color = Muted, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.Bottom) {
                    Text(number?.let { KitMath.show(it) } ?: "–", color = Ink, fontSize = if (tile) 26.sp else 32.sp, fontWeight = FontWeight.Bold)
                    if (block.optString("unit").isNotBlank()) Text(" " + block.optString("unit"), Modifier.padding(bottom = 5.dp), color = Muted, fontSize = 14.sp)
                }
                val goal = block.optDouble("goal", 0.0)
                if (goal > 0) {
                    Spacer(Modifier.height(6.dp))
                    Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Track)) {
                        Box(Modifier.fillMaxHeight().fillMaxWidth(((number ?: 0.0) / goal).toFloat().coerceIn(0f, 1f)).clip(RoundedCornerShape(4.dp)).background(Accent))
                    }
                }
            }
            "bars" -> frame(label) {
                val spec = block.optJSONObject("value") ?: JSONObject()
                val count = block.optInt("days", 7).coerceIn(2, 31)
                val days = (count - 1 downTo 0).map { today.minusDays(it.toLong()) }
                val values = days.map { KitMath.value(spec, all, today, it) ?: 0.0 }
                val peak = values.max().coerceAtLeast(1.0)
                Row(Modifier.fillMaxWidth().height(if (tile) 90.dp else 130.dp), horizontalArrangement = Arrangement.spacedBy(if (count > 7) 2.dp else 6.dp)) {
                    days.forEachIndexed { index, day ->
                        Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                            if (count <= 7 && !tile) Text(KitMath.show(values[index]), color = Muted, fontSize = narrowText(11), maxLines = 1, softWrap = false)
                            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                                Box(Modifier.fillMaxWidth(.78f).fillMaxHeight((values[index] / peak).toFloat().coerceAtLeast(.03f)).clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                                    .background(if (values[index] == 0.0) BarEmpty else if (day == today) Accent else BarFilled))
                            }
                            if (count <= 7) Text(day.dayOfWeek.name.take(1), color = Muted, fontSize = narrowText(11), maxLines = 1)
                        }
                    }
                }
            }
            "checklist" -> {
                val record = app.records[block.optString("items")]
                val log = block.optString("log")
                val items = all.filter { it.type == record?.type && KitMath.due(it.data, today) }.sortedBy { it.data.optString("created_at") }
                val ticks = KitMath.ticks(all, log)
                frame(label) {
                    if (items.isEmpty()) Text(block.optString("empty").ifBlank { "Nothing for today." }, color = Muted, fontSize = 13.sp)
                    items.forEach { item ->
                        val days = ticks[item.id].orEmpty()
                        val done = today in days
                        val title = KitMath.fill(record?.title.orEmpty(), item.data)
                        fun toggle() { scope.launch { store.save(log, KitMath.tickId(app.appId, log, item.id, today)) { it.put("item", item.id).put("day", today.toString()).put("done", !done).put("at", LocalDateTime.now().withNano(0).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))) } } }
                        Row(Modifier.fillMaxWidth().clickable { if (tile) toggle() else if (record != null) editing = record to item }, verticalAlignment = Alignment.CenterVertically) {
                            AnchorCheckBox(done, { toggle() }, title, Modifier.offset(x = (-9).dp))
                            Text(title, Modifier.weight(1f).offset(x = (-6).dp), color = if (done) Muted else Ink, fontSize = small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            val streak = KitMath.streak(days, today) { KitMath.due(item.data, it) }
                            if (streak > 1) Text(if (tile) "$streak" else "$streak days", color = AccentText, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
            "list" -> app.records[block.optString("record")]?.let { record ->
                val sort = block.optString("sort", "-created_at")
                val field = sort.removePrefix("-")
                val order = compareBy<KitRow> { (it.data.opt(field) as? Number)?.toDouble() ?: 0.0 }.thenBy { KitMath.show(it.data.opt(field)) }
                val shown = all.filter { it.type == record.type && KitMath.matches(block.optJSONObject("where"), it.data, today) }
                    .sortedWith(if (sort.startsWith("-")) order.reversed() else order).take(block.optInt("limit", if (tile) 12 else 200))
                val action = block.optJSONObject("action")
                frame(label) {
                    if (shown.isEmpty()) Text(block.optString("empty").ifBlank { "Nothing here yet." }, color = Muted, fontSize = 13.sp)
                    shown.forEachIndexed { index, row ->
                        if (index > 0) HorizontalDivider(color = Line)
                        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable { if (tile) host.open(app.appId, null) else editing = record to row }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(KitMath.fill(block.optString("title").ifBlank { record.title }, row.data).ifBlank { record.label }, color = Ink, fontSize = small, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val under = KitMath.fill(block.optString("subtitle"), row.data)
                                if (under.isNotBlank()) Text(under, color = Muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            if (action != null) AnchorButton(action.optString("label", "Done"), {
                                scope.launch { store.save(record.type, row.id) { data -> action.optJSONObject("set")?.let { set -> set.keys().forEach { key ->
                                    data.put(key, when (set.opt(key)) { "today" -> today.toString(); "now" -> LocalDateTime.now().withNano(0).toString(); else -> set.opt(key) }) } } } }
                            }, kind = ButtonKind.Secondary)
                        }
                    }
                }
            }
            "timer" -> app.records[block.optString("record")]?.let { record -> frame(label) { KitTimer(app, block, record, store) } }
            "group" -> frame(label) { KitDefinition.objects(block.optJSONArray("blocks")).forEach { KitBlocks(app, listOf(it), host, true) } }
        }
    }
    editing?.let { (record, row) -> KitForm(app, record, row, all, { editing = null },
        onSave = { values -> scope.launch { store.save(record.type, row?.id ?: UUID.randomUUID().toString()) { data -> values.keys().forEach { data.put(it, values.get(it)) } }; editing = null } },
        onDelete = row?.let { { scope.launch { store.delete(it); editing = null } } }) }
}

/** Counts down and then saves a record with the minutes. It keeps counting while ANCHOR is in the background. */
@Composable
private fun KitTimer(app: KitDefinition, block: JSONObject, record: KitRecord, store: KitStore) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("anchor_account_state", android.content.Context.MODE_PRIVATE) }
    val key = "timer_${app.appId}_${record.type}"
    var minutes by rememberSaveable { mutableIntStateOf(block.optInt("minutes", 25).coerceIn(1, 600)) }
    var started by remember { mutableLongStateOf(prefs.getLong(key, 0)) }
    var length by remember { mutableIntStateOf(prefs.getInt("${key}_minutes", minutes)) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val scope = rememberCoroutineScope()
    fun stop() { started = 0; prefs.edit().remove(key).remove("${key}_minutes").apply() }
    fun finish(done: Int) {
        val day = java.time.Instant.ofEpochMilli(started).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
        // The id comes from the start, so the same session can never be saved twice.
        val id = KitMath.tickId(app.appId, record.type, started.toString(), day)
        stop()
        if (done > 0) scope.launch { store.save(record.type, id) { it.put("day", day.toString()).put(block.optString("field", "minutes"), done) } }
    }
    LaunchedEffect(started) {
        while (started > 0) {
            now = System.currentTimeMillis()
            if (now - started >= length * 60_000L) { finish(length); break }
            delay(500)
        }
    }
    val left = if (started > 0) ((length * 60_000L - (now - started)) / 1000).coerceAtLeast(0) else minutes * 60L
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("%d:%02d".format(left / 60, left % 60), color = Ink, fontSize = 40.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (started > 0) {
                AnchorButton("Stop", { finish(((System.currentTimeMillis() - started) / 60_000).toInt()) }, kind = ButtonKind.Secondary)
            } else {
                AnchorButton("– 5", { minutes = (minutes - 5).coerceAtLeast(5) }, kind = ButtonKind.Secondary)
                AnchorButton("Start", { length = minutes; started = System.currentTimeMillis(); now = started; prefs.edit().putLong(key, started).putInt("${key}_minutes", minutes).apply() })
                AnchorButton("+ 5", { minutes = (minutes + 5).coerceAtMost(600) }, kind = ButtonKind.Secondary)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KitForm(
    app: KitDefinition, record: KitRecord, row: KitRow?, all: List<KitRow>, onDismiss: () -> Unit,
    onSave: (JSONObject) -> Unit, onDelete: (() -> Unit)?
) {
    val today = LocalDate.now()
    val values = remember { mutableStateMapOf<String, String>().apply {
        record.fields.forEach { field ->
            val value = if (row != null) row.data.opt(field.id) else if (field.default == "today") today.toString() else field.default
            put(field.id, if (value is JSONArray) (0 until value.length()).joinToString(",") { value.optString(it) } else KitMath.show(value).let {
                if (field.type == "bool") (value == true).toString() else it })
        }
    } }
    var error by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<KitField?>(null) }
    var sure by remember { mutableStateOf(false) }
    fun save() {
        val out = JSONObject()
        for (field in record.fields) {
            val text = values[field.id].orEmpty().trim()
            if (field.required && text.isBlank()) { error = "${field.label} is missing."; return }
            out.put(field.id, when (field.type) {
                "number" -> if (text.isBlank()) JSONObject.NULL else text.replace(',', '.').toDoubleOrNull()?.let { if (it % 1.0 == 0.0) it.toLong() else it } ?: run { error = "${field.label} must be a number."; return }
                "bool" -> text == "true"
                "weekdays" -> JSONArray().apply { text.split(",").mapNotNull { it.toIntOrNull() }.sorted().forEach { put(it) } }
                "time" -> if (text.isBlank() || Regex("([01]?\\d|2[0-3]):[0-5]\\d").matches(text)) text else { error = "${field.label} must look like 18:30."; return }
                else -> text
            })
        }
        onSave(out)
    }
    AnchorPanel(if (row == null) "New ${record.label.lowercase()}" else record.label, onDismiss, buttons = {
        if (onDelete != null) AnchorButton(if (sure) "Really delete?" else "Delete", { if (sure) onDelete() else sure = true }, kind = if (sure) ButtonKind.Danger else ButtonKind.Quiet)
        AnchorButton("Cancel", onDismiss, kind = ButtonKind.Quiet)
        AnchorButton("Save", { save() })
    }) {
        record.fields.forEach { field ->
            val label = if (field.unit.isBlank()) field.label else "${field.label} (${field.unit})"
            val value = values[field.id].orEmpty()
            fun set(text: String) { values[field.id] = text; error = null }
            when (field.type) {
                "date" -> AnchorPickField(label, dayOf(value)?.format(shortDate) ?: "No date", { picking = field })
                "bool" -> Row(Modifier.fillMaxWidth().clickable { set((value != "true").toString()) }, verticalAlignment = Alignment.CenterVertically) {
                    AnchorCheckBox(value == "true", { set(it.toString()) }, label); Text(label, color = Ink, fontSize = 15.sp) }
                "choice", "ref", "weekdays" -> {
                    val options = when (field.type) {
                        "choice" -> field.options.map { it to it }
                        "weekdays" -> WEEKDAYS.mapIndexed { index, day -> index.toString() to day }
                        else -> all.filter { it.type == field.of }.map { it.id to KitMath.fill(app.records[field.of]?.title.orEmpty(), it.data) }
                    }
                    val chosen = value.split(",").filter { it.isNotBlank() }
                    Text(label, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(5.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        options.forEach { (id, text) ->
                            val on = if (field.type == "weekdays") id in chosen else value == id
                            AnchorButton(text, { set(if (field.type != "weekdays") (if (on && !field.required) "" else id) else (if (on) chosen - id else chosen + id).joinToString(",")) },
                                kind = if (on) ButtonKind.Primary else ButtonKind.Secondary)
                        }
                    }
                }
                else -> AnchorTextField(value, { set(it) }, label, lines = if (field.type == "note") 4 else 1,
                    keyboardType = if (field.type == "number") KeyboardType.Decimal else KeyboardType.Text, placeholder = if (field.type == "time") "18:30" else "")
            }
            Spacer(Modifier.height(12.dp))
        }
        error?.let { Text(it, color = ErrorText, fontSize = 13.sp) }
    }
    picking?.let { field -> AnchorDatePanel(field.label, dayOf(values[field.id]), { picking = null }, { values[field.id] = it?.toString().orEmpty(); picking = null }, clearLabel = if (field.required) null else "No date") }
}
