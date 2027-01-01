package com.anchor.app.rules

import java.time.LocalDate

/**
 * What fills the categories on this phone. Parts of Tasks, Attack Mode, the Grid, FocusLog and Doc Writer are worked
 * out from their records, so that a tick counts at once. Everything else comes from what the PC keeps of every day.
 */
internal class BalanceParts(
    private val tasks: TasksModel, private val attack: AttackModel, private val grid: GridModel, private val kept: KeptMonths,
    private val installed: Map<String, Boolean>, private val focus: Map<LocalDate, Double>, private val writing: Map<LocalDate, Double>,
    private val cards: List<Part> = emptyList(), private val live: Map<String, Double?> = emptyMap(), private val today: LocalDate
) {
    private fun here(app: String) = installed[app] ?: (tasks.book.has(app) || kept.parts.values.any { it.app == app })

    fun balance(rules: BalanceRules): Balance {
        val parts = LinkedHashMap<String, Part>()
        fun add(part: Part) { parts[part.key] = part }
        if (here(Tasks.APP)) {
            val used = tasks.habits.filter { it.category.isNotEmpty() && it.ended == null }.map { it.category }.distinct().sorted()
            add(Part("${Tasks.APP}:main", if (used.isEmpty()) "" else "Tasks", listOf("Daily life"), "Finish the tasks you made in Tasks.", 7))
            used.forEach { add(Part("${Tasks.APP}:habits-$it", "Habits", listOf(it), "Keep the habits planned for the day.", 7)) }
        }
        if (here(Attack.APP)) attack.powers.forEach { add(Part("${Attack.APP}:power${it.slot}", it.name, if (attack.used(it.slot) && it.category.isNotEmpty()) listOf(it.category) else emptyList(), "Do the day's tasks for ${it.name}.", 7)) }
        if (here(Grid.APP)) grid.categories().forEach { add(Part("${Grid.APP}:$it", it, listOf(it), "Tick the day's boxes in your $it areas.", 7)) }
        for ((app, days) in listOf(FOCUS to focus, WRITING to writing)) if (installed[app] != false && (installed[app] == true || days.isNotEmpty() || kept.parts.containsKey("$app:main")))
            add(kept.parts["$app:main"] ?: Part("$app:main", "", listOf("work"), "", 7))
        for (part in cards) if (here(part.app)) add(part)
        // Parts only the PC knows, and everything of apps that were uninstalled: their old days still count.
        val ended = HashMap<String, LocalDate>()
        for (part in kept.parts.values) {
            val gone = installed[part.app] == false
            if (part.key in parts || (part.app in OWN && !gone)) continue
            add(part)
            if (gone) ended[part.key] = kept.lastDay(part.key) ?: LocalDate.MIN
        }
        return Balance(rules, parts, ended, today) { key, day -> value(key, day, key in ended) }
    }

    private fun value(key: String, day: LocalDate, gone: Boolean): Double? {
        val app = key.substringBefore(':')
        val part = key.substringAfter(':')
        if (gone) return kept.value(key, day)
        return when {
            app == Tasks.APP && part == "main" -> tasks.fillTasks(day)
            app == Tasks.APP && part.startsWith("habits-") -> tasks.fillHabits(part.removePrefix("habits-"), day)
            app == Attack.APP && part.startsWith("power") -> part.removePrefix("power").toIntOrNull()?.takeIf { it in 0..2 }?.let { attack.fill(it, day) }
            app == Grid.APP -> grid.fill(part, day)
            key == "$FOCUS:main" -> focus[day]
            key == "$WRITING:main" -> writing[day]
            day == today && live[app] != null -> live.getValue(app)!! / 100
            else -> kept.value(key, day)
        }
    }

    companion object {
        const val FOCUS = "focuslog"
        const val WRITING = "doc-writer"
        /** Apps whose parts the phone works out by itself. */
        val OWN = setOf(Tasks.APP, Attack.APP, Grid.APP)
    }
}
