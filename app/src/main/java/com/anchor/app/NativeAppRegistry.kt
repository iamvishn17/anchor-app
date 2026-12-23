package com.anchor.app

internal data class NativeWidgetSpec(
    val id: String,
    val surface: String,
    val title: String,
    val description: String
)

/**
 * Native ANCHOR apps are registered here rather than inferred from package JSON.
 * Their screens, widgets and storage rules remain owned by the Android host.
 */
internal object NativeAppRegistry {
    private val widgetDefinitions = mapOf(
        "task-tracker" to listOf(
            NativeWidgetSpec("today", "dashboard", "Tasks today", "Tasks due today and completed this week."),
            NativeWidgetSpec("open-tasks", "services", "Open tasks", "A short list of your unfinished tasks.")
        )
    )

    fun isNativeApp(appId: String): Boolean = appId in widgetDefinitions
    fun widgets(appId: String): List<NativeWidgetSpec> = widgetDefinitions[appId].orEmpty()
}
