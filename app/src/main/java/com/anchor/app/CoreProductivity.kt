package com.anchor.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.runtime.AncDefinitionLoader
import com.anchor.app.runtime.AncPackageWidget
import com.anchor.app.ui.components.*
import kotlinx.coroutines.launch

internal const val TILE_HEIGHT = 210

/** Every tile on every page: the same height, and content that scrolls inside it. */
@Composable
internal fun TileFrame(
    title: String, subtitle: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier.height(TILE_HEIGHT.dp), shape = RoundedCornerShape(18.dp), color = CardBg, border = BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxSize().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onRemove != null) IconButton(onClick = onRemove, modifier = Modifier.offset(x = 8.dp, y = (-6).dp).size(36.dp)) {
                    Icon(Icons.Rounded.Close, "Remove $title", tint = Muted, modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            if (scroll) Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), content = content)
            else Column(Modifier.fillMaxWidth().weight(1f), content = content)
        }
    }
}

@Composable
private fun TasksTodayContent(tasks: List<TaskItem>) {
    val today = TaskRules.today()
    @Composable fun line(label: String, value: Int) {
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, Modifier.weight(1f), color = Muted, fontSize = 13.sp)
            Text(value.toString(), color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
    }
    line("Open today", TaskRules.openToday(tasks).size)
    line("Done today", TaskRules.completed(tasks, today).size)
    line("This week", TaskRules.weekDays(TaskRules.weekStart()).sumOf { TaskRules.completed(tasks, it.toString()).size })
}

@Composable
private fun OpenTasksContent(tasks: List<TaskItem>, onComplete: (String) -> Unit) {
    val open = TaskRules.openTasks(tasks)
    if (open.isEmpty()) Text("All done. No open tasks.", color = Muted, fontSize = 13.sp)
    open.take(30).forEach { task ->
        Row(Modifier.fillMaxWidth().clickable { onComplete(task.id) }, verticalAlignment = Alignment.CenterVertically) {
            AnchorCheckBox(false, { onComplete(task.id) }, "Finish ${task.title}", Modifier.offset(x = (-9).dp))
            Text(task.title, Modifier.weight(1f).offset(x = (-6).dp), color = Ink, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

private data class PackageWidgetInfo(
    val app: InstalledApp, val widgetId: String, val title: String, val description: String, val native: Boolean
) { val placement: String get() = "${app.id}::$widgetId" }

@Composable
internal fun WidgetArea(
    surface: String, db: TaskDatabase, tasks: List<TaskItem>, apps: List<InstalledApp>, columns: Int, gap: Int,
    onOpenApp: (String) -> Unit, onTaskComplete: (String) -> Unit
) {
    val context = LocalContext.current
    val dao = remember { AnchorDatabase.get(context).dao() }
    val scope = rememberCoroutineScope()
    val available = remember(apps, surface) {
        apps.flatMap { app ->
            if (NativeAppRegistry.isNativeApp(app.id)) NativeAppRegistry.widgets(app.id).filter { it.surface == surface }
                .map { PackageWidgetInfo(app, it.id, it.title, it.description, true) }
            else if (!app.androidSupport) emptyList()
            else runCatching { AncDefinitionLoader.load(context, app.id, app.version).widgets }.getOrDefault(emptyList())
                .mapNotNull { widget ->
                    val id = widget.optString("id", widget.optString("widget_id"))
                    if (id.isBlank() || widget.optString("surface") != surface) null
                    else PackageWidgetInfo(app, id, widget.optString("title", id), widget.optString("description"), false)
                }
        }
    }
    val stored by remember(surface) { db.observeWidgetLayout(surface) }.collectAsState(initial = null)
    val placed = stored.orEmpty().mapNotNull { place -> available.firstOrNull { it.placement == place } }
    var gallery by remember(surface) { mutableStateOf(false) }
    fun change(item: PackageWidgetInfo, add: Boolean) {
        scope.launch { db.changeWidgetPlacement(surface, item.app.id, item.widgetId, add) }
    }
    if (stored == null) return
    Column(verticalArrangement = Arrangement.spacedBy(gap.dp)) {
        (placed + null).chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
                row.forEach { item ->
                    if (item == null) AddWidgetTile(Modifier.weight(1f)) { gallery = true }
                    else TileFrame(item.title, item.app.name, Modifier.weight(1f),
                        onClick = { onOpenApp(item.app.id) }, onRemove = { change(item, false) }) {
                        when {
                            !item.native -> AncPackageWidget(context, item.app.id, item.app.version, item.widgetId, dao)
                            item.widgetId == "today" -> TasksTodayContent(tasks)
                            item.widgetId == "open-tasks" -> OpenTasksContent(tasks, onTaskComplete)
                        }
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    if (gallery) AnchorPanel("Widgets", { gallery = false }, buttons = { AnchorButton("Done", { gallery = false }) }) {
        if (available.isEmpty()) Text("None of your apps has a widget for this page.", color = Muted, fontSize = 14.sp)
        available.groupBy { it.app.id }.values.forEach { group ->
            Row(Modifier.padding(top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(group.first().app, 30)
                Spacer(Modifier.width(10.dp))
                Text(group.first().app.name, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            group.forEach { item ->
                val added = placed.any { it.placement == item.placement }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(item.title, color = Ink, fontSize = 14.sp)
                        if (item.description.isNotBlank()) Text(item.description, color = Muted, fontSize = 12.sp)
                    }
                    AnchorButton(if (added) "Remove" else "Add", { change(item, !added) }, kind = if (added) ButtonKind.Secondary else ButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
private fun AddWidgetTile(modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(TILE_HEIGHT.dp).clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .drawBehind {
                val line = 1.5.dp.toPx()
                drawRoundRect(BarFilled, Offset(line / 2, line / 2), Size(size.width - line, size.height - line),
                    CornerRadius(18.dp.toPx()), Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))))
            },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Rounded.Add, null, tint = Muted, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(4.dp))
        Text("Add widgets", color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}
