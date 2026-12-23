package com.anchor.app.productivity

import com.anchor.app.docs.DocIds
import java.time.LocalDate
import org.json.JSONObject

/** An app's score for one day, with a short explanation such as "3 of 4 tasks". */
internal data class DayPart(val score: Double, val detail: String)

/** What a rule keeps of a record, so that large records are read only once. */
internal data class Digest(val type: String, val id: String, val value: Any)

/**
 * How one app scores a day, calculated only from synced records.
 * The app does not have to be installed on this phone, or exist for Android at all.
 */
internal interface ScoreRule {
    val appId: String
    val name: String
    val types: List<String>
    fun digest(type: String, id: String, payload: JSONObject): Any?
    fun days(records: List<Digest>): Map<LocalDate, DayPart>
}

internal fun dayOf(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

internal fun duration(seconds: Double): String {
    val minutes = (seconds / 60).toLong()
    return if (minutes < 60) "$minutes min" else if (minutes % 60 == 0L) "${minutes / 60} h" else "${minutes / 60} h ${minutes % 60} min"
}

internal object TaskScore : ScoreRule {
    override val appId = "task-tracker"
    override val name = "Tasks"
    override val types = listOf("task")
    override fun digest(type: String, id: String, payload: JSONObject): Any? =
        dayOf(if (payload.isNull("due")) null else payload.optString("due"))?.let { it to (payload.optString("status") == "done") }
    @Suppress("UNCHECKED_CAST")
    override fun days(records: List<Digest>) = records.map { it.value as Pair<LocalDate, Boolean> }.groupBy({ it.first }, { it.second })
        .mapValues { (_, done) -> val n = done.count { it }; DayPart(100.0 * n / done.size, "$n of ${done.size} ${if (done.size == 1) "task" else "tasks"}") }
}

internal object FocusScore : ScoreRule {
    private const val SETTINGS = "d5a888d3-d7c0-5f6c-8292-3cc51535a803"
    private class Day(val day: LocalDate, val focus: Map<String, Double>)
    override val appId = "focuslog"
    override val name = "FocusLog"
    override val types = listOf("day", "settings")
    override fun digest(type: String, id: String, payload: JSONObject): Any? {
        if (type == "settings") return if (id == SETTINGS) payload.optDouble("goal_hours", 8.0).takeIf { it > 0 } ?: 8.0 else null
        val apps = payload.optJSONObject("apps") ?: return null
        val focus = mutableMapOf<String, Double>()
        for (key in apps.keys()) {
            val app = apps.optJSONObject(key) ?: continue
            val seconds = app.optDouble("focus", 0.0)
            if (seconds > 0) focus.merge(app.optString("name").ifBlank { key }, seconds, Double::plus)
        }
        return Day(dayOf(payload.optString("day")) ?: return null, focus)
    }
    override fun days(records: List<Digest>): Map<LocalDate, DayPart> {
        val goal = records.firstNotNullOfOrNull { it.value as? Double } ?: 8.0
        val result = mutableMapOf<LocalDate, DayPart>()
        for ((day, list) in records.mapNotNull { it.value as? Day }.groupBy { it.day }) {
            val apps = mutableMapOf<String, Double>()
            list.forEach { one -> one.focus.forEach { (app, seconds) -> apps.merge(app, seconds, Double::plus) } }
            val total = apps.values.sum()
            if (total <= 0) continue
            val top = apps.entries.sortedByDescending { it.value }.take(3).joinToString(", ") { "${it.key} ${duration(it.value)}" }
            result[day] = DayPart((total / (goal * 3600) * 100).coerceAtMost(100.0), "${duration(total)} of ${duration(goal * 3600)} focus\n$top")
        }
        return result
    }
}

internal object WritingScore : ScoreRule {
    override val appId = "doc-writer"
    override val name = "Doc Writer"
    override val types = listOf("writing_day", "settings")
    override fun digest(type: String, id: String, payload: JSONObject): Any? =
        if (type == "settings") payload.optInt("daily_goal").takeIf { id == DocIds.settings && it > 0 }
        else dayOf(payload.optString("day"))?.let { it to payload.optInt("words") }
    override fun days(records: List<Digest>): Map<LocalDate, DayPart> {
        val goal = records.firstNotNullOfOrNull { it.value as? Int } ?: 300
        return records.mapNotNull { it.value as? Pair<*, *> }.groupBy({ it.first as LocalDate }, { it.second as Int })
            .mapValues { it.value.sum() }.filterValues { it > 0 }
            .mapValues { (_, words) -> DayPart((100.0 * words / goal).coerceAtMost(100.0), "$words of $goal words") }
    }
}

/**
 * Any other app, on any device, can write its own score: a record of type `day_score` under its own app id
 * with `day` (yyyy-mm-dd), `score` (0 to 100) and, if it likes, `detail` and `name`.
 */
internal class PublishedScore(override val appId: String, override val name: String) : ScoreRule {
    override val types = listOf(TYPE)
    override fun digest(type: String, id: String, payload: JSONObject): Any? {
        val score = payload.optDouble("score", Double.NaN)
        if (score.isNaN()) return null
        return (dayOf(payload.optString("day")) ?: return null) to DayPart(score.coerceIn(0.0, 100.0), payload.optString("detail").take(200))
    }
    override fun days(records: List<Digest>) = records.map { it.value as Pair<*, *> }.associate { it.first as LocalDate to it.second as DayPart }
    companion object { const val TYPE = "day_score" }
}
