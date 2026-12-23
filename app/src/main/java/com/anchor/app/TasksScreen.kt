package com.anchor.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.launch

private val priorities = listOf("Low", "Normal", "High")

@Composable
private fun TasksWeekGraph(tasks: List<TaskItem>, start: LocalDate, selected: LocalDate, onSelect: (LocalDate) -> Unit) {
    val days = TaskRules.weekDays(start)
    val counts = days.map { TaskRules.completed(tasks, it.toString()).size }
    val peak = (counts.maxOrNull() ?: 0).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        days.forEachIndexed { index, day ->
            val chosen = day == selected
            Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp)).clickable { onSelect(day) },
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text(counts[index].toString(), fontSize = 12.sp, color = if (chosen) Ink else Muted, maxLines = 1)
                Spacer(Modifier.height(4.dp))
                Box(Modifier.fillMaxWidth().height(84.dp), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth(.78f).height((counts[index].toFloat() / peak * 82f).coerceAtLeast(3f).dp)
                        .clip(RoundedCornerShape(topStart = 6.dp, topEnd = 6.dp))
                        .background(if (chosen) Accent else if (counts[index] > 0) BarFilled else BarEmpty))
                }
                Spacer(Modifier.height(4.dp))
                Text(day.dayOfWeek.name.take(1), fontSize = narrowText(11), color = if (chosen) Ink else Muted, maxLines = 1)
                Text(day.dayOfMonth.toString(), fontSize = narrowText(11), color = if (chosen) Ink else Muted, maxLines = 1, softWrap = false)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TasksScreen(db: TaskDatabase, revision: Int, tablet: Boolean, onChanged: () -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var due by rememberSaveable { mutableStateOf("") }
    var priority by rememberSaveable { mutableIntStateOf(1) }
    var filter by rememberSaveable { mutableStateOf("Open") }
    var validation by remember { mutableStateOf<String?>(null) }
    var tasks by remember { mutableStateOf<List<TaskItem>>(emptyList()) }
    var windowStart by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(TaskRules.weekStart()) }
    var selectedDay by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(LocalDate.now()) }
    var showWeek by rememberSaveable { mutableStateOf(false) }
    var showDue by rememberSaveable { mutableStateOf(false) }
    var deleteTarget by remember { mutableStateOf<TaskItem?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) { tasks = db.all() }
    val today = TaskRules.today()
    fun add() {
        scope.launch {
            try {
                db.add(title, due, priority)
                title = ""; due = ""; validation = null
                tasks = db.all()
                onChanged()
            } catch (e: Exception) { validation = e.message ?: "The task could not be added." }
        }
    }
    PageFrame(tablet) {
        AnchorCard {
            AnchorTextField(title, { title = it; validation = null }, "New task", placeholder = "What needs doing?", onDone = { add() })
            Spacer(Modifier.height(10.dp))
            AnchorPickField("Due", due.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it).format(shortDate) } ?: "No date", { showDue = true })
            Spacer(Modifier.height(10.dp))
            Text("Priority", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            Spacer(Modifier.height(5.dp))
            AnchorSegments(priorities.mapIndexed { index, label -> index to label }, priority, { priority = it })
            validation?.let { Spacer(Modifier.height(8.dp)); Text(it, color = ErrorText, fontSize = 13.sp) }
            Spacer(Modifier.height(12.dp))
            AnchorButton("Add task", { add() }, Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            MiniMetric("Open", tasks.count { it.status != "done" }, Modifier.weight(1f).fillMaxHeight())
            MiniMetric("Overdue", TaskRules.overdue(tasks), Modifier.weight(1f).fillMaxHeight())
            MiniMetric("Done", tasks.count { it.status == "done" }, Modifier.weight(1f).fillMaxHeight())
        }
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            AnchorSegments(listOf("Open" to "Open", "Done" to "Done", "All" to "All"), filter, { filter = it })
            Spacer(Modifier.height(6.dp))
            val shown = tasks.filter { filter == "All" || (filter == "Open") == (it.status != "done") }
                .sortedWith(compareBy<TaskItem> { if (it.status == "done") 1 else 0 }.thenBy { it.due ?: "9999-12-31" }.thenByDescending { it.priority })
            if (shown.isEmpty()) Text(if (filter == "Open") "No open tasks." else "Nothing here yet.", color = Muted, fontSize = 14.sp,
                modifier = Modifier.padding(vertical = 20.dp))
            shown.forEachIndexed { index, task ->
                if (index > 0) HorizontalDivider(color = Line)
                val late = task.due != null && task.due < today && task.status != "done"
                Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(task.title, color = if (task.status == "done") Muted else Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        val state = when (task.status) { "todo" -> "To do"; "doing" -> "In progress"; else -> "Done" }
                        val date = task.due?.let { runCatching { LocalDate.parse(it).format(DateTimeFormatter.ofPattern("d MMM")) }.getOrDefault(it) }
                        Text(listOfNotNull(state, priorities[task.priority.coerceIn(0, 2)], date?.let { if (late) "Overdue $it" else "Due $it" })
                            .joinToString(" · "), color = if (late) ErrorText else Muted, fontSize = 12.sp)
                    }
                    AnchorButton(when (task.status) { "todo" -> "Start"; "doing" -> "Finish"; else -> "Reopen" },
                        { scope.launch { db.advance(task.id, task.status); tasks = db.all(); onChanged() } }, kind = ButtonKind.Secondary)
                    IconButton(onClick = { deleteTarget = task }) { Icon(Icons.Rounded.DeleteOutline, "Delete ${task.title}", tint = Muted) }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.Center) {
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text("Completed", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    val short = DateTimeFormatter.ofPattern("d MMM")
                    Text("${windowStart.format(short)} – ${windowStart.plusDays(6).format(short)}", color = Muted, fontSize = 12.sp)
                }
                Row {
                    if (windowStart != TaskRules.weekStart()) AnchorButton("This week",
                        { windowStart = TaskRules.weekStart(); selectedDay = LocalDate.now() }, kind = ButtonKind.Quiet)
                    AnchorButton("Change", { showWeek = true }, kind = ButtonKind.Secondary)
                }
            }
            Spacer(Modifier.height(10.dp))
            TasksWeekGraph(tasks, windowStart, selectedDay) { selectedDay = it }
            Spacer(Modifier.height(14.dp))
            Text(selectedDay.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            val completed = TaskRules.completed(tasks, selectedDay.toString())
            if (completed.isEmpty()) Text("No tasks completed on this day.", color = Muted, fontSize = 13.sp)
            completed.forEach { task ->
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = Green, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(9.dp))
                    Text(task.title, Modifier.weight(1f), color = Ink, fontSize = 13.sp)
                    Text(task.finishedAt?.drop(11)?.take(5).orEmpty(), color = Muted, fontSize = 12.sp)
                }
            }
        }
    }
    if (showDue) AnchorDatePanel("Due date", due.takeIf { it.isNotBlank() }?.let { LocalDate.parse(it) }, { showDue = false },
        { due = it?.toString().orEmpty(); showDue = false }, clearLabel = "No date")
    if (showWeek) AnchorDatePanel("Choose the first day", windowStart, { showWeek = false }, { picked ->
        picked?.let {
            windowStart = it
            if (selectedDay < it || selectedDay > it.plusDays(6)) selectedDay = it
        }
        showWeek = false
    }, text = "The graph shows this day and the six days after it.", week = true, pickLabel = "Show these days")
    deleteTarget?.let { task ->
        AnchorPanel("Delete this task?", { deleteTarget = null }, "“${task.title}” is deleted from all your devices.", buttons = {
            AnchorButton("Cancel", { deleteTarget = null }, kind = ButtonKind.Quiet)
            AnchorButton("Delete", { scope.launch { db.delete(task.id); deleteTarget = null; tasks = db.all(); onChanged() } }, kind = ButtonKind.Danger)
        })
    }
}

@Composable
private fun MiniMetric(label: String, value: Int, modifier: Modifier) {
    androidx.compose.material3.Surface(modifier, shape = RoundedCornerShape(18.dp), color = CardBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
            Text(value.toString(), color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(label, color = Muted, fontSize = 12.sp)
        }
    }
}
