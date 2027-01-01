package com.anchor.app.rules

import java.time.LocalDate
import java.time.LocalDateTime
import org.json.JSONArray
import org.json.JSONObject

/** Attack Mode: three powers, small tasks under each, and one week that repeats. The same as `attack_mode/store.py`. */
internal object Attack {
    const val APP = "attack-mode"
    val KINDS = listOf("power", "task", "check", "day_note", "settings")
    /** Name, category and place in the graph colours. */
    val POWERS = listOf(Triple("Rich", "Work", 0), Triple("Muscular", "Health", 2), Triple("Intelligent", "Knowledge", 1))
    fun fixed(text: String) = Ids.of("$APP:$text")
    fun clean(text: String) = oneLine(text, 100)
    /** Empty means every day. */
    fun daysIn(payload: JSONObject, name: String) = payload.wholes(name).orEmpty().filter { it in 0..6 }.toSortedSet().toList().ifEmpty { (0..6).toList() }
}

internal class Power(val slot: Int, payload: JSONObject?) {
    val id = Attack.fixed("power:$slot")
    val name = Attack.clean(payload?.text("name").orEmpty()).ifEmpty { Attack.POWERS[slot].first }
    val category = (payload?.value("category") as? String)?.let(Attack::clean) ?: Attack.POWERS[slot].second
    val color = Attack.POWERS[slot].third
}

internal class AttackTask(row: Row, powers: Map<String, Power>) {
    val id = row.id
    val payload = row.payload
    val name = Attack.clean(payload.text("name"))
    val power = powers[payload.text("power")]
    val createdAt = payload.text("created_at")
    val created = dayIn(createdAt) ?: LocalDate.MIN
    val archived = payload.yes("archived")
    val ended = dayIn(payload.text("archived_on"))
    val weekdays = Attack.daysIn(payload, "weekdays")
    val place = (payload.value("place") as? Number)?.toDouble() ?: 0.0
    /** First day and weekdays, oldest first. A change of plan never touches the weeks before it. */
    val plans = (payload.value("plans") as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it) } }.orEmpty()
        .mapNotNull { p -> dayIn(p.text("from"))?.let { it to Attack.daysIn(p, "days") } }.sortedBy { it.first }
    val ticks = HashSet<LocalDate>()

    fun daysOn(day: LocalDate) = plans.lastOrNull { it.first <= day }?.second ?: plans.firstOrNull()?.second ?: weekdays
    fun dueOn(day: LocalDate) = day >= created && day.weekday in daysOn(day) && (!archived || (ended != null && day < ended))
}

internal class AttackModel(book: Book) {
    val powers = book.map(Attack.APP, "power").let { rows -> (0..2).map { Power(it, rows[Attack.fixed("power:$it")]) } }
    val all: List<AttackTask>
    val notes: Map<LocalDate, String>
    val target = book.list(Attack.APP, "settings").firstOrNull()?.payload?.whole("target")?.takeIf { it in 10..100 } ?: 50
    private val days = HashMap<LocalDate, List<Pair<Int, Int>>>()

    init {
        val byId = powers.associateBy { it.id }
        all = book.list(Attack.APP, "task").map { AttackTask(it, byId) }.sortedWith(compareBy({ it.place }, { it.createdAt }, { it.id })).filter { it.power != null && it.name.isNotEmpty() }
        val known = all.associateBy { it.id }
        for (row in book.list(Attack.APP, "check")) if (row.payload.value("done") == true) dayIn(row.payload.text("day"))?.let { known[row.payload.text("item")]?.ticks?.add(it) }
        notes = book.list(Attack.APP, "day_note").mapNotNull { r -> dayIn(r.payload.text("day"))?.let { it to r.payload.text("note") } }.filter { it.second.isNotBlank() }.toMap()
    }

    /** The tasks of one power on one day, with the ones that were done although nobody planned them. */
    fun on(day: LocalDate, slot: Int) = all.filter { it.power!!.slot == slot && (it.dueOn(day) || day in it.ticks) }

    /** (done, planned) of the three powers. */
    fun day(day: LocalDate): List<Pair<Int, Int>> = synchronized(days) { days.getOrPut(day) {
        (0..2).map { slot -> on(day, slot).let { rows -> rows.count { day in it.ticks } to rows.size } } } }
    fun counts(day: LocalDate) = day(day).let { rows -> rows.sumOf { it.first } to rows.sumOf { it.second } }
    fun used(slot: Int) = all.any { !it.archived && it.power!!.slot == slot }

    fun firstWeek(today: LocalDate): LocalDate = (all.mapNotNull { t -> t.created.takeIf { it > LocalDate.MIN } } + all.flatMap { it.ticks }).minOrNull()
        ?.let { minOf(monday(it), monday(today)) } ?: monday(today)

    /** How full one power is on a day. A day without a task rests on the six days before it. */
    fun fill(slot: Int, day: LocalDate): Double? {
        val (done, planned) = day(day)[slot]
        if (planned > 0) return done.toDouble() / planned
        val rows = (1L..6L).map { day(day.minusDays(it))[slot] }
        val total = rows.sumOf { it.second }
        return if (total > 0) rows.sumOf { it.first }.toDouble() / total else null
    }

    fun tick(task: AttackTask, day: LocalDate, on: Boolean, now: LocalDateTime) = Change(Attack.APP, "check", Ids.tick(Attack.APP, "check", task.id, day),
        json("item" to task.id, "day" to day.toString(), "done" to on, "at" to stamp(now)))
    fun note(day: LocalDate, text: String) = Change(Attack.APP, "day_note", Attack.fixed("note:$day"), json("day" to day.toString(), "note" to text.trim().take(400)))
}

internal fun monday(day: LocalDate): LocalDate = day.minusDays(day.weekday.toLong())
