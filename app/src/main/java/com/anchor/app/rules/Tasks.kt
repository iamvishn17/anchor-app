package com.anchor.app.rules

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/**
 * The rules of Tasks 2, the same as `task_tracker/store.py` on Windows.
 *
 * task   made in Tasks. Lives for three days and gains a step of priority for every day it waits. Then it is gone.
 * pick   something from another app, chosen for one day. Whether it is done is read from that app.
 * habit  something to build or to leave, with a plan that grows week by week out of how well it goes.
 *
 * "Day" always means the person's own day, which can end later than midnight.
 */
internal object Tasks {
    const val APP = "task-tracker"
    const val LOW = 0
    const val MID = 1
    const val HIGH = 2
    const val IMPORTANT = 3
    const val LIFE = 3L
    val PRIORITIES = listOf("Low", "Mid", "High")
    val CATEGORIES = listOf("Health", "Knowledge", "Work", "Daily life", "Mind", "Skills")
    val KINDS = listOf("task", "gone", "pick", "habit", "habit_day", "answer", "settings")
    val LONG_AGO: LocalDate = LocalDate.of(2000, 1, 1)
    fun fixed(text: String) = Ids.of("$APP:$text")
    fun clean(text: String) = oneLine(text, 200)
}

internal class TaskSettings(payload: JSONObject?) {
    private val p = payload ?: JSONObject()
    private fun text(name: String, other: String) = if (p.has(name)) p.text(name).ifEmpty { other } else other
    val bedtime = text("bedtime", "23:30")
    val wake = text("wake", "08:00")
    val dayEnd = text("day_end", "midnight")
    val auto = p.texts("auto")
    val since = dayIn(p.text("since"))
    val checked = p.text("checked")
}

internal class DayClock(settings: TaskSettings) {
    val bed: LocalTime = clockTime(settings.bedtime, "23:30")
    val wake: LocalTime = clockTime(settings.wake, "08:00")
    val end: LocalTime = when (settings.dayEnd) {
        "bedtime" -> if (bed.hour < 12) bed else LocalTime.MIDNIGHT
        "midnight" -> LocalTime.MIDNIGHT
        else -> clockTime(settings.dayEnd, "00:00")
    }.let { if (it.hour >= 12) LocalTime.MIDNIGHT else it }

    fun day(moment: LocalDateTime): LocalDate = moment.minusHours(end.hour.toLong()).minusMinutes(end.minute.toLong()).toLocalDate()
    fun ends(day: LocalDate): LocalDateTime = day.plusDays(1).atTime(end)
    fun bedtime(day: LocalDate): LocalDateTime = (if (bed.hour < 12) day.plusDays(1) else day).atTime(bed)
    /** Minutes until bedtime. Below zero after it. */
    fun left(now: LocalDateTime): Long = Math.floorDiv(Duration.between(now, bedtime(day(now))).seconds, 60L)
}

/** Anything that can stand in the list of a day. */
internal sealed interface Thing { val id: String; val payload: JSONObject }

internal class OwnTask(row: Row, clock: DayClock, since: LocalDate?) : Thing {
    override val id = row.id
    override val payload = row.payload
    val title = Tasks.clean(payload.text("title")).ifEmpty { "Untitled" }
    val base = payload.whole("priority")?.takeIf { it in 0..2 } ?: Tasks.MID
    val made: LocalDate = momentIn(payload.text("created_at"))?.let(clock::day) ?: since ?: Tasks.LONG_AGO
    private val finished = payload.text("status") == "done"
    val doneAt = if (finished) momentIn(payload.text("finished_at")) else null
    val done: LocalDate? = doneAt?.let(clock::day) ?: if (finished) made else null
    val start: LocalDate
    val shownFrom: LocalDate

    init {
        val due = dayIn(payload.text("due"))
        var first = made
        if (since != null && done == null && first < since) first = since     // tasks from before this version begin again on the day of the update
        if (due != null && due > first.plusDays(1)) first = due               // planned further ahead
        start = first
        shownFrom = if (due != null && due > first) due else first
    }

    fun age(day: LocalDate): Int = (day.toEpochDay() - start.toEpochDay()).toInt()
    fun priority(day: LocalDate) = minOf(Tasks.HIGH, base + maxOf(0, age(day)))
    val lastDay: LocalDate get() = start.plusDays(Tasks.LIFE - 1)
    fun openOn(day: LocalDate) = day in shownFrom..lastDay && (done == null || done > day)
    fun expired(today: LocalDate) = done == null && today > lastDay
}

/** A task that ran out. */
internal class GoneTask(row: Row) : Thing {
    override val id = row.id
    override val payload = row.payload
    val title = Tasks.clean(payload.text("title")).ifEmpty { "Untitled" }
    val start = dayIn(payload.text("start")) ?: Tasks.LONG_AGO
    val made = dayIn(payload.text("made")) ?: start
    val shownFrom = dayIn(payload.text("shown_from")) ?: start
    val ended: LocalDate = start.plusDays(Tasks.LIFE - 1)
}

internal class Pick(row: Row) : Thing {
    override val id = row.id
    override val payload = row.payload
    val app = payload.text("app")
    val item = payload.text("item")
    val kind = payload.text("kind")
    val title = Tasks.clean(payload.text("title")).ifEmpty { "Untitled" }
    val group = Tasks.clean(payload.text("group"))
    val day = dayIn(payload.text("day"))
    val priority = payload.whole("priority")?.takeIf { it in 0..2 } ?: Tasks.MID
    val doneAt = momentIn(payload.text("finished_at"))
}

// ---------- Habits ----------

internal enum class HabitMode(val key: String, val label: String, val leave: Boolean) {
    GROW("grow", "Slow growth", false), DAILY("daily", "Every day", false), DAYS("days", "Fixed days", false),
    FREE("free", "Free days", true), LIMIT("limit", "Daily limit", true)
}

/** Seven days of a habit. */
internal class HabitWeek(val number: Int, val step: Int, val days: List<LocalDate>, val planned: Set<LocalDate>, val limit: Int?) {
    var done = 0
    var due = 0
    /** "up", "again", "back", or null while it runs. */
    var verdict: String? = null
}

internal class Habit(row: Row, val logs: Map<LocalDate, JSONObject>, today: LocalDate) : Thing {
    override val id = row.id
    override val payload = row.payload
    val name = Tasks.clean(payload.text("name")).ifEmpty { "Habit" }
    val category = Tasks.clean(payload.text("category"))
    val mode = HabitMode.entries.firstOrNull { it.key == payload.text("mode") } ?: HabitMode.GROW
    val weekdays = payload.wholes("weekdays").orEmpty().filter { it in 0..6 }.toSortedSet().toList()
    val unit = Tasks.clean(payload.text("unit"))
    val amount = payload.whole("amount")?.takeIf { it in 1..999 } ?: 5
    val start = dayIn(payload.text("start")) ?: today
    val ended = if (payload.yes("ended")) dayIn(payload.text("ended")) else null
    val ladder: List<Int> = when (mode) { HabitMode.LIMIT -> limits(amount); HabitMode.GROW, HabitMode.FREE -> STEPS.indices.toList(); else -> listOf(0) }
    val weeks = mutableListOf<HabitWeek>()
    val title get() = if (mode == HabitMode.FREE) "Free of $name" else name
    val leave get() = mode.leave

    init { plan(today) }

    /** Works the weeks out from the first day on. Each one follows from how the one before it went. */
    private fun plan(today: LocalDate) {
        val until = if (ended != null) minOf(today, ended) else today
        var step = 0
        var number = 1
        var run = 0
        var first = start
        while (first <= maxOf(until, start).plusDays(7)) {       // one week ahead, so tomorrow is known too
            val days = (0L..6L).map { first.plusDays(it) }
            val (planned, next) = daysOf(step, number, days, run)
            run = next
            val week = HabitWeek(number, step, days, planned, if (mode == HabitMode.LIMIT) ladder[step] else null)
            for (day in days) if (day in planned && day <= today && (ended == null || day < ended)) {
                val ok = good(day, week)
                if (ok) week.done++
                if (ok || day < today) week.due++                // today counts once it is done, or when it is over
            }
            weeks += week
            if (days.last() < today) {
                val share = if (week.due > 0) week.done.toDouble() / week.due else 0.0
                week.verdict = if (share >= .9) "up" else if (share >= .6) "again" else "back"
                if (ladder.size > 1) step = (step + when (week.verdict) { "up" -> 1; "back" -> -1; else -> 0 }).coerceIn(0, ladder.size - 1)
            }
            first = first.plusDays(7)
            number++
        }
    }

    private fun daysOf(step: Int, number: Int, days: List<LocalDate>, before: Int): Pair<Set<LocalDate>, Int> {
        if (mode == HabitMode.DAYS) return days.filter { it.weekday in weekdays }.toSet() to 0
        if (mode == HabitMode.DAILY || mode == HabitMode.LIMIT) return days.toSet() to 0
        val (kind, n) = STEPS[step]
        if (kind == 'a') return days.toSet() to before + 7
        if (kind == 'r') return randomDays(id, number, n).map { days[it] }.toSet() to 0
        var run = before
        val out = mutableSetOf<LocalDate>()
        for (day in days) if (run >= n) run = 0 else { out += day; run++ }
        return out to run
    }

    fun week(day: LocalDate): HabitWeek? = weeks.getOrNull(Math.floorDiv(day.toEpochDay() - start.toEpochDay(), 7L).toInt())
    fun dueOn(day: LocalDate): Boolean = week(day)?.let { day >= start && day in it.planned && (ended == null || day < ended) } ?: false
    fun limitOn(day: LocalDate): Int = week(day)?.limit ?: 0
    fun count(day: LocalDate): Int = logs[day]?.whole("count")?.takeIf { it > 0 } ?: 0

    /** Whether the day went as planned. A limit holds when something was counted or ticked, and it is not over it. */
    fun good(day: LocalDate, week: HabitWeek? = null): Boolean {
        val log = logs[day] ?: return false
        if (mode != HabitMode.LIMIT) return log.yes("done")
        return count(day) <= ((week ?: week(day))?.limit ?: 0) && (log.yes("done") || count(day) > 0)
    }

    /** Closed for the day: ticked, or a limit that is already broken. */
    fun ticked(day: LocalDate) = if (mode == HabitMode.LIMIT) logs[day]?.yes("done") == true || count(day) > limitOn(day) else good(day)

    fun now(today: LocalDate): HabitWeek = week(if (ended != null) minOf(today, ended) else maxOf(today, start)) ?: weeks.last()

    fun streak(today: LocalDate): Int {
        var count = 0
        var day = if (good(today)) today else today.minusDays(1)
        while (day >= start) {
            if (dueOn(day)) { if (!good(day)) break; count++ }
            day = day.minusDays(1)
        }
        return count
    }

    /** What the plan is at the moment. */
    fun words(today: LocalDate): String {
        val week = now(today)
        return when (mode) {
            HabitMode.GROW -> stepWords(week.step)
            HabitMode.FREE -> stepWords(week.step).replace("days a week", "free days a week").replace("every day", "every day free")
                .replace("every other day", "every other day free").replace("days on, 1 day off", "free days, then 1 open")
            HabitMode.LIMIT -> if ((week.limit ?: 0) > 0) "at most ${week.limit} $unit a day".replace("  ", " ") else "none at all"
            else -> if (mode == HabitMode.DAILY || weekdays.size == 7) "every day" else weekdays.joinToString(", ") { NAMES[it].take(3) }
        }
    }

    /** What the running week decides. */
    fun nextWords(today: LocalDate): String {
        val week = now(today)
        if (ladder.size < 2) return ""
        val left = week.planned.filter { it >= today && !good(it, week) }
        val due = week.planned.size
        val best = if (due > 0) (week.done + left.count { it != today || !ticked(today) }).toDouble() / due else 0.0
        if (week.step == ladder.size - 1) return if (leave) "You are free of it. Just keep it." else "You are at the top. Just keep it."
        if (best >= .9) return "Keep this week, and the next one goes a step further."
        return if (best >= .6) "This week repeats, no rush." else "Next week gets a little easier."
    }

    companion object {
        private val NAMES = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        /** r: n random days a week, o: n days on and one off, a: every day. */
        val STEPS = listOf('r' to 2, 'r' to 3, 'r' to 4, 'r' to 4, 'o' to 1, 'o' to 1, 'o' to 2, 'o' to 3, 'o' to 4, 'o' to 5, 'o' to 6, 'a' to 7)
        val HEIGHTS = listOf(2f, 3f, 4f, 4f, 4.3f, 4.3f, 4.8f, 5.2f, 5.6f, 5.8f, 6f, 7f)
        fun stepWords(step: Int): String { val (kind, n) = STEPS[step]; return when {
            kind == 'r' -> "$n random days a week"; kind == 'a' -> "every day"; n == 1 -> "every other day"; else -> "$n days on, 1 day off" } }
        /** The daily limits on the way to zero: always at least one less, and about 15% a week when the number is large. */
        fun limits(start: Int): List<Int> = generateSequence(maxOf(1, start)) { if (it > 0) maxOf(0, minOf(it - 1, (it * .85).toInt())) else null }.toList()
    }
}

// ---------- The day ----------

/** One line in the list of a day, whatever it comes from. */
internal class Entry(val kind: String, val thing: Thing, val title: String, val rank: Int, val done: Boolean, at: LocalDateTime?, val source: String, val app: String = "") {
    val key = "$kind:${thing.id}"
    /** Ticked the day after: then nobody knows the hour. */
    val at: LocalDateTime? = if (thing.payload.yes("late")) null else at
    /** When the person said it will be done, and whether it will be at all. Asked on the PC. */
    var by: LocalDateTime? = null
    var will: Boolean? = null
    val habit get() = thing as? Habit
}

private val ORDER = Comparator<Entry> { a, b ->
    if (a.done != b.done) a.done.compareTo(b.done)
    else if (a.done) compareValuesBy(a, b, { it.at ?: LocalDateTime.MIN }, { it.title.lowercase() })
    else compareValuesBy(a, b, { -it.rank }, { it.by ?: LocalDateTime.MAX }, { it.title.lowercase() })
}

internal class DayHistory(val made: List<Triple<String, String, LocalDate?>>, val done: List<Entry>, val gone: List<String>, val open: List<Entry>)

internal class TasksModel(val book: Book, val others: Others, val now: LocalDateTime) {
    val saved: JSONObject = book.list(Tasks.APP, "settings").firstOrNull()?.payload ?: JSONObject()
    val settings = TaskSettings(saved)
    val clock = DayClock(settings)
    val today: LocalDate = clock.day(now)
    val tasks = book.list(Tasks.APP, "task").map { OwnTask(it, clock, settings.since) }
    val gone = book.list(Tasks.APP, "gone").map(::GoneTask)
    val picks = book.list(Tasks.APP, "pick").map(::Pick).filter { it.day != null }
    private val byDay = HashMap<LocalDate, MutableList<OwnTask>>()
    private val pickDays = picks.groupBy { it.day!! }
    private val goneDays = HashMap<LocalDate, Int>()
    val habits: List<Habit>
    private val answers: Map<Pair<LocalDate, String>, JSONObject>

    init {
        for (task in tasks) {
            val days = linkedSetOf<LocalDate>()
            task.done?.let { days += it }
            var day = task.shownFrom
            while (task.openOn(day)) { days += day; day = day.plusDays(1) }
            days.forEach { byDay.getOrPut(it) { mutableListOf() } += task }
        }
        for (one in gone) one.shownFrom.daysTo(one.ended).forEach { goneDays.merge(it, 1, Int::plus) }
        val logs = HashMap<String, HashMap<LocalDate, JSONObject>>()
        for (row in book.list(Tasks.APP, "habit_day")) dayIn(row.payload.text("day"))?.let { logs.getOrPut(row.payload.text("habit")) { HashMap() }[it] = row.payload }
        habits = book.list(Tasks.APP, "habit").map { Habit(it, logs[it.id].orEmpty(), today) }
            .sortedWith(compareBy({ it.ended != null }, { it.start }, { it.name.lowercase() }))
        answers = book.list(Tasks.APP, "answer").mapNotNull { r -> dayIn(r.payload.text("day"))?.let { (it to r.payload.text("key")) to r.payload } }.toMap()
    }

    /** Read from the app it belongs to. When that app is not here, what was noted in Tasks counts. */
    fun pickDone(pick: Pick): Boolean = others.done(pick.app, pick.item, pick.kind, pick.day!!) ?: (pick.doneAt != null)

    fun ownOn(day: LocalDate): List<OwnTask> = byDay[day].orEmpty()
    fun goneOn(day: LocalDate): Int = goneDays[day] ?: 0

    /** The list of a day: what is open, and what was done. */
    fun entries(day: LocalDate): List<Entry> {
        val out = mutableListOf<Entry>()
        for (habit in habits) if (habit.dueOn(day)) {
            val done = habit.ticked(day)
            out += Entry("habit", habit, habit.title, Tasks.IMPORTANT, done, if (done) momentIn(habit.logs[day]?.text("at")) else null, "Habit")
        }
        for (task in ownOn(day)) out += Entry("task", task, task.title, task.priority(day), task.done == day, task.doneAt, "")
        for (pick in pickDays[day].orEmpty())
            out += Entry("pick", pick, pick.title, pick.priority, pickDone(pick), pick.doneAt, listOf(others.name(pick.app), pick.group).filter { it.isNotEmpty() }.joinToString(", "), pick.app)
        for (entry in out) answers[day to entry.key]?.let { entry.will = it.yes("will"); entry.by = if (it.yes("will")) momentIn(it.text("by")) else null }
        return out.sortedWith(ORDER)
    }

    /** What stood open yesterday, as long as the person has not closed that day. */
    fun forgotten(): List<Entry> {
        val day = today.minusDays(1)
        if (settings.checked == day.toString()) return emptyList()
        return entries(day).filter { !it.done && (it.thing as? OwnTask)?.done == null } +
            gone.filter { it.ended == day }.map { Entry("gone", it, it.title, Tasks.HIGH, false, null, "ran out yesterday") }
    }

    /** What the calendar tells about a day. */
    fun history(day: LocalDate): DayHistory {
        val entries = entries(day)
        val made = tasks.filter { it.made == day }.map { Triple(it.title, "", it.done) } + gone.filter { it.made == day }.map { Triple(it.title, "", null) } +
            entries.filter { it.kind == "pick" }.map { Triple(it.title, it.source, if (it.done) day else null) }
        fun broken(e: Entry) = e.habit != null && e.done && !e.habit!!.good(day)
        return DayHistory(made, entries.filter { it.done && !broken(it) },
            gone.filter { it.ended == day }.map { it.title } + tasks.filter { it.done == null && it.lastDay == day && day < today }.map { it.title },
            if (day < today) entries.filter { !it.done && it.kind != "task" || broken(it) } else emptyList())
    }

    /** (done, all) of one day. All is what stood in the list. */
    fun counts(day: LocalDate): Pair<Int, Int> {
        val entries = entries(day)
        return entries.count { it.done && it.habit?.good(day) != false } to entries.size + goneOn(day)
    }

    // ---- Balance ----

    private fun rest(day: LocalDate, one: (LocalDate) -> Pair<Int, Int>): Double? {
        val (done, all) = one(day)
        if (all > 0) return done.toDouble() / all
        val rows = (1L..6L).map { one(day.minusDays(it)) }
        val total = rows.sumOf { it.second }
        return if (total > 0) rows.sumOf { it.first }.toDouble() / total else null
    }

    /** Only what was made in Tasks. A day without a task rests on the six days before it. */
    fun fillTasks(day: LocalDate): Double? = rest(day) { d -> ownOn(d).let { rows -> rows.count { it.done == d } to rows.size + goneOn(d) } }
    fun fillHabits(category: String, day: LocalDate): Double? = rest(day) { d ->
        habits.filter { it.category.equals(category, true) && it.dueOn(d) }.let { rows -> rows.count { it.good(d) } to rows.size } }
}

// ---------- Changes ----------

/** Everything a person can do in Tasks. Nothing is written here: the result is what has to be written. */
internal class TasksActions(private val model: TasksModel, private val now: LocalDateTime = model.now) {
    private val today = model.today
    private fun change(kind: String, id: String, payload: JSONObject, deleted: Boolean = false) = Change(Tasks.APP, kind, id, payload, deleted)
    private fun tick(pick: Pick, day: LocalDate, on: Boolean) = listOfNotNull(model.others.tick(pick.app, pick.item, pick.kind, day, on, now))
    private fun habitDay(habit: Habit, day: LocalDate) = Tasks.fixed("habit:${habit.id}:$day")

    fun set(vararg changes: Pair<String, Any?>) = Act(listOf(change("settings", Tasks.fixed("settings"), model.saved.with(*changes))))

    /**
     * Once a day, and only after the newest data of the other devices is here: old tasks begin their three days, tasks
     * that ran out leave, and planned items of the chosen apps join. Ids are fixed, so it does not matter which device is first.
     */
    fun settle(isDeleted: (String) -> Boolean = { false }): List<Change> {
        val out = mutableListOf<Change>()
        var current = model
        if (model.settings.since == null) {
            val payload = model.saved.with("since" to today.toString())
            out += change("settings", Tasks.fixed("settings"), payload)
            val rows = Tasks.KINDS.associate { "${Tasks.APP}/$it" to if (it == "settings") listOf(Row(Tasks.fixed("settings"), payload)) else model.book.list(Tasks.APP, it) }
            current = TasksModel(Book(rows), model.others, model.now)
        }
        for (task in current.tasks.filter { it.expired(today) }) {
            out += change("gone", Tasks.fixed("gone:${task.id}"), json("title" to task.title, "start" to task.start.toString(), "made" to task.made.toString(),
                "shown_from" to task.shownFrom.toString(), "priority" to task.base))
            out += change("task", task.id, task.payload, true)
        }
        // A task that was finished on one device after another one had let it run out.
        for (task in current.tasks.filter { it.done != null }) current.gone.firstOrNull { it.id == Tasks.fixed("gone:${task.id}") }?.let { out += change("gone", it.id, it.payload, true) }
        for (app in model.settings.auto) out += addAll(app, today).changes.filter { !isDeleted(it.id) }
        return out
    }

    fun addTask(title: String, priority: Int = Tasks.MID, day: LocalDate? = null, id: String = UUID.randomUUID().toString()): Act? {
        val clean = Tasks.clean(title)
        if (clean.isEmpty()) return null
        return Act(listOf(change("task", id, json("title" to clean, "notes" to "", "priority" to priority, "status" to "todo",
            "due" to day?.takeIf { it > today }?.toString(), "finished_at" to null, "created_at" to stamp(now)))))
    }

    /** The priority the person sees. What a task gained by waiting is taken off again before it is saved. */
    fun setPriority(entry: Entry, priority: Int): Act {
        val before = entry.thing.payload
        val value = (entry.thing as? OwnTask)?.let { maxOf(0, priority - maxOf(0, it.age(today))) } ?: priority
        return Act(listOf(change(entry.kind, entry.thing.id, before.with("priority" to value))), listOf(change(entry.kind, entry.thing.id, before)))
    }

    fun finish(entry: Entry, day: LocalDate = today): Act {
        val before = entry.thing.payload
        val id = entry.thing.id
        return when (val thing = entry.thing) {
            is OwnTask -> Act(listOf(change("task", id, before.with("status" to "done", "finished_at" to stamp(now)))), listOf(change("task", id, before)))
            is Pick -> Act(listOf(change("pick", id, before.with("finished_at" to stamp(now)))) + tick(thing, day, true),
                listOf(change("pick", id, before.with("finished_at" to null))) + tick(thing, day, false))
            is Habit -> logHabit(thing, day, done = true)
            is GoneTask -> finishLate(entry)
        }
    }

    /** Takes back a tick of a habit or a pick. A finished task is never opened again, except with Undo. */
    fun untick(entry: Entry, day: LocalDate = today): Act? = when (val thing = entry.thing) {
        is Habit -> logHabit(thing, day, done = false)
        is Pick -> Act(listOf(change("pick", thing.id, thing.payload.with("finished_at" to null))) + tick(thing, day, false))
        else -> null
    }

    /** Ticks something for yesterday. */
    fun finishLate(entry: Entry, newId: String = UUID.randomUUID().toString()): Act {
        val day = today.minusDays(1)
        val moment = stamp(model.clock.ends(day).minusMinutes(1))
        val before = entry.thing.payload
        val id = entry.thing.id
        return when (val thing = entry.thing) {
            is GoneTask -> Act(
                listOf(change("gone", id, before, true), change("task", newId, json("title" to thing.title, "notes" to "", "priority" to (before.whole("priority")?.takeIf { it in 0..2 } ?: Tasks.MID),
                    "status" to "done", "due" to null, "finished_at" to moment, "created_at" to stamp(thing.made.atTime(12, 0)), "late" to true))),
                listOf(change("task", newId, json("title" to thing.title), true), change("gone", id, before)))
            is OwnTask -> Act(listOf(change("task", id, before.with("status" to "done", "finished_at" to moment, "late" to true))), listOf(change("task", id, before)))
            is Pick -> Act(listOf(change("pick", id, before.with("finished_at" to moment, "late" to true))) + tick(thing, day, true), listOf(change("pick", id, before)) + tick(thing, day, false))
            is Habit -> {
                val old = (thing.logs[day] ?: JSONObject()).with("habit" to id, "day" to day.toString(), "count" to thing.count(day))
                Act(listOf(change("habit_day", habitDay(thing, day), old.with("done" to true, "at" to null))), listOf(change("habit_day", habitDay(thing, day), old.with("done" to false))))
            }
        }
    }

    fun closeYesterday() = set("checked" to today.minusDays(1).toString())

    /** Takes a task or a pick off the list. Nothing happens in the other app. */
    fun remove(entry: Entry) = Act(listOf(change(entry.kind, entry.thing.id, entry.thing.payload, true)), listOf(change(entry.kind, entry.thing.id, entry.thing.payload)))

    fun addPick(item: OtherItem, day: LocalDate, priority: Int = Tasks.MID): Act {
        val id = Tasks.fixed("pick:${item.app}:${item.id}:$day")
        if (model.picks.any { it.id == id }) return Act(emptyList())
        val payload = json("app" to item.app, "item" to item.id, "kind" to item.kind, "title" to item.title, "group" to item.group, "day" to day.toString(),
            "priority" to priority, "created_at" to stamp(now), "finished_at" to null)
        return Act(listOf(change("pick", id, payload)), listOf(change("pick", id, payload, true)))
    }

    fun addAll(app: String, day: LocalDate): Act = model.others.items(day)
        .filter { it.app == app && it.due && !it.done && model.picks.none { p -> p.day == day && p.app == it.app && p.item == it.id } }
        .map { addPick(it, day) }.fold(Act(emptyList())) { all, one -> all + one }

    fun addHabit(name: String, mode: HabitMode, category: String, weekdays: List<Int>, amount: Int, unit: String, id: String = UUID.randomUUID().toString()) =
        Act(listOf(change("habit", id, json("name" to Tasks.clean(name), "mode" to mode.key, "category" to category, "weekdays" to JSONArray(weekdays), "amount" to amount,
            "unit" to Tasks.clean(unit), "start" to today.toString(), "created_at" to stamp(now), "ended" to null))))

    fun changeHabit(habit: Habit, vararg changes: Pair<String, Any?>) = Act(listOf(change("habit", habit.id, habit.payload.with(*changes))), listOf(change("habit", habit.id, habit.payload)))

    fun deleteHabit(habit: Habit): Act {
        val days = habit.logs.map { (day, payload) -> habitDay(habit, day) to payload }
        return Act(days.map { change("habit_day", it.first, it.second, true) } + change("habit", habit.id, habit.payload, true),
            listOf(change("habit", habit.id, habit.payload)) + days.map { change("habit_day", it.first, it.second) })
    }

    fun logHabit(habit: Habit, day: LocalDate, done: Boolean? = null, count: Int? = null): Act {
        val old = habit.logs[day]
        val fresh = (old ?: JSONObject()).with("habit" to habit.id, "day" to day.toString(), "done" to (done ?: (old?.yes("done") == true)),
            "count" to (count?.coerceAtLeast(0) ?: habit.count(day)), "at" to stamp(now))
        return Act(listOf(change("habit_day", habitDay(habit, day), fresh)), listOf(change("habit_day", habitDay(habit, day),
            old ?: json("habit" to habit.id, "day" to day.toString(), "done" to false, "count" to 0, "at" to null))))
    }

    /** A finish that reached the server after another device had let the task run out. [lost] is what was refused. */
    fun rescue(taskId: String, lost: JSONObject, newId: String = UUID.randomUUID().toString()): List<Change> {
        val gone = model.gone.firstOrNull { it.id == Tasks.fixed("gone:$taskId") } ?: return emptyList()
        return listOf(change("gone", gone.id, gone.payload, true), change("task", newId, lost))
    }
}
