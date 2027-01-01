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
import com.anchor.app.grid.GridApp
import com.anchor.app.hub.Hub
import com.anchor.app.hub.write
import com.anchor.app.power.AttackApp
import com.anchor.app.rules.Act
import com.anchor.app.rules.Attack
import com.anchor.app.rules.Grid
import com.anchor.app.tasks.TasksScreen
import com.anchor.app.tasks.colorOf
import com.anchor.app.tasks.toggle
import kotlinx.coroutines.CoroutineScope
import com.anchor.app.runtime.AncAppWorkspace
import com.anchor.app.runtime.AncDefinitionLoader
import com.anchor.app.runtime.AncPackageWidget
import com.anchor.app.ui.components.*
import kotlinx.coroutines.launch

internal data class NativeWidgetSpec(val id: String, val surface: String, val title: String, val description: String)

/** What ANCHOR gives an app. */
internal class AppHost(
    val dao: AnchorDao, val hub: Hub, val revision: Int, val tablet: Boolean,
    /** Goes on when the person opens another page. */
    val scope: CoroutineScope,
    /** Call after every change, so that it is synced. */
    val changed: () -> Unit,
    /** Opens an app. The request is a text only that app understands, such as "open:<id>". */
    val open: (String, String?) -> Unit,
    /** Shows a short message, with Undo when there is something to take back. */
    val say: (String, (() -> Unit)?) -> Unit
) {
    fun on(tablet: Boolean) = AppHost(dao, hub, revision, tablet, scope, changed, open, say)
    fun notice(text: String) = say(text, null)

    /** Saves what the person did. With a message, it can be taken back for some seconds. */
    fun act(act: Act, message: String? = null) {
        if (act.changes.isEmpty()) return
        scope.launch {
            dao.write(act.changes)
            changed()
            if (message != null) say(message, if (act.undo.isEmpty()) null else ({ scope.launch { dao.write(act.undo); changed() } }))
        }
    }
}

/**
 * One app: its screen and its widgets. The shell and the widget pages know
 * apps only through this, so adding one never changes them.
 */
internal interface NativeApp {
    val id: String
    val widgets: List<NativeWidgetSpec>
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
        KitDefinition.load(context, app)?.let(::KitApp)?.let { kit -> return when (app.id) { Attack.APP -> AttackApp(kit); Grid.APP -> GridApp(kit); else -> kit } }
        return if (AncDefinitionLoader.canOpen(context, app.id, app.version)) SchemaApp(context, app) else null
    }
}

private object TaskTrackerApp : NativeApp {
    override val id = "task-tracker"
    override val widgets = listOf(
        NativeWidgetSpec("today", "dashboard", "Tasks today", "How much of today's list is done."),
        NativeWidgetSpec("open-tasks", "services", "Open tasks", "Today's list, habits first. Tap a line to finish it.")
    )

    @Composable
    override fun Screen(host: AppHost, request: String?) = TasksScreen(host)

    @Composable
    override fun Widget(id: String, host: AppHost) {
        val model = host.hub.tasks.collectAsState().value ?: return
        val entries = remember(model) { model.entries(model.today) }
        if (id == "today") {
            val done = entries.count { it.done }
            Box(Modifier.fillMaxWidth().padding(top = 4.dp), contentAlignment = Alignment.Center) {
                RingOf(if (entries.isEmpty()) 0f else done.toFloat() / entries.size, 104.dp, width = 11.dp) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("$done", color = Ink, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                        Text("of ${entries.size}", color = Muted, fontSize = narrowText(12), maxLines = 1)
                    }
                }
            }
            return
        }
        val open = entries.filter { !it.done }
        if (open.isEmpty()) Text(if (entries.isEmpty()) "Nothing on your list today." else "All done for today.", color = Muted, fontSize = 13.sp)
        open.take(30).forEach { entry ->
            Row(Modifier.fillMaxWidth().clickable { host.toggle(model, entry) }, verticalAlignment = Alignment.CenterVertically) {
                RoundTick(false, colorOf(entry), "Finish ${entry.title}", Modifier.offset(x = (-10).dp)) { host.toggle(model, entry) }
                Text(entry.title, Modifier.weight(1f).offset(x = (-8).dp), color = Ink, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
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
