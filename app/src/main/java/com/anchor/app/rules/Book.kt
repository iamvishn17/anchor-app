package com.anchor.app.rules

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

/*
 * The rules of the apps that ANCHOR for Windows also has. No Android code here, so they can be run beside the
 * Windows rules and compared. Payloads are never changed in place: a change makes a copy.
 */

internal class Row(val id: String, val payload: JSONObject)

/** Synced records of several apps, read once. */
internal class Book(private val rows: Map<String, List<Row>>) {
    fun list(app: String, kind: String): List<Row> = rows["$app/$kind"].orEmpty()
    fun has(app: String) = rows.any { it.value.isNotEmpty() && it.key.startsWith("$app/") }
    private val byId = HashMap<String, Map<String, JSONObject>>()
    fun map(app: String, kind: String): Map<String, JSONObject> = synchronized(byId) { byId.getOrPut("$app/$kind") { list(app, kind).associate { it.id to it.payload } } }
}

/** One record to write. */
internal class Change(val app: String, val kind: String, val id: String, val payload: JSONObject, val deleted: Boolean = false)

/** Something the person did, and what takes it back. */
internal class Act(val changes: List<Change>, val undo: List<Change> = emptyList()) {
    operator fun plus(other: Act) = Act(changes + other.changes, other.undo + undo)
}

/** Ids that every device works out the same way. */
internal object Ids {
    val SPACE: UUID = UUID.fromString("6f0f3b1e-2f55-5c0a-9f3e-8f6f1f0c7a11")
    fun of(text: String, space: UUID = SPACE): String {
        val head = ByteBuffer.allocate(16).putLong(space.mostSignificantBits).putLong(space.leastSignificantBits).array()
        val hash = MessageDigest.getInstance("SHA-1").digest(head + text.toByteArray(Charsets.UTF_8))
        hash[6] = ((hash[6].toInt() and 0x0f) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
        return ByteBuffer.wrap(hash, 0, 16).let { UUID(it.long, it.long).toString() }
    }
    fun tick(app: String, log: String, item: String, day: LocalDate) = of("$app:$log:$item:$day")
}

private val STAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
internal fun stamp(moment: LocalDateTime): String = moment.format(STAMP)

internal fun JSONObject.value(name: String): Any? = if (isNull(name)) null else opt(name)
internal fun JSONObject.text(name: String): String = value(name)?.toString().orEmpty()
internal fun JSONObject.whole(name: String): Int? = when (val v = value(name)) { is Int -> v; is Long -> v.toInt(); else -> null }
internal fun JSONObject.yes(name: String): Boolean = when (val v = value(name)) {
    null -> false; is Boolean -> v; is Number -> v.toDouble() != 0.0; is String -> v.isNotEmpty(); is JSONArray -> v.length() > 0; else -> true }
internal fun JSONObject.copy(): JSONObject = JSONObject().also { out -> keys().forEach { out.put(it, opt(it)) } }
internal fun JSONObject.with(vararg changes: Pair<String, Any?>): JSONObject = copy().also { out -> changes.forEach { (k, v) -> out.put(k, v ?: JSONObject.NULL) } }
internal fun json(vararg fields: Pair<String, Any?>): JSONObject = JSONObject().with(*fields)
internal fun JSONObject.wholes(name: String): List<Int>? = (value(name) as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { (a.opt(it) as? Int) } }
internal fun JSONObject.texts(name: String): List<String> = (value(name) as? JSONArray)?.let { a -> (0 until a.length()).mapNotNull { a.opt(it) as? String } }.orEmpty()

/** One line without double spaces, cut at [longest] letters. */
internal fun oneLine(text: String, longest: Int): String {
    val line = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
    return if (line.codePointCount(0, line.length) <= longest) line else line.substring(0, line.offsetByCodePoints(0, longest))
}

internal fun dayIn(text: String?): LocalDate? = text?.let { runCatching { LocalDate.parse(it.take(10)) }.getOrNull() }

/** A saved moment in local time. Times with an offset are turned into local ones. */
internal fun momentIn(text: String?): LocalDateTime? {
    if (text.isNullOrBlank()) return null
    val clean = text.replace(' ', 'T')
    return runCatching { LocalDateTime.parse(clean) }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(clean).atZoneSameInstant(ZoneId.systemDefault()).toLocalDateTime() }.getOrNull()
        ?: runCatching { LocalDate.parse(clean).atStartOfDay() }.getOrNull()
}

internal fun clockTime(text: String, other: String): LocalTime {
    fun read(t: String) = t.split(":").let { p -> runCatching { LocalTime.of(p[0].trim().toInt(), p[1].trim().toInt()) }.getOrNull() }
    return read(text) ?: read(other) ?: LocalTime.MIDNIGHT
}

/** 2 h 05 min */
internal fun spanText(minutes: Long): String = minutes.coerceAtLeast(0).let { if (it >= 60) "${it / 60} h ${"%02d".format(it % 60)} min" else "$it min" }
internal val LocalDate.weekday: Int get() = dayOfWeek.value - 1
internal fun LocalDate.daysTo(last: LocalDate): List<LocalDate> = generateSequence(this) { it.plusDays(1) }.takeWhile { it <= last }.toList()
