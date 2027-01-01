package com.anchor.app.kit

import android.content.Context
import com.anchor.app.InstalledApp
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.productivity.DayPart
import com.anchor.app.productivity.Digest
import com.anchor.app.productivity.ScoreRule
import com.anchor.app.productivity.dayOf
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * The app kit: an app described in the `android/app.json` of its package, with `"kit": 1`.
 * ANCHOR draws it with its own pieces. No code from the package is ever run.
 * The format is described in docs/ANCHOR-APP-KIT.md.
 */
internal data class KitField(
    val id: String, val label: String, val type: String, val options: List<String>, val required: Boolean,
    val default: Any?, val unit: String, val of: String
)

internal data class KitRecord(val type: String, val label: String, val title: String, val fields: List<KitField>)
internal data class KitScreen(val id: String, val title: String, val blocks: List<JSONObject>)
internal data class KitWidget(val id: String, val title: String, val description: String, val surface: String, val blocks: List<JSONObject>)

internal data class KitRow(val type: String, val id: String, val data: JSONObject)

internal class KitDefinition(
    val appId: String, val name: String, val records: Map<String, KitRecord>, val screens: List<KitScreen>,
    val widgets: List<KitWidget>, private val scoreSpec: JSONObject?,
    /** What this app fills in Balance. */
    val balance: List<com.anchor.app.rules.Part> = emptyList()
) {
    val score: ScoreRule? = scoreSpec?.let { KitScore(this, it) }

    companion object {
        const val VERSION = 1
        val FIELD_TYPES = setOf("text", "note", "number", "choice", "date", "time", "bool", "weekdays", "ref")
        val BLOCKS = setOf("text", "add", "list", "checklist", "value", "bars", "timer", "group")
        private val cache = ConcurrentHashMap<String, KitDefinition>()

        fun load(context: Context, app: InstalledApp): KitDefinition? {
            if (!app.androidSupport) return null
            val key = "${app.id}/${app.version}/${app.sha256}"
            cache[key]?.let { return it }
            val file = File(context.filesDir, "extensions/${app.id}/${app.version}/android/app.json")
            return runCatching { read(JSONObject(file.readText()), app.id, app.name) }.getOrNull()?.also { cache[key] = it }
        }

        /** Null when this is not a kit app, or needs a newer kit than this one. */
        fun read(json: JSONObject, appId: String, name: String): KitDefinition? {
            if (json.optInt("kit") !in 1..VERSION || json.optString("app_id") != appId) return null
            val records = json.optJSONObject("records")?.let { all ->
                all.keys().asSequence().filter { it.matches(Regex("[a-z][a-z0-9_]{0,47}")) }.associateWith { type ->
                    val spec = all.getJSONObject(type)
                    val fields = objects(spec.optJSONArray("fields")).mapNotNull { f ->
                        val id = f.optString("id")
                        if (id.isBlank() || f.optString("type", "text") !in FIELD_TYPES) null else KitField(
                            id, f.optString("label").ifBlank { id.replaceFirstChar(Char::uppercase) }, f.optString("type", "text"),
                            texts(f.optJSONArray("options")), f.optBoolean("required"), f.opt("default"), f.optString("unit"), f.optString("of"))
                    }
                    KitRecord(type, spec.optString("label").ifBlank { type.replace('_', ' ').replaceFirstChar(Char::uppercase) },
                        spec.optString("title").ifBlank { fields.firstOrNull()?.let { "{${it.id}}" }.orEmpty() }, fields)
                }
            }.orEmpty()
            val screens = objects(json.optJSONArray("screens")).map { s ->
                KitScreen(s.optString("id"), s.optString("title").ifBlank { name }, blocks(s)) }.filter { it.blocks.isNotEmpty() }
            if (screens.isEmpty()) return null
            val widgets = objects(json.optJSONArray("widgets")).map { w ->
                KitWidget(w.optString("id"), w.optString("title"), w.optString("description"), w.optString("surface", "dashboard"), blocks(w))
            }.filter { it.id.isNotBlank() && it.blocks.isNotEmpty() }
            val balance = objects(json.optJSONArray("balance")).mapNotNull { b -> b.optString("part").takeIf { it.isNotBlank() }?.let {
                com.anchor.app.rules.Part("$appId:$it", if (it == "main") "" else b.optString("label"), texts(b.optJSONArray("categories")), b.optString("rule"), b.optInt("per_week", 7).coerceIn(1, 7)) } }
            return KitDefinition(appId, name, records, screens, widgets, json.optJSONObject("score"), balance)
        }

        private fun blocks(owner: JSONObject) = objects(owner.optJSONArray("blocks"))
        fun objects(array: JSONArray?) = if (array == null) emptyList() else (0 until array.length()).mapNotNull { array.optJSONObject(it) }
        fun texts(array: JSONArray?) = if (array == null) emptyList() else (0 until array.length()).map { array.optString(it) }
    }
}

/** Calculations of the kit. No Android code, so every rule can be tested by itself. */
internal object KitMath {
    private val NAMESPACE = UUID.fromString("6f0f3b1e-2f55-5c0a-9f3e-8f6f1f0c7a11")

    /** The id of an item's tick on a day. It is the same on every device, so two ticks never become two records. */
    fun tickId(appId: String, log: String, item: String, day: LocalDate): String {
        val ns = ByteBuffer.allocate(16).putLong(NAMESPACE.mostSignificantBits).putLong(NAMESPACE.leastSignificantBits).array()
        val hash = MessageDigest.getInstance("SHA-1").digest(ns + "$appId:$log:$item:$day".toByteArray(Charsets.UTF_8))
        hash[6] = ((hash[6].toInt() and 0x0f) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
        val bytes = ByteBuffer.wrap(hash, 0, 16)
        return UUID(bytes.long, bytes.long).toString()
    }

    fun show(value: Any?): String = when (value) {
        null, JSONObject.NULL -> ""
        is Number -> value.toDouble().let { if (it % 1.0 == 0.0) it.toLong().toString() else String.format(java.util.Locale.US, "%.2f", it).trimEnd('0') }
        is Boolean -> if (value) "Yes" else "No"
        else -> value.toString()
    }

    /** Fills "{field}" with a record's values. */
    fun fill(template: String, data: JSONObject): String =
        Regex("\\{([A-Za-z0-9_]+)\\}").replace(template) { show(data.opt(it.groupValues[1])) }.trim()

    fun matches(where: JSONObject?, data: JSONObject, today: LocalDate): Boolean = where == null || where.keys().asSequence().all { key ->
        val wanted = where.opt(key)
        val value = if (data.isNull(key)) null else data.opt(key)
        when {
            wanted is JSONArray -> (0 until wanted.length()).any { show(wanted.opt(it)) == show(value) }
            wanted == "today" -> show(value).take(10) == today.toString()
            wanted == "" || wanted == JSONObject.NULL -> value == null || value == ""
            wanted is Boolean -> (value == true) == wanted
            else -> show(value) == show(wanted)
        }
    }

    /** count, sum, avg, max, min, last or streak of the records that match, in the last [days] days when given. */
    fun value(spec: JSONObject, rows: List<KitRow>, today: LocalDate, only: LocalDate? = null): Double? {
        val dayField = spec.optString("day_field", "day")
        val field = spec.optString("field")
        val days = spec.optInt("days")
        val list = rows.filter { it.type == spec.optString("record") && matches(spec.optJSONObject("where"), it.data, today) }
            .map { dayOf(it.data.optString(dayField)) to it.data }
            .filter { (day, _) -> only?.let { day == it } ?: (days <= 0 || (day != null && day > today.minusDays(days.toLong()) && day <= today)) }
        val numbers = list.mapNotNull { (_, data) -> (data.opt(field) as? Number)?.toDouble() ?: data.optString(field).toDoubleOrNull() }
        return when (spec.optString("op", "count")) {
            "sum" -> numbers.sum()
            "avg" -> numbers.takeIf { it.isNotEmpty() }?.average()
            "max" -> numbers.maxOrNull()
            "min" -> numbers.minOrNull()
            "last" -> list.filter { it.first != null }.maxByOrNull { it.first!! }?.second?.let { (it.opt(field) as? Number)?.toDouble() }
            "streak" -> streak(list.mapNotNull { it.first }.toSet(), today).toDouble()
            else -> list.size.toDouble()
        }
    }

    /** Days in a row up to today. Today itself may still be open. */
    fun streak(days: Set<LocalDate>, today: LocalDate, due: (LocalDate) -> Boolean = { true }): Int {
        var count = 0
        var day = today
        repeat(3660) {
            if (day in days) count++ else if (due(day) && day != today) return count
            day = day.minusDays(1)
        }
        return count
    }

    /** Whether an item of a checklist belongs to a day: its weekdays (Monday is 0), its first day and "archived". */
    fun due(item: JSONObject, day: LocalDate): Boolean {
        if (item.optBoolean("archived")) return false
        val days = item.optJSONArray("weekdays")
        if (days != null && days.length() in 1..6 && (0 until days.length()).none { days.optInt(it, -1) == day.dayOfWeek.value - 1 }) return false
        val start = dayOf(item.optString("created_at").ifBlank { item.optString("start") })
        return start == null || day >= start
    }

    fun ticks(rows: List<KitRow>, log: String): Map<String, Set<LocalDate>> = rows.filter { it.type == log && it.data.optBoolean("done", true) }
        .mapNotNull { row -> dayOf(row.data.optString("day"))?.let { row.data.optString("item") to it } }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }

    fun row(record: RecordEntity): KitRow? = runCatching { KitRow(record.recordType, record.id, JSONObject(record.payloadJson)) }.getOrNull()
}

/** `{"type":"checklist","items":…,"log":…}` or `{"type":"goal","value":{…},"goal":n}`. */
private class KitScore(private val app: KitDefinition, private val spec: JSONObject) : ScoreRule {
    override val appId = app.appId
    override val name = app.name
    override val types: List<String> = (if (spec.optString("type") == "checklist") listOf(spec.optString("items"), spec.optString("log"))
        else listOf(spec.optJSONObject("value")?.optString("record").orEmpty())).filter { it in app.records || it == spec.optString("log") }
    override fun digest(type: String, id: String, payload: JSONObject): Any = KitRow(type, id, payload)
    override fun days(records: List<Digest>): Map<LocalDate, DayPart> {
        val rows = records.map { it.value as KitRow }
        val today = LocalDate.now()
        val result = mutableMapOf<LocalDate, DayPart>()
        if (spec.optString("type") == "checklist") {
            val items = rows.filter { it.type == spec.optString("items") }
            val ticks = KitMath.ticks(rows, spec.optString("log"))
            for (back in 0L..365L) {
                val day = today.minusDays(back)
                val due = items.filter { KitMath.due(it.data, day) }
                if (due.isEmpty()) continue
                val done = due.count { day in ticks[it.id].orEmpty() }
                result[day] = DayPart(100.0 * done / due.size, "$done of ${due.size} done")
            }
        } else {
            val value = spec.optJSONObject("value") ?: return emptyMap()
            val goal = spec.optDouble("goal", 0.0).takeIf { it > 0 } ?: return emptyMap()
            val days = rows.mapNotNull { dayOf(it.data.optString(value.optString("day_field", "day"))) }.toSet()
            for (day in days) {
                val number = KitMath.value(value, rows, today, day) ?: continue
                result[day] = DayPart((100 * number / goal).coerceIn(0.0, 100.0), "${KitMath.show(number)} of ${KitMath.show(goal)} ${spec.optString("unit")}".trim())
            }
        }
        return result
    }
}
