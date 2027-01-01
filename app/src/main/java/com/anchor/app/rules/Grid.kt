package com.anchor.app.rules

import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONObject

/** The 9x9 Grid: one goal, eight areas around it, eight boxes in every area. The same as `nine_grid/store.py`. */
internal object Grid {
    const val APP = "nine-grid"
    const val SPAN = 8
    val KINDS = listOf("goal", "area", "routine", "step", "check", "settings")
    fun areaId(goal: String, slot: Int) = Ids.of("$APP:area:$goal:$slot")
    fun clean(text: String) = oneLine(text, 120)
}

internal class GridGoal(row: Row) {
    val id = row.id
    val name = Grid.clean(row.payload.text("name"))
    val due = dayIn(row.payload.text("due"))
    val finished = dayIn(row.payload.text("finished_on"))
    val created = row.payload.text("created_at")
}

internal class GridArea(val goal: String, val slot: Int, payload: JSONObject?) {
    val id = Grid.areaId(goal, slot)
    val name = Grid.clean(payload?.text("name").orEmpty())
    val category = Grid.clean(payload?.text("category").orEmpty())
    val boxes = arrayOfNulls<GridBox>(Grid.SPAN)
    val extra = mutableListOf<GridBox>()
    fun all(): List<GridBox> = boxes.filterNotNull() + extra
}

internal class GridBox(val once: Boolean, row: Row) {
    val id = row.id
    val payload = row.payload
    val name = Grid.clean(payload.text("name"))
    val areaKey = payload.text("area")
    var slot = payload.whole("slot")?.takeIf { it in 0 until Grid.SPAN }
    val weekdays = payload.wholes("weekdays").orEmpty().filter { it in 0..6 }.toSet().let { if (it.size == 7) emptySet() else it }
    val due = if (once) dayIn(payload.text("due")) else null
    val doneDay = if (once) dayIn(payload.text("done_day")) else null
    val createdAt = payload.text("created_at")
    val created = dayIn(createdAt) ?: LocalDate.MIN
    val archived = payload.yes("archived")
    val ended = dayIn(payload.text("archived_on"))
    var ticks: Set<LocalDate> = emptySet()

    fun scheduled(day: LocalDate) = !once && (weekdays.isEmpty() || day.weekday in weekdays)
    fun dueOn(day: LocalDate) = !once && day >= created && scheduled(day) && (!archived || (ended != null && day < ended))
    fun doneOn(day: LocalDate) = if (once) doneDay == day else day in ticks
    fun streak(today: LocalDate): Int {
        var count = 0
        var day = if (today in ticks) today else today.minusDays(1)
        val first = minOf(created, ticks.minOrNull() ?: today)
        while (day >= first) {
            if (day in ticks) count++ else if (scheduled(day)) break
            day = day.minusDays(1)
        }
        return count
    }
}

internal class GridModel(book: Book) {
    val goals = book.list(Grid.APP, "goal").map(::GridGoal).sortedWith(compareBy({ it.finished != null }, { it.created }, { it.id }))
    val areas: Map<String, List<GridArea>>
    private val old = mutableListOf<GridBox>()
    private val shownGoal = book.list(Grid.APP, "settings").firstOrNull()?.payload?.text("goal")

    init {
        val named = book.map(Grid.APP, "area")
        areas = goals.associate { g -> g.id to (0 until Grid.SPAN).map { GridArea(g.id, it, named[Grid.areaId(g.id, it)]) } }
        val byId = areas.values.flatten().associateBy { it.id }
        val ticks = book.list(Grid.APP, "check").filter { it.payload.value("done") == true }.mapNotNull { r -> dayIn(r.payload.text("day"))?.let { r.payload.text("item") to it } }
            .groupBy({ it.first }, { it.second })
        val waiting = mutableListOf<GridBox>()
        val found = book.list(Grid.APP, "routine").map { GridBox(false, it) } + book.list(Grid.APP, "step").map { GridBox(true, it) }
        for (box in found.sortedWith(compareBy({ it.createdAt }, { it.id }))) {
            val area = byId[box.areaKey] ?: continue
            box.ticks = ticks[box.id].orEmpty().toSet()
            val slot = box.slot
            if (box.archived) old += box
            else if (slot != null && area.boxes[slot] == null) area.boxes[slot] = box
            else waiting += box
        }
        for (box in waiting) byId.getValue(box.areaKey).let { area ->      // made on the phone, or two devices used the same place
            val free = (0 until Grid.SPAN).firstOrNull { area.boxes[it] == null }
            if (free == null) area.extra += box else { box.slot = free; area.boxes[free] = box }
        }
    }

    /** The grid that was open last, on any device. */
    val shown: GridGoal? get() = goals.firstOrNull { it.id == shownGoal } ?: goals.firstOrNull { it.finished == null } ?: goals.firstOrNull()
    fun of(goal: String) = areas[goal].orEmpty().flatMap { it.all() }

    fun counts(boxes: List<GridBox>, day: LocalDate): Pair<Int, Int> = boxes.count { it.doneOn(day) } to boxes.count { it.dueOn(day) || it.doneOn(day) }

    /** Repeating boxes of the day, then open or just finished one-time boxes. Areas without anything are left out. */
    fun on(goal: String, day: LocalDate): List<Triple<GridArea, List<GridBox>, List<GridBox>>> = areas[goal].orEmpty().mapNotNull { area ->
        val routines = area.all().filter { !it.once && (it.dueOn(day) || it.doneOn(day)) }
        val steps = area.all().filter { it.once && (it.doneDay == day || (it.doneDay == null && it.name.isNotEmpty())) }
            .sortedWith(compareBy({ it.doneDay != null }, { it.due ?: LocalDate.MAX }, { it.slot ?: 0 }))
        if (routines.isEmpty() && steps.isEmpty()) null else Triple(area, routines, steps)
    }

    /** The categories that running grids fill. */
    fun categories(): List<String> {
        val names = sortedMapOf<String, String>()
        for (goal in goals.filter { it.finished == null }) for (area in areas.getValue(goal.id)) if (area.category.isNotEmpty() && area.all().isNotEmpty()) names.putIfAbsent(area.category.lowercase(), area.category)
        return names.values.toList()
    }

    private val perCategory = HashMap<String, List<Pair<GridGoal, GridBox>>>()
    fun fill(category: String, day: LocalDate): Double? {
        val rows = synchronized(perCategory) { perCategory.getOrPut(category.lowercase()) { goals.flatMap { g -> areas.getValue(g.id).filter { it.category.equals(category, true) }
            .flatMap { a -> a.all() + old.filter { it.areaKey == a.id } }.map { g to it } } } }
        val boxes = rows.filter { (g, _) -> g.finished == null || day <= g.finished }.map { it.second }
        if (boxes.isEmpty()) return null
        val done = boxes.count { it.doneOn(day) }
        val due = boxes.count { it.dueOn(day) }
        if (due > 0) return minOf(1.0, done.toDouble() / due)
        if (done > 0) return 1.0
        val week = (1L..6L).map { day.minusDays(it) }
        if (boxes.any { it.once && it.doneDay in week }) return 1.0
        val planned = week.sumOf { d -> boxes.count { it.dueOn(d) } }
        return if (planned > 0) minOf(1.0, week.sumOf { d -> boxes.count { it.doneOn(d) } }.toDouble() / planned) else null
    }

    fun tick(box: GridBox, day: LocalDate, on: Boolean, now: LocalDateTime) =
        if (box.once) Change(Grid.APP, "step", box.id, box.payload.with("done_day" to if (on) day.toString() else ""))
        else Change(Grid.APP, "check", Ids.tick(Grid.APP, "check", box.id, day), json("item" to box.id, "day" to day.toString(), "done" to on, "at" to stamp(now)))
}
