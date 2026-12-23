package com.anchor.app

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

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
