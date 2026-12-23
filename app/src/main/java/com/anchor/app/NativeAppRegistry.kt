package com.anchor.app

import androidx.compose.runtime.Composable
import java.time.LocalDate

internal data class NativeWidgetSpec(
    val id: String,
    val surface: String,
    val title: String,
    val description: String,
    val content: String? = null
)

internal data class NativeAppHost(
    val taskDb: TaskDatabase,
    val revision: Int,
    val tablet: Boolean,
    val onChanged: () -> Unit
)

internal fun interface RecordReader {
    fun tasks(day: LocalDate): List<TaskItem>
}

internal interface NativeApp {
    val id: String
    val widgets: List<NativeWidgetSpec>
    @Composable fun Screen(host: NativeAppHost, onBack: () -> Unit)
    suspend fun score(day: LocalDate, records: RecordReader): Double?
}

private object TaskTrackerNativeApp : NativeApp {
    override val id = "task-tracker"
    override val widgets = listOf(
        NativeWidgetSpec("today", "dashboard", "Tasks today", "Tasks due today and completed this week."),
        NativeWidgetSpec("open-tasks", "services", "Open tasks", "A short list of your unfinished tasks.")
    )

    @Composable
    override fun Screen(host: NativeAppHost, onBack: () -> Unit) {
        TasksScreen(host.taskDb, host.revision, host.tablet, host.onChanged, onBack)
    }

    override suspend fun score(day: LocalDate, records: RecordReader): Double? =
        TaskRules.score(records.tasks(day), day.toString())
}

/**
 * Native app screens, widgets and productivity contracts are registered here.
 * The generic .anc renderer is not used for these apps.
 */
internal object NativeAppRegistry {
    private val apps: Map<String, NativeApp> = listOf(TaskTrackerNativeApp).associateBy { it.id }
    fun get(appId: String): NativeApp? = apps[appId]
    fun isNativeApp(appId: String): Boolean = get(appId) != null
    fun widgets(appId: String): List<NativeWidgetSpec> = get(appId)?.widgets.orEmpty()
    suspend fun score(day: LocalDate, records: RecordReader): Double? {
        val values = apps.values.mapNotNull { app -> app.score(day, records) }
        return if (values.isEmpty()) null else values.average()
    }
}
