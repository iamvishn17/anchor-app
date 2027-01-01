package com.anchor.app.tasks

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.AppHost
import com.anchor.app.rules.*
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONArray

@Composable
internal fun HabitsPage(model: TasksModel, host: AppHost) {
    var form by remember { mutableStateOf<Habit?>(null) }
    var fresh by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<Habit?>(null) }
    val today = model.today
    val due = model.habits.filter { it.dueOn(today) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Small(if (due.isEmpty()) "No habit today" else "${due.count { it.ticked(today) }} of ${due.size} done today", Modifier.weight(1f))
        AnchorButton("New habit", { fresh = true })
    }
    Spacer(Modifier.height(12.dp))
    if (model.habits.isEmpty()) AnchorCard { Heading("No habits yet"); Small("Build something slowly, or leave something slowly. The plan grows week by week out of how well it goes, and habits join your day by themselves.", Modifier.padding(top = 4.dp)) }
    val cards = model.habits.map<Habit, @Composable () -> Unit> { habit -> { HabitCard(model, habit, host, { form = habit }, { deleting = habit }) } }
    val columns = if (host.tablet) 3 else 1
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(columns) { column -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { cards.filterIndexed { i, _ -> i % columns == column }.forEach { it() } } }
    }
    if (fresh || form != null) HabitForm(model, form, host) { fresh = false; form = null }
    deleting?.let { habit -> AnchorPanel("Delete ${habit.title}?", { deleting = null }, "All its days are deleted too. To keep them, choose End habit instead.", buttons = {
        AnchorButton("Cancel", { deleting = null }, kind = ButtonKind.Quiet)
        AnchorButton("Delete", { deleting = null; host.act(TasksActions(model).deleteHabit(habit), "Deleted: ${habit.title}") }, kind = ButtonKind.Danger) }) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HabitCard(model: TasksModel, habit: Habit, host: AppHost, onEdit: () -> Unit, onDelete: () -> Unit) {
    val today = model.today
    val color = habitColor(habit)
    val week = habit.now(today)
    var menu by remember { mutableStateOf(false) }
    fun actions() = TasksActions(model, LocalDateTime.now())
    AnchorCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Heading(habit.title)
                Small((if (habit.ended != null) "Ended. " else "") + "${habit.mode.label}: ${habit.words(today)}" + if (habit.category.isNotEmpty()) " · ${habit.category}" else "")
            }
            val streak = habit.streak(today)
            if (streak > 1) Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.LocalFireDepartment, "In a row", tint = color, modifier = Modifier.size(17.dp)); Text(" $streak", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Bold) }
            Box {
                IconButton(onClick = { menu = true }, modifier = Modifier.offset(x = 10.dp, y = (-10).dp)) { Icon(Icons.Rounded.MoreVert, "Options for ${habit.title}", tint = Muted) }
                AnchorMenu(menu, { menu = false }, listOf(
                    AnchorMenuItem("Change", onClick = onEdit),
                    if (habit.ended == null) AnchorMenuItem("End habit") { host.act(actions().changeHabit(habit, "ended" to today.toString()), "Ended: ${habit.title}") }
                    else AnchorMenuItem("Go on with it") { host.act(actions().changeHabit(habit, "ended" to null)) },
                    AnchorMenuItem("Delete", danger = true, onClick = onDelete)))
            }
        }
        if (habit.ladder.size > 1) {
            Row(Modifier.fillMaxWidth().height(46.dp).semantics { contentDescription = "Step ${week.step + 1} of ${habit.ladder.size}" }, horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.Bottom) {
                val most = if (habit.mode == HabitMode.LIMIT) habit.ladder.first().toFloat() else 7f
                habit.ladder.forEachIndexed { i, limit ->
                    val high = when (habit.mode) { HabitMode.LIMIT -> limit / most; HabitMode.FREE -> 1f - Habit.HEIGHTS[i] / 7.6f; else -> Habit.HEIGHTS[i] / most }
                    Box(Modifier.weight(1f).fillMaxHeight(high.coerceIn(.06f, 1f)).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(if (i == week.step) color else if (i < week.step) color.copy(alpha = .45f) else Track))
                }
            }
            Spacer(Modifier.height(10.dp))
        } else Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth()) {
            week.days.forEach { day ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(day.dayOfWeek.name.take(1), color = if (day == today) Ink else Muted, fontSize = narrowText(11), fontWeight = if (day == today) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
                    Spacer(Modifier.height(4.dp))
                    val planned = habit.dueOn(day)
                    val good = habit.good(day)
                    if (!planned && !good) Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) { Box(Modifier.size(4.dp).clip(CircleShape).background(Disabled)) }
                    else Box(Modifier.size(24.dp).clip(CircleShape).background(if (good) color else Color.Transparent).border(2.dp, if (good || day >= today) color else Disabled, CircleShape), contentAlignment = Alignment.Center) {
                        if (good) Icon(Icons.Rounded.Check, null, tint = OnColor, modifier = Modifier.size(15.dp)) }
                }
            }
        }
        if (habit.ended != null) return@AnchorCard
        val next = habit.nextWords(today)
        if (next.isNotEmpty()) Small(next, Modifier.padding(top = 10.dp))
        Spacer(Modifier.height(10.dp))
        val done = habit.logs[today]?.yes("done") == true
        if (!habit.dueOn(today)) Small(if (habit.start > today) "Starts on ${habit.start.format(DAY_MONTH)}." else "Today is a quiet day.")
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (habit.mode == HabitMode.LIMIT) AnchorButton("Count one (${habit.count(today)} of ${habit.limitOn(today)})", { host.act(actions().logHabit(habit, today, count = habit.count(today) + 1), "One more: ${habit.name}") }, kind = ButtonKind.Secondary)
            if (habit.mode == HabitMode.LIMIT && habit.count(today) > habit.limitOn(today)) Small("Over the limit today. Tomorrow is a new day.", Modifier.align(Alignment.CenterVertically))
            else if (done) AnchorButton("Take back", { host.act(actions().logHabit(habit, today, done = false)) }, kind = ButtonKind.Secondary)
            else AnchorButton(when (habit.mode) { HabitMode.LIMIT -> "Day is over, I stayed within it"; HabitMode.FREE -> "I stayed free today"; else -> "Done today" }, { host.act(actions().logHabit(habit, today, done = true), "Done: ${habit.title}") })
        }
    }
}

private fun explain(mode: HabitMode) = when (mode) {
    HabitMode.GROW -> "Starts with 2 random days a week and grows until it is every day. A good week goes a step further, a weak one repeats."
    HabitMode.DAILY -> "Every day from the start."
    HabitMode.DAYS -> "Always on the same weekdays."
    HabitMode.FREE -> "To leave something: days without it, slowly more of them."
    HabitMode.LIMIT -> "To leave something: a daily limit that sinks step by step to zero."
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HabitForm(model: TasksModel, habit: Habit?, host: AppHost, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(habit?.name.orEmpty()) }
    var mode by remember { mutableStateOf(habit?.mode ?: HabitMode.GROW) }
    var category by remember { mutableStateOf(habit?.category ?: "Health") }
    var days by remember { mutableStateOf(habit?.weekdays ?: listOf(0, 2, 4)) }
    var amount by remember { mutableStateOf((habit?.amount ?: 5).toString()) }
    var unit by remember { mutableStateOf(habit?.unit.orEmpty()) }
    val number = amount.toIntOrNull()?.takeIf { it in 1..999 }
    val ready = name.isNotBlank() && (mode != HabitMode.DAYS || days.isNotEmpty()) && (mode != HabitMode.LIMIT || number != null)
    AnchorPanel(if (habit == null) "New habit" else "Change habit", onDismiss, buttons = {
        AnchorButton("Cancel", onDismiss, kind = ButtonKind.Quiet)
        AnchorButton("Save", {
            val actions = TasksActions(model, LocalDateTime.now())
            host.act(if (habit == null) actions.addHabit(name, mode, category, if (mode == HabitMode.DAYS) days.sorted() else emptyList(), number ?: 5, unit)
                else actions.changeHabit(habit, "name" to Tasks.clean(name), "category" to category, "weekdays" to JSONArray(if (mode == HabitMode.DAYS) days.sorted() else emptyList<Int>()), "unit" to Tasks.clean(unit)))
            onDismiss()
        }, enabled = ready)
    }) {
        AnchorTextField(name, { name = it }, "Name", placeholder = if (mode.leave) "Sugar" else "Read before sleeping")
        Spacer(Modifier.height(12.dp))
        if (habit == null) {
            Small("How")
            Spacer(Modifier.height(6.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { HabitMode.entries.forEach { Pill(it.label, it == mode, { mode = it }) } }
        }
        Small(explain(mode), Modifier.padding(top = 6.dp))
        if (mode == HabitMode.DAYS) { Spacer(Modifier.height(12.dp)); Weekdays(days) { days = it } }
        if (mode == HabitMode.LIMIT) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (habit == null) AnchorTextField(amount, { amount = it.filter(Char::isDigit).take(3) }, "A day now", Modifier.weight(1f), keyboardType = KeyboardType.Number)
                AnchorTextField(unit, { unit = it }, "Of what", Modifier.weight(1f), placeholder = "cups")
            }
        }
        Spacer(Modifier.height(12.dp))
        Small("Counts for")
        Spacer(Modifier.height(6.dp))
        val names = (host.hub.balance.collectAsState().value?.balance?.rules?.versions?.last()?.categories?.map { it.name } ?: Tasks.CATEGORIES).let { if (category.isNotEmpty() && category !in it) it + category else it }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) { (names + "").forEach { Pill(it.ifEmpty { "Nothing" }, it == category, { category = it }) } }
    }
}

@Composable
internal fun Weekdays(days: List<Int>, onChange: (List<Int>) -> Unit) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su").forEachIndexed { i, label ->
            val on = i in days
            Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Ink else Track).toggleable(on) { onChange(if (on) days - i else days + i) }.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                Text(label, color = if (on) OnInk else Muted, fontSize = narrowText(13), fontWeight = FontWeight.SemiBold, maxLines = 1) }
        }
    }
}
