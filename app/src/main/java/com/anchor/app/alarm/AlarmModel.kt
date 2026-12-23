package com.anchor.app.alarm

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import org.json.JSONArray
import org.json.JSONObject

/** The rules of Wake Alarm. No Android code here. The Windows app follows the same ones, see docs/WAKE-ALARM.md. */
internal object AlarmRules {
    const val APP = "wake-alarm"
    const val MINUTE = 60_000L
    const val SNOOZE = 15 * MINUTE
    /** Ringing without anybody touching the phone: rest a little, so that the battery lasts. */
    const val RING_AT_MOST = 30 * MINUTE
    const val REST = 5 * MINUTE
    /** After this the alarm gives up and the day counts as missed. */
    const val GIVE_UP = 4 * 60 * MINUTE
    /** A phone that was off starts to ring late, but not later than this. */
    const val LATE = 2 * 60 * MINUTE
    private const val LETTERS = "ABCDEFGHJKLMNPQRSTUVWXYZ"      // without I and O, which look like 1 and 0
    private val NS = UUID.fromString("b3d0c1f4-6a57-4e0c-9b1e-2f7a5c8d4e60")

    fun id(text: String): String {
        val ns = ByteBuffer.allocate(16).putLong(NS.mostSignificantBits).putLong(NS.leastSignificantBits).array()
        val hash = MessageDigest.getInstance("SHA-1").digest(ns + text.toByteArray(Charsets.UTF_8))
        hash[6] = ((hash[6].toInt() and 0x0f) or 0x50).toByte()
        hash[8] = ((hash[8].toInt() and 0x3f) or 0x80).toByte()
        return ByteBuffer.wrap(hash, 0, 16).let { UUID(it.long, it.long).toString() }
    }
    val settingsId = id("settings")
    fun wakeId(day: String, alarm: String, device: String) = id("wake:$day:$alarm:$device")

    /** The six letters of one alarm on one day. Both devices calculate them, so no internet is needed in the morning. */
    fun key(secret: String, day: String, alarm: String): String {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")) }
        val hash = mac.doFinal("key:$day:$alarm".toByteArray(Charsets.UTF_8))
        return (0 until 6).map { LETTERS[(hash[it].toInt() and 0xff) % LETTERS.length] }.joinToString("")
    }
    fun clean(typed: String) = typed.uppercase().filter { it in 'A'..'Z' }.take(6)
}

internal data class AlarmSpec(
    val id: String, val name: String, val hour: Int, val minute: Int, val weekdays: Set<Int>, val date: String?, val enabled: Boolean,
    val device: String, val sound: String, val soundName: String, val volume: Int, val vibrate: Boolean
) {
    val clock get() = "%02d:%02d".format(hour, minute)
    fun rings(day: LocalDate) = enabled && if (weekdays.isEmpty()) date == day.toString() else day.dayOfWeek.value - 1 in weekdays
    private fun at(day: LocalDate) = LocalDateTime.of(day, LocalTime.of(hour, minute))

    /** The first time after [now] that it rings. */
    fun next(now: LocalDateTime): LocalDateTime? = (0L..7L).map { now.toLocalDate().plusDays(it) }.filter(::rings).map(::at).firstOrNull { it > now }
    /** The last time up to and including [now] that it should have rung. */
    fun last(now: LocalDateTime): LocalDateTime? = (0L..7L).map { now.toLocalDate().minusDays(it) }.filter(::rings).map(::at).firstOrNull { it <= now }

    fun toJson(old: JSONObject = JSONObject()): JSONObject = old.put("name", name).put("time", clock).put("weekdays", JSONArray(weekdays.sorted()))
        .put("date", date ?: JSONObject.NULL).put("enabled", enabled).put("device", device).put("sound", sound).put("sound_name", soundName)
        .put("volume", volume).put("vibrate", vibrate)

    companion object {
        fun read(id: String, json: JSONObject): AlarmSpec? {
            val time = Regex("^(\\d{1,2}):(\\d{2})").find(json.optString("time")) ?: return null
            val hour = time.groupValues[1].toInt()
            val minute = time.groupValues[2].toInt()
            if (hour > 23 || minute > 59) return null
            val days = json.optJSONArray("weekdays") ?: JSONArray()
            return AlarmSpec(id, json.optString("name"), hour, minute, (0 until days.length()).map { days.optInt(it, -1) }.filter { it in 0..6 }.toSet(),
                if (json.isNull("date")) null else json.optString("date").ifBlank { null }, json.optBoolean("enabled", true), json.optString("device"),
                json.optString("sound"), json.optString("sound_name"), json.optInt("volume", 90).coerceIn(30, 100), json.optBoolean("vibrate", true))
        }
    }
}

internal enum class Phase { RINGING, SNOOZED }

/** The alarm of this morning, from its first sound to the key. Times are milliseconds. */
internal data class ActiveAlarm(
    val alarm: AlarmSpec, val day: String, val scheduled: Long, val phase: Phase, val since: Long, val until: Long, val beat: Long,
    val rings: List<Pair<Long, Long>>, val off: List<Pair<Long, Long>>, val snoozes: Int, val tries: Int, val test: Boolean
) {
    fun ringSeconds(now: Long) = (rings.sumOf { it.second - it.first } + if (phase == Phase.RINGING) (now - since).coerceAtLeast(0) else 0) / 1000
    private fun closed(now: Long) = if (phase == Phase.RINGING) copy(rings = rings + (since to now)) else this

    fun snooze(now: Long, byPerson: Boolean = true): ActiveAlarm = if (phase == Phase.SNOOZED) this else
        closed(now).copy(phase = Phase.SNOOZED, since = now, until = now + if (byPerson) AlarmRules.SNOOZE else AlarmRules.REST, beat = now, snoozes = snoozes + if (byPerson) 1 else 0)
    fun ring(now: Long) = if (phase == Phase.RINGING) this else copy(phase = Phase.RINGING, since = now, until = 0, beat = now)
    fun alive(now: Long) = copy(beat = now)
    /** The phone was switched off or its battery was empty between the last sign of life and now. */
    fun poweredOn(now: Long): ActiveAlarm = closed(beat).copy(off = off + (beat to now), phase = Phase.SNOOZED, since = now, until = now, beat = now)
    fun over(now: Long) = now - scheduled >= AlarmRules.GIVE_UP

    /** What the graphs on the PC are drawn from. */
    fun report(now: Long, result: String, deviceName: String): JSONObject {
        val end = closed(now)
        fun pairs(list: List<Pair<Long, Long>>) = JSONArray().apply { list.forEach { put(JSONArray().put(it.first).put(it.second)) } }
        return JSONObject().put("v", 1).put("day", day).put("alarm", alarm.id).put("alarm_name", alarm.name).put("alarm_time", alarm.clock).put("scheduled_at", scheduled)
            .put("first_ring_at", end.rings.firstOrNull()?.first ?: JSONObject.NULL).put("stopped_at", if (result == "stopped" || result == "gave_up") now else JSONObject.NULL)
            .put("result", result).put("ring_seconds", end.rings.sumOf { it.second - it.first } / 1000).put("snoozes", snoozes).put("wrong_keys", tries)
            .put("rings", pairs(end.rings.takeLast(60))).put("off", pairs(off.takeLast(30))).put("device", alarm.device).put("device_name", deviceName)
    }

    fun toJson(): JSONObject {
        fun pairs(list: List<Pair<Long, Long>>) = JSONArray().apply { list.forEach { put(JSONArray().put(it.first).put(it.second)) } }
        return JSONObject().put("id", alarm.id).put("alarm", alarm.toJson()).put("day", day).put("scheduled", scheduled).put("phase", phase.name).put("since", since).put("until", until)
            .put("beat", beat).put("rings", pairs(rings)).put("off", pairs(off)).put("snoozes", snoozes).put("tries", tries).put("test", test)
    }

    companion object {
        fun start(alarm: AlarmSpec, scheduled: Long, day: String, now: Long, test: Boolean = false) = ActiveAlarm(alarm, day, scheduled, Phase.RINGING, now, 0, now, emptyList(),
            // A start much later than planned means that the phone was off at the time of the alarm.
            if (now - scheduled > 3 * AlarmRules.MINUTE) listOf(scheduled to now) else emptyList(), 0, 0, test)

        fun read(json: JSONObject): ActiveAlarm? = runCatching {
            fun pairs(name: String) = json.getJSONArray(name).let { a -> (0 until a.length()).map { a.getJSONArray(it).getLong(0) to a.getJSONArray(it).getLong(1) } }
            ActiveAlarm(AlarmSpec.read(json.getString("id"), json.getJSONObject("alarm"))!!, json.getString("day"), json.getLong("scheduled"), Phase.valueOf(json.getString("phase")),
                json.getLong("since"), json.getLong("until"), json.getLong("beat"), pairs("rings"), pairs("off"), json.getInt("snoozes"), json.getInt("tries"), json.getBoolean("test"))
        }.getOrNull()
    }
}
