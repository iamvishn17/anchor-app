package com.anchor.app.tasks

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.AppHost
import com.anchor.app.PageFrame
import com.anchor.app.alarm.NumberWheel
import com.anchor.app.rules.*
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import org.json.JSONArray

private val HOUR = DateTimeFormatter.ofPattern("HH:mm")
internal val DAY_MONTH: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d MMMM")
private const val HABIT = 3
private const val LEAVE = 5
private fun rankColor(rank: Int) = when (rank) { Tasks.HIGH -> graphColor(2); Tasks.MID -> graphColor(1); Tasks.LOW -> Muted; else -> graphColor(HABIT) }
private fun rankText(rank: Int) = when (rank) { Tasks.HIGH -> graphText(2); Tasks.MID -> graphText(1); Tasks.LOW -> Muted; else -> graphText(HABIT) }
internal fun colorOf(entry: Entry) = entry.habit?.let { habitColor(it) } ?: rankColor(entry.rank)
internal fun habitColor(habit: Habit) = graphColor(if (habit.leave) LEAVE else HABIT)

/** Ticks or unticks one line of today. Finished tasks stay finished, except with Undo. */
internal fun AppHost.toggle(model: TasksModel, entry: Entry) {
    val actions = TasksActions(model, LocalDateTime.now())
    if (!entry.done) act(actions.finish(entry), "Done: ${entry.title}")
    else if (entry.habit?.let { it.mode == HabitMode.LIMIT && it.count(model.today) > it.limitOn(model.today) } == true) notice("Over the limit today. Tomorrow is a new day.")
    else actions.untick(entry)?.let { act(it) } ?: notice("A finished task stays finished.")
}

@Composable
internal fun TasksScreen(host: AppHost) {
    val model = host.hub.tasks.collectAsState().value ?: return
    var page by rememberSaveable { mutableStateOf("today") }
    var settings by remember { mutableStateOf(false) }
    PageFrame(host.tablet) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            AnchorSegments(listOf("today" to "Today", "habits" to "Habits", "calendar" to "Calendar"), page, { page = it }, Modifier.weight(1f))
            IconButton(onClick = { settings = true }) { Icon(Icons.Rounded.Tune, "Tasks settings", tint = Ink) }
        }
        Spacer(Modifier.height(12.dp))
        when (page) { "today" -> TodayPage(model, host); "habits" -> HabitsPage(model, host); else -> CalendarPage(model, host) }
    }
    if (settings) TasksSettings(model, host) { settings = false }
}

// ---------- Today ----------

@Composable
private fun TodayPage(model: TasksModel, host: AppHost) {
    var tomorrow by rememberSaveable { mutableStateOf(false) }
    val day = if (tomorrow) model.today.plusDays(1) else model.today
    val entries = remember(model, day) { model.entries(day) }
    var others by remember { mutableStateOf(false) }
    val offered = remember(model, day) { model.others.items(day) }
    @Composable fun list() {
        HeadCard(model, entries, day, tomorrow) { tomorrow = it }
        if (!tomorrow) Yesterday(model, host)
        Spacer(Modifier.height(12.dp))
        QuickAdd(model, day, host)
        if (!host.tablet && offered.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            AnchorButton("Add from your other apps", { others = true }, Modifier.fillMaxWidth(), ButtonKind.Secondary)
        }
        Spacer(Modifier.height(12.dp))
        EntryList(model, entries, day, host)
    }
    if (host.tablet && offered.isNotEmpty()) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1.9f)) { list() }
        Column(Modifier.weight(1f)) { AnchorCard { Heading("From your other apps"); OtherApps(model, offered, day, host) } }
    } else list()
    if (others) AnchorPanel("From your other apps", { others = false }, "Ticking them here ticks them in their own app.", buttons = { AnchorButton("Done", { others = false }) }) { OtherApps(model, offered, day, host) }
}

@Composable
private fun HeadCard(model: TasksModel, entries: List<Entry>, day: LocalDate, tomorrow: Boolean, onDay: (Boolean) -> Unit) {
    val now by produceState(LocalDateTime.now()) { while (true) { delay(15_000); value = LocalDateTime.now() } }
    val done = entries.count { it.done }
    AnchorCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RingOf(if (entries.isEmpty()) 0f else done.toFloat() / entries.size, 62.dp) { Text("$done", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                val left = model.clock.left(now)
                Text(when { tomorrow -> day.format(DAY_MONTH); left > 0 -> "${spanText(left)} until bedtime"; else -> "Time to sleep" }, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Small(if (entries.isEmpty()) "Nothing planned yet" else if (tomorrow) "${entries.size} planned" else "$done of ${entries.size} done")
            }
        }
        Spacer(Modifier.height(12.dp))
        AnchorSegments(listOf(false to "Today", true to "Tomorrow"), tomorrow, onDay)
    }
}

@Composable
private fun Yesterday(model: TasksModel, host: AppHost) {
    val open = remember(model) { model.forgotten() }
    if (open.isEmpty()) return
    Spacer(Modifier.height(12.dp))
    Surface(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = CardBg, border = BorderStroke(1.5.dp, Accent)) {
        Column(Modifier.padding(16.dp)) {
            Heading("Forgot to tick something yesterday?")
            Small("Tap what you did. It counts for yesterday.")
            Spacer(Modifier.height(8.dp))
            open.forEach { entry ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(Track)
                    .clickable(role = Role.Button, onClickLabel = "Done yesterday") { host.act(TasksActions(model, LocalDateTime.now()).finishLate(entry), "Counted for yesterday: ${entry.title}") }
                    .heightIn(min = 46.dp).padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        if (entry.source.isNotEmpty()) Small(entry.source)
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            AnchorButton("That was all", { host.act(TasksActions(model).closeYesterday()) }, kind = ButtonKind.Secondary)
        }
    }
}

@Composable
private fun QuickAdd(model: TasksModel, day: LocalDate, host: AppHost) {
    var title by rememberSaveable { mutableStateOf("") }
    var priority by rememberSaveable { mutableIntStateOf(Tasks.MID) }
    fun add() { TasksActions(model, LocalDateTime.now()).addTask(title, priority, day)?.let { host.act(it); title = "" } }
    AnchorCard {
        AnchorTextField(title, { title = it }, "New task", placeholder = "What has to get done?", onDone = { add() })
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AnchorSegments(Tasks.PRIORITIES.mapIndexed { i, label -> i to label }, priority, { priority = it }, Modifier.weight(1f))
            AnchorButton("Add", { add() }, enabled = title.isNotBlank())
        }
    }
}

@Composable
private fun EntryList(model: TasksModel, entries: List<Entry>, day: LocalDate, host: AppHost) {
    var chosen by remember { mutableStateOf<Entry?>(null) }
    if (entries.isEmpty()) { AnchorCard { Small("The list is empty. A task stays for three days and gets more important every day. After that it leaves.") }; return }
    AnchorCard {
        val groups = entries.groupBy { if (it.done) -1 else it.rank }
        for (rank in listOf(Tasks.IMPORTANT, Tasks.HIGH, Tasks.MID, Tasks.LOW, -1)) {
            val rows = groups[rank] ?: continue
            Row(Modifier.padding(top = 8.dp, bottom = 2.dp)) {
                Text(when (rank) { Tasks.IMPORTANT -> "Habits"; -1 -> "Done"; else -> Tasks.PRIORITIES[rank] }, color = if (rank < 0) Muted else rankText(rank), fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(" ${rows.size}", color = Muted, fontSize = 13.sp)
            }
            rows.forEach { EntryRow(model, it, day, host) { chosen = it } }
        }
    }
    chosen?.let { old ->
        val entry = entries.firstOrNull { it.key == old.key } ?: return@let
        val actions = TasksActions(model, LocalDateTime.now())
        AnchorPanel(entry.title, { chosen = null }, when {
            entry.kind == "pick" -> "From ${entry.source}. It is on your list for this day only."
            else -> (entry.thing as? OwnTask)?.let { t -> if (t.lastDay == model.today) "Today is its last day." else "It leaves the list after ${t.lastDay.format(DAY_MONTH)}." }.orEmpty()
        }, buttons = {
            AnchorButton(if (entry.kind == "pick") "Take off the list" else "Delete", { chosen = null; host.act(actions.remove(entry), "Removed: ${entry.title}") }, kind = ButtonKind.Danger)
            AnchorButton("Done", { chosen = null })
        }) {
            Small("Priority")
            Spacer(Modifier.height(6.dp))
            AnchorSegments(Tasks.PRIORITIES.mapIndexed { i, label -> i to label }, entry.rank, { host.act(actions.setPriority(entry, it)) })
        }
    }
}

@Composable
private fun EntryRow(model: TasksModel, entry: Entry, day: LocalDate, host: AppHost, onOpen: () -> Unit) {
    val today = day == model.today
    val habit = entry.habit
    val opens = habit == null && !entry.done
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).then(if (opens) Modifier.clickable(onClickLabel = "Change ${entry.title}", onClick = onOpen) else Modifier), verticalAlignment = Alignment.CenterVertically) {
        RoundTick(entry.done, colorOf(entry), "${if (entry.done) "Finished" else "Finish"} ${entry.title}", Modifier.offset(x = (-10).dp), enabled = today) { host.toggle(model, entry) }
        Column(Modifier.weight(1f).offset(x = (-4).dp).padding(vertical = 5.dp)) {
            Text(entry.title, color = if (entry.done) Muted else Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            val under = listOfNotNull(
                if (habit != null) habit.words(day) else entry.source.ifEmpty { null },
                entry.by?.takeIf { !entry.done }?.let { "by ${it.format(HOUR)}" },
                entry.at?.takeIf { entry.done }?.format(HOUR),
                (entry.thing as? OwnTask)?.takeIf { !entry.done && it.lastDay == day }?.let { "last day" })
            if (under.isNotEmpty()) Small(under.joinToString(", "))
        }
        if (habit != null && habit.mode == HabitMode.LIMIT && today) {
            Text("${habit.count(day)} of ${habit.limitOn(day)}", color = if (habit.count(day) > habit.limitOn(day)) ErrorText else Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.width(6.dp))
            Box(Modifier.size(40.dp).clip(CircleShape).background(Track).clickable(role = Role.Button) { host.act(TasksActions(model, LocalDateTime.now()).logHabit(habit, day, count = habit.count(day) + 1), "One more: ${habit.name}") }
                .semantics { contentDescription = "Count one more ${habit.name}" }, contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Add, null, tint = Ink, modifier = Modifier.size(18.dp)) }
        }
    }
}

@Composable
private fun OtherApps(model: TasksModel, offered: List<OtherItem>, day: LocalDate, host: AppHost) {
    val chosen = remember(model, day) { model.picks.filter { it.day == day }.map { it.app to it.item }.toSet() }
    val all = remember { mutableStateMapOf<String, Boolean>() }
    for ((app, items) in offered.groupBy { it.app }) {
        val free = items.filter { (it.app to it.id) !in chosen && !it.done }
        val planned = free.filter { it.due }
        val shown = if (all[app] == true) free else planned
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(model.others.name(app), Modifier.weight(1f), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold)
            if (planned.isNotEmpty()) Text("Add all ${planned.size}", Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button) { host.act(TasksActions(model, LocalDateTime.now()).addAll(app, day), "${planned.size} added") }
                .padding(horizontal = 8.dp, vertical = 10.dp), color = AccentText, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        }
        if (shown.isEmpty()) Small("Everything for this day is in your list.")
        for ((group, rows) in shown.groupBy { it.group }) {
            if (group.isNotEmpty()) Small(group, Modifier.padding(top = 6.dp, bottom = 2.dp))
            rows.forEach { item ->
                Row(Modifier.fillMaxWidth().padding(vertical = 3.dp).clip(RoundedCornerShape(12.dp)).background(Track).clickable(role = Role.Button, onClickLabel = "Add") { host.act(TasksActions(model, LocalDateTime.now()).addPick(item, day)) }
                    .heightIn(min = 42.dp).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Add, null, tint = Muted, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(item.title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        val more = free.size - planned.size
        if (more > 0) Text(if (all[app] == true) "Show less" else "Show $more more", Modifier.clip(RoundedCornerShape(50)).clickable(role = Role.Button) { all[app] = all[app] != true }.padding(horizontal = 4.dp, vertical = 10.dp),
            color = AccentText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

// ---------- Calendar ----------

private class MonthCell(val done: Int, val all: Int, val own: Int, val habits: Int)

@Composable
private fun CalendarPage(model: TasksModel, host: AppHost) {
    var day by rememberSaveable(stateSaver = com.anchor.app.localDateSaver) { mutableStateOf(model.today) }
    var month by rememberSaveable(stateSaver = com.anchor.app.localDateSaver) { mutableStateOf(model.today.withDayOfMonth(1)) }
    val rows = remember(month) { monthRows(java.time.YearMonth.from(month)) }
    val cells by produceState<Map<LocalDate, MonthCell>>(emptyMap(), model, month) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            rows.flatten().filterNotNull().filter { it <= model.today }.associateWith { d ->
                val done = model.entries(d).filter { it.done && it.habit?.good(d) != false }
                MonthCell(done.size, model.counts(d).second, done.count { it.kind != "habit" }, done.count { it.kind == "habit" })
            }
        }
    }
    @Composable fun grid() = AnchorCard {
        Stepper(month.format(DateTimeFormatter.ofPattern("MMMM yyyy")), true, month.plusMonths(1) <= model.today, { month = month.minusMonths(1) }, { month = month.plusMonths(1) }, "month")
        Row(Modifier.fillMaxWidth()) { listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su").forEach { Text(it, Modifier.weight(1f), color = Muted, fontSize = narrowText(11), textAlign = androidx.compose.ui.text.style.TextAlign.Center, maxLines = 1) } }
        Spacer(Modifier.height(4.dp))
        rows.forEach { week ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                week.forEach { d ->
                    if (d == null) { Spacer(Modifier.weight(1f)); return@forEach }
                    val cell = cells[d]
                    Column(Modifier.weight(1f).padding(vertical = 2.dp).height(54.dp).clip(RoundedCornerShape(10.dp)).border(if (d == day) 2.dp else 1.dp, if (d == day) Ink else Line, RoundedCornerShape(10.dp))
                        .clickable(enabled = d <= model.today) { day = d }.semantics { contentDescription = d.format(longDate) }.padding(5.dp)) {
                        Text("${d.dayOfMonth}", color = if (d > model.today) Disabled else if (d == model.today) AccentText else Ink, fontSize = narrowText(13), fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false)
                        Text(if (cell != null && cell.all > 0) "${cell.done}/${cell.all}" else "", color = Muted, fontSize = narrowText(10), maxLines = 1, softWrap = false)
                        Spacer(Modifier.weight(1f))
                        if (cell != null && cell.all > 0) Row(Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(50)).background(Track)) {
                            if (cell.own > 0) Box(Modifier.fillMaxHeight().weight(cell.own.toFloat()).background(graphColor(2)))
                            if (cell.habits > 0) Box(Modifier.fillMaxHeight().weight(cell.habits.toFloat()).background(graphColor(HABIT)))
                            if (cell.all > cell.done) Spacer(Modifier.weight((cell.all - cell.done).toFloat()))
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            for ((name, color) in listOf("Tasks" to graphColor(2), "Habits" to graphColor(HABIT))) { Box(Modifier.size(9.dp).clip(CircleShape).background(color)); Small(" $name", Modifier.padding(end = 14.dp)) } }
    }
    @Composable fun detail() {
        val history = remember(model, day) { model.history(day) }
        AnchorCard {
            Heading(day.format(DAY_MONTH))
            @Composable fun part(title: String, count: Int, content: @Composable () -> Unit) { if (count > 0) { Text("$title $count", Modifier.padding(top = 12.dp, bottom = 4.dp), color = Muted, fontSize = 13.sp, fontWeight = FontWeight.SemiBold); content() } }
            @Composable fun line(title: String, under: String, color: Color, full: Boolean) = Row(Modifier.padding(vertical = 5.dp)) {
                Box(Modifier.padding(top = 4.dp).size(11.dp).clip(CircleShape).then(if (full) Modifier.background(color) else Modifier.border(2.dp, color, CircleShape)))
                Spacer(Modifier.width(10.dp))
                Column { Text(title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium); if (under.isNotEmpty()) Small(under) }
            }
            part("Done", history.done.size) { history.done.forEach { line(it.title, listOf(it.source, it.at?.format(HOUR).orEmpty()).filter(String::isNotEmpty).joinToString(", "), colorOf(it), true) } }
            part("Created", history.made.size) { history.made.forEach { (title, source, done) ->
                line(title, listOf(source, when { done == null -> ""; done == day -> "done the same day"; else -> "done on ${done.format(DateTimeFormatter.ofPattern("d MMMM"))}" }).filter(String::isNotEmpty).joinToString(", "), Muted, done != null) } }
            part("Ran out", history.gone.size) { history.gone.forEach { line(it, "", Disabled, true) } }
            part("Not done", history.open.size) { history.open.forEach { line(it.title, it.source, Disabled, false) } }
            if (history.done.isEmpty() && history.made.isEmpty() && history.gone.isEmpty() && history.open.isEmpty()) Small("Nothing on this day.", Modifier.padding(top = 8.dp))
        }
    }
    if (host.tablet) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) { Column(Modifier.weight(1.9f)) { grid() }; Column(Modifier.weight(1f)) { detail() } }
    else { grid(); Spacer(Modifier.height(12.dp)); detail() }
}

// ---------- Settings ----------

@Composable
internal fun TimePanel(title: String, text: String?, start: String, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    val first = clockTime(start, "08:00")
    var hour by remember { mutableIntStateOf(first.hour) }
    var minute by remember { mutableIntStateOf(first.minute) }
    AnchorPanel(title, onDismiss, text, buttons = { AnchorButton("Cancel", onDismiss, kind = ButtonKind.Quiet); AnchorButton("Save", { onPick("%02d:%02d".format(hour, minute)) }) }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            NumberWheel(24, hour, "Hour") { hour = it }
            Text(":", Modifier.padding(horizontal = 12.dp), color = Ink, fontSize = 30.sp, fontWeight = FontWeight.Bold)
            NumberWheel(60, minute, "Minute") { minute = it }
        }
    }
}

@Composable
private fun TasksSettings(model: TasksModel, host: AppHost, onDismiss: () -> Unit) {
    val s = model.settings
    var editing by remember { mutableStateOf<String?>(null) }
    fun save(vararg changes: Pair<String, Any?>) = host.act(TasksActions(model).set(*changes))
    AnchorPanel("Tasks settings", onDismiss, buttons = { AnchorButton("Done", onDismiss) }) {
        AnchorPickField("Bedtime", s.bedtime, { editing = "bedtime" })
        Spacer(Modifier.height(10.dp))
        AnchorPickField("Morning", s.wake, { editing = "wake" })
        Spacer(Modifier.height(14.dp))
        Small("My day ends")
        Spacer(Modifier.height(6.dp))
        AnchorSegments(listOf("midnight" to "Midnight", "bedtime" to "Bedtime", "own" to "Own time"), if (s.dayEnd == "midnight" || s.dayEnd == "bedtime") s.dayEnd else "own", { if (it == "own") editing = "day_end" else save("day_end" to it) })
        if (s.dayEnd != "midnight" && s.dayEnd != "bedtime") { Spacer(Modifier.height(8.dp)); AnchorPickField("The day ends at", s.dayEnd, { editing = "day_end" }) }
        Small("What you tick before the day ends still counts for it.", Modifier.padding(top = 6.dp))
        val apps = model.others.apps.values.filter { model.book.has(it.app) }
        if (apps.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            Small("Join each new day by themselves")
            apps.forEach { app ->
                val on = app.app in s.auto
                fun toggle() { save("auto" to JSONArray(if (on) s.auto - app.app else s.auto + app.app)); if (!on) host.act(TasksActions(model, LocalDateTime.now()).addAll(app.app, model.today)) }
                Row(Modifier.fillMaxWidth().clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) { AnchorCheckBox(on, { toggle() }, app.name); Spacer(Modifier.width(6.dp)); Text(app.name, color = Ink, fontSize = 15.sp) }
            }
        }
    }
    editing?.let { name ->
        TimePanel(when (name) { "bedtime" -> "Bedtime"; "wake" -> "Morning"; else -> "My day ends at" }, if (name == "day_end") "Choose a time in the night. Noon or later counts as midnight." else null,
            when (name) { "bedtime" -> s.bedtime; "wake" -> s.wake; else -> s.dayEnd.takeIf { ':' in it } ?: "02:00" }, { editing = null }) { save(name to it); editing = null }
    }
}
