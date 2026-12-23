package com.anchor.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.TaskAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.time.DayOfWeek
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.runtime.AncDefinitionLoader
import com.anchor.app.runtime.AncPackageWidget

internal object TaskRules {
    private val dayFormat = DateTimeFormatter.ISO_LOCAL_DATE
    fun today(): String = LocalDate.now().format(dayFormat)
    fun cleanTitle(value: String): String = value.trim().replace(Regex("\\s+"), " ")
    fun openTasks(tasks: List<TaskItem>, day: String = today()) = tasks.filter { it.status != "done" }
        .sortedWith(compareBy<TaskItem> { if (!it.due.isNullOrBlank() && it.due < day) 0 else 1 }
            .thenBy { it.due ?: "9999-12-31" }.thenByDescending { it.priority }.thenBy { it.id })
    fun openToday(tasks: List<TaskItem>, day: String = today()) = openTasks(tasks, day)
        .filter { it.due.isNullOrBlank() || it.due <= day }
    fun overdue(tasks: List<TaskItem>, day: String = today()) =
        tasks.count { it.status != "done" && !it.due.isNullOrBlank() && it.due < day }
    fun completed(tasks: List<TaskItem>, day: String) =
        tasks.filter { it.status == "done" && it.finishedAt?.take(10) == day }
            .sortedBy { it.finishedAt ?: "" }
    fun due(tasks: List<TaskItem>, day: String) = tasks.filter { it.due == day }
    fun score(tasks: List<TaskItem>, day: String): Double? {
        val due = due(tasks, day)
        if (due.isEmpty()) return null
        return 100.0 * due.count { it.status == "done" } / due.size
    }
    fun weekStart(day: LocalDate = LocalDate.now()) = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
    fun weekDays(start: LocalDate) = (0..6).map { start.plusDays(it.toLong()) }
}

@Composable
internal fun TasksWeekGraph(
    tasks: List<TaskItem>, start: LocalDate, selected: LocalDate, onSelect: (LocalDate) -> Unit
) {
    val days = TaskRules.weekDays(start)
    val counts = days.map { TaskRules.completed(tasks, it.toString()).size }
    val peak = (counts.maxOrNull() ?: 0).coerceAtLeast(1)
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.Bottom) {
        days.forEachIndexed { index, day ->
            Column(Modifier.weight(1f).clickable { onSelect(day) }, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(counts[index].toString(), fontSize = 9.sp,
                    color = if (day == selected) Ink else Muted)
                Spacer(Modifier.height(5.dp))
                Box(Modifier.fillMaxWidth().height(88.dp), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth(.72f).height((counts[index].toFloat() / peak * 78f).coerceAtLeast(3f).dp)
                        .clip(RoundedCornerShape(topStart = 8.dp, topEnd = 8.dp))
                        .background(if (day == selected) Accent else if (counts[index] > 0) Color(0xFFC4C9D1) else Line))
                }
                Spacer(Modifier.height(5.dp))
                Text(day.format(DateTimeFormatter.ofPattern("EEE d")), fontSize = 9.sp,
                    color = if (day == selected) Ink else Muted, textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
internal fun TasksTodayWidget(
    tasks: List<TaskItem>, onOpen: () -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier
) {
    CoreWidgetTile("Tasks today", "Tasks", onRemove, modifier) {
        val today = TaskRules.today()
        val open = TaskRules.openToday(tasks).size
        val done = TaskRules.completed(tasks, today).size
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WidgetMetric("Open today", open.toString(), Modifier.weight(1f))
            WidgetMetric("Completed", done.toString(), Modifier.weight(1f))
        }
        Text("${TaskRules.weekDays(TaskRules.weekStart()).sumOf { TaskRules.completed(tasks, it.toString()).size }} completed this week",
            fontSize = 10.sp, color = Muted)
        Spacer(Modifier.weight(1f))
        TextButton(onClick = onOpen, contentPadding = PaddingValues(0.dp)) { Text("Open Tasks", fontSize = 11.sp) }
    }
}

@Composable
internal fun OpenTasksWidget(
    tasks: List<TaskItem>, onComplete: (String) -> Unit, onRemove: () -> Unit, modifier: Modifier = Modifier
) {
    CoreWidgetTile("Open tasks", "Tasks", onRemove, modifier) {
        val open = TaskRules.openTasks(tasks)
        Text("${open.size} open", fontSize = 10.sp, color = Muted)
        Column(Modifier.weight(1f).fillMaxWidth()) {
            open.take(5).forEach { task ->
                Row(Modifier.fillMaxWidth().clickable { onComplete(task.id) }.padding(vertical = 3.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = false, onCheckedChange = { onComplete(task.id) },
                        modifier = Modifier.size(25.dp))
                    Text(task.title, fontSize = 10.sp, maxLines = 1, modifier = Modifier.weight(1f))
                }
            }
            if (open.isEmpty()) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text("All done. No open tasks.", color = Muted, fontSize = 10.sp)
            }
        }
    }
}

@Composable
internal fun ProductivityWidget(
    tasks: List<TaskItem>, gauge: Boolean, onOpen: () -> Unit, onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    CoreWidgetTile(if (gauge) "Productivity score" else "Productivity", "ANCHOR", onRemove, modifier) {
        val days = (6 downTo 0).map { LocalDate.now().minusDays(it.toLong()) }
        val reader = remember(tasks) { RecordReader { tasks } }
        val scores by produceState<Map<String, Double?>>(initialValue = emptyMap(), tasks) {
            val result = mutableMapOf<String, Double?>()
            for (day in days) result[day.toString()] = NativeAppRegistry.score(day, reader)
            value = result
        }
        val score = scores[LocalDate.now().toString()]
        if (gauge) {
            Box(Modifier.fillMaxWidth().weight(1f).clickable { onOpen() }, contentAlignment = Alignment.Center) {
                Text("${"%.1f".format(java.util.Locale.US, score ?: 0.0)}%", fontSize = 25.sp, fontWeight = FontWeight.Bold)
            }
        } else {
            Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
                days.forEach { day ->
                    val value = scores[day.toString()]
                    Column(Modifier.weight(1f).clickable { onOpen() }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                            Box(Modifier.fillMaxWidth(.65f).height(((value ?: 0.0) * .75).toInt().coerceAtLeast(if (value == null) 0 else 3).dp)
                                .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                                .background(if (value == null) Line else Accent))
                        }
                        Text(day.dayOfWeek.name.take(1), fontSize = 9.sp, color = Muted)
                    }
                }
            }
        }
        Text(if (score == null) "No productivity data today" else "Today's score", fontSize = 10.sp, color = Muted)
    }
}

@Composable
internal fun CoreWidgetTile(
    title: String, appName: String, onRemove: () -> Unit, modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier.height(210.dp), shape = RoundedCornerShape(18.dp), color = CardBg,
        border = androidx.compose.foundation.BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxSize().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), maxLines = 1)
                IconButton(onClick = onRemove, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Rounded.Close, "Remove widget", tint = Muted, modifier = Modifier.size(15.dp))
                }
            }
            Text(appName, color = Muted, fontSize = 10.sp)
            Spacer(Modifier.height(7.dp))
            content()
        }
    }
}

@Composable
internal fun WidgetMetric(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(value, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Text(label, fontSize = 9.sp, color = Muted, maxLines = 2)
    }
}


private data class PackageWidgetInfo(
    val placement: String,
    val appId: String,
    val appVersion: String,
    val widgetId: String,
    val title: String,
    val description: String,
    val native: Boolean = false
)

@Composable
internal fun WidgetArea(
    surface: String, db: TaskDatabase, tasks: List<TaskItem>, apps: List<InstalledApp>, tablet: Boolean,
    onOpenTasks: () -> Unit, onTaskComplete: (String) -> Unit, onOpenProductivity: () -> Unit
) {
    val context = LocalContext.current
    val dao = remember { AnchorDatabase.get(context).dao() }
    val scope = rememberCoroutineScope()
    val packageWidgets = remember(apps, surface) {
        val native = apps.flatMap { app ->
            NativeAppRegistry.widgets(app.id).filter { it.surface == surface }.map { widget ->
                PackageWidgetInfo(
                    placement = "${app.id}::${widget.id}",
                    appId = app.id,
                    appVersion = app.version,
                    widgetId = widget.id,
                    title = widget.title,
                    description = widget.description,
                    native = true
                )
            }
        }
        val declarative = apps.filter { it.androidSupport && !NativeAppRegistry.isNativeApp(it.id) }.flatMap { app ->
            runCatching { AncDefinitionLoader.load(context, app.id, app.version).widgets }
                .getOrDefault(emptyList())
                .mapNotNull { widget ->
                    val widgetId = widget.optString("id", widget.optString("widget_id"))
                    val widgetSurface = widget.optString("surface")
                    if (widgetId.isBlank() || widgetSurface != surface) null else PackageWidgetInfo(
                        placement = "${app.id}::$widgetId",
                        appId = app.id,
                        appVersion = app.version,
                        widgetId = widgetId,
                        title = widget.optString("title", widgetId),
                        description = widget.optString("description", "")
                    )
                }
        }
        native + declarative
    }
    val allowed = remember(packageWidgets) { packageWidgets.map { it.placement }.toSet() }
    val defaultPlacements = if (surface == "dashboard") listOf("task-tracker::today")
        else listOf("task-tracker::open-tasks")
    val storedPlacements by remember(surface) {
        db.observeWidgetLayout(surface)
    }.collectAsState(initial = defaultPlacements)
    val placed = storedPlacements.filter { it in allowed }
    var gallery by remember(surface) { mutableStateOf(false) }
    fun changePlacement(placement: String, add: Boolean) {
        val split = placement.split("::", limit = 2)
        if (split.size == 2) scope.launch {
            db.changeWidgetPlacement(surface, split[0], split[1], add)
        }
    }
    val available = packageWidgets
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        run {
            val cells = placed + "__add__"
            cells.chunked(4).forEach { row ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { placement ->
                        Box(Modifier.weight(1f)) {
                            if (placement == "__add__") {
                                Surface(
                                    modifier = Modifier.fillMaxWidth().height(210.dp).clickable { gallery = true },
                                    shape = RoundedCornerShape(18.dp), color = CardBg,
                                    border = androidx.compose.foundation.BorderStroke(1.dp, Muted.copy(alpha = .55f))
                                ) {
                                    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.Center) {
                                        Icon(Icons.Rounded.Add, null, tint = Muted, modifier = Modifier.size(27.dp))
                                        Text("Add widgets", fontSize = 12.sp, color = Muted, fontWeight = FontWeight.Medium)
                                    }
                                }
                            } else {
                                val item = available.firstOrNull { it.placement == placement }
                                if (item != null) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 190.dp),
                                        shape = RoundedCornerShape(18.dp), color = CardBg
                                    ) {
                                        Column {
                                            Row(Modifier.fillMaxWidth().padding(start = 10.dp, end = 4.dp, top = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically) {
                                                Text(item.title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                                                    modifier = Modifier.weight(1f), maxLines = 1)
                                                IconButton(onClick = { changePlacement(placement, false) }, modifier = Modifier.size(28.dp)) {
                                                    Icon(Icons.Rounded.Close, "Remove widget", tint = Muted, modifier = Modifier.size(15.dp))
                                                }
                                            }
                                            if (item.native) {
                                                when (item.widgetId) {
                                                    "today" -> TasksTodayWidget(
                                                        tasks, onOpenTasks,
                                                        onRemove = { changePlacement(placement, false) }
                                                    )
                                                    "open-tasks" -> OpenTasksWidget(
                                                        tasks, onTaskComplete,
                                                        onRemove = { changePlacement(placement, false) }
                                                    )
                                                }
                                            } else {
                                                AncPackageWidget(context, item.appId, item.appVersion, item.widgetId, dao)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                    repeat(4 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
    if (gallery) {
        androidx.compose.ui.window.Dialog(onDismissRequest = { gallery = false },
            properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
            Surface(Modifier.fillMaxWidth(if (tablet) .7f else .94f),
                shape = RoundedCornerShape(20.dp), color = CardBg) {
                Column(Modifier.padding(20.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Widget gallery", fontSize = 20.sp, fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f))
                        IconButton(onClick = { gallery = false }) { Icon(Icons.Rounded.Close, "Close") }
                    }
                    if (available.isEmpty()) {
                        Text("No package widgets are available for this page yet.", color = Muted,
                            modifier = Modifier.padding(vertical = 18.dp))
                    }
                    available.forEach { item ->
                        val isAdded = item.placement in placed
                        Row(Modifier.fillMaxWidth().padding(vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(item.title, fontWeight = FontWeight.SemiBold)
                                Text(item.description.ifBlank { item.appId }, color = Muted, fontSize = 11.sp)
                            }
                            TextButton(onClick = {
                                changePlacement(item.placement, !isAdded)
                            }) {
                                Text(if (isAdded) "Remove" else "Add",
                                    color = if (isAdded) Red else Accent)
                            }
                        }
                        HorizontalDivider(color = Line)
                    }
                    TextButton(onClick = { gallery = false }, modifier = Modifier.align(Alignment.End)) {
                        Text("Done")
                    }
                }
            }
        }
    }
}
