package com.anchor.app

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

private val localDateSaver = androidx.compose.runtime.saveable.Saver<java.time.LocalDate, String>(
    save = { it.toString() },
    restore = { java.time.LocalDate.parse(it) }
)

@Composable
internal fun TasksScreen(db: TaskDatabase, revision: Int, tablet: Boolean, onChanged: () -> Unit, onBack: () -> Unit) {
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

