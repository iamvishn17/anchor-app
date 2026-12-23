package com.anchor.app

import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.alarm.WakeAlarmApp
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.docs.DocWriterApp
import com.anchor.app.kit.KitApp
import com.anchor.app.kit.KitDefinition
import com.anchor.app.productivity.ScoreRule
import com.anchor.app.productivity.TaskScore
import com.anchor.app.runtime.AncAppWorkspace
import com.anchor.app.runtime.AncDefinitionLoader
import com.anchor.app.runtime.AncPackageWidget
import com.anchor.app.ui.components.*
import kotlinx.coroutines.launch

internal data class NativeWidgetSpec(val id: String, val surface: String, val title: String, val description: String)

/** What ANCHOR gives an app. */
internal class AppHost(
    val taskDb: TaskDatabase, val dao: AnchorDao, val revision: Int, val tablet: Boolean,
    /** Call after every change, so that it is synced. */
    val changed: () -> Unit,
    /** Opens an app. The request is a text only that app understands, such as "open:<id>". */
    val open: (String, String?) -> Unit,
    val notice: (String) -> Unit
) {
    fun on(tablet: Boolean) = AppHost(taskDb, dao, revision, tablet, changed, open, notice)
}

/**
 * One app: its screen, its widgets and its score. The shell, the widget pages and the productivity pages know
 * apps only through this, so adding one never changes them.
 */
internal interface NativeApp {
    val id: String
    val widgets: List<NativeWidgetSpec>
    val score: ScoreRule? get() = null
    @Composable fun Screen(host: AppHost, request: String?)
    @Composable fun Widget(id: String, host: AppHost) {}
    /** Called after every sync and every change of the installed apps, for apps that work while ANCHOR is closed. */
    suspend fun refresh(context: Context, dao: AnchorDao, installed: Boolean) {}
}

/** Finds how an installed app opens: built in, from the app kit, or with the older schema 2 layout. */
internal object AppCatalog {
    private val builtIn: Map<String, NativeApp> = listOf(TaskTrackerApp, DocWriterApp, WakeAlarmApp).associateBy { it.id }

    suspend fun refreshAll(context: Context, dao: AnchorDao) {
        val here = loadApps(context).filter { it.androidSupport }.map { it.id }.toSet()
        builtIn.values.forEach { app -> runCatching { app.refresh(context, dao, app.id in here) } }
    }

    fun find(context: Context, app: InstalledApp): NativeApp? {
        builtIn[app.id]?.let { return it }
        if (!app.androidSupport) return null
        KitDefinition.load(context, app)?.let { return KitApp(it) }
        return if (AncDefinitionLoader.canOpen(context, app.id, app.version)) SchemaApp(context, app) else null
    }
}

private object TaskTrackerApp : NativeApp {
    override val id = "task-tracker"
    override val score = TaskScore
    override val widgets = listOf(
        NativeWidgetSpec("today", "dashboard", "Tasks today", "Tasks due today and completed this week."),
        NativeWidgetSpec("open-tasks", "services", "Open tasks", "Your unfinished tasks. Tap one to finish it.")
    )

    @Composable
    override fun Screen(host: AppHost, request: String?) = TasksScreen(host.taskDb, host.revision, host.tablet, host.changed)

    @Composable
    override fun Widget(id: String, host: AppHost) {
        val tasks by remember { host.taskDb.observeAll() }.collectAsState(initial = null)
        val list = tasks ?: return
        if (id == "today") {
            val today = TaskRules.today()
            @Composable fun line(label: String, value: Int) {
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(label, Modifier.weight(1f), color = Muted, fontSize = 13.sp)
                    Text(value.toString(), color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                }
            }
            line("Open today", TaskRules.openToday(list).size)
            line("Done today", TaskRules.completed(list, today).size)
            line("This week", TaskRules.weekDays(TaskRules.weekStart()).sumOf { TaskRules.completed(list, it.toString()).size })
            return
        }
        val scope = rememberCoroutineScope()
        val open = TaskRules.openTasks(list)
        if (open.isEmpty()) Text("All done. No open tasks.", color = Muted, fontSize = 13.sp)
        open.take(30).forEach { task ->
            fun finish() { scope.launch { host.taskDb.complete(task.id); host.changed() } }
            Row(Modifier.fillMaxWidth().clickable { finish() }, verticalAlignment = Alignment.CenterVertically) {
                AnchorCheckBox(false, { finish() }, "Finish ${task.title}", Modifier.offset(x = (-9).dp))
                Text(task.title, Modifier.weight(1f).offset(x = (-6).dp), color = Ink, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/** Packages made for the first Android layout, schema 2. New apps use the app kit. */
private class SchemaApp(private val context: Context, private val app: InstalledApp) : NativeApp {
    override val id = app.id
    override val widgets = runCatching { AncDefinitionLoader.load(context, app.id, app.version).widgets }.getOrDefault(emptyList()).mapNotNull { widget ->
        val widgetId = widget.optString("id", widget.optString("widget_id"))
        if (widgetId.isBlank()) null else NativeWidgetSpec(widgetId, widget.optString("surface"), widget.optString("title", widgetId), widget.optString("description"))
    }
    @Composable override fun Screen(host: AppHost, request: String?) = AncAppWorkspace(context, app.id, app.version, host.dao) {}
    @Composable override fun Widget(id: String, host: AppHost) = AncPackageWidget(context, app.id, app.version, id, host.dao)
}
