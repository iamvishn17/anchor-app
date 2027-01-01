package com.anchor.app.alarm

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.UserManager
import android.provider.OpenableColumns
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.sync.AnchorSyncScheduler
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Knows when to ring and what is ringing. It keeps its own small copy of the alarms in storage that can be read
 * before the phone is unlocked, so an alarm also works after the phone restarted in the night.
 */
internal class AlarmEngine private constructor(context: Context) {
    private val app = context.applicationContext ?: context
    private val safe: Context = context.createDeviceProtectedStorageContext()
    private val prefs = safe.getSharedPreferences("wake_alarm", Context.MODE_PRIVATE)
    private val sounds = File(safe.filesDir, "alarm-sounds")
    private val zone get() = ZoneId.systemDefault()
    private val state = MutableStateFlow(prefs.getString("active", null)?.let { ActiveAlarm.read(JSONObject(it)) })
    val active: StateFlow<ActiveAlarm?> = state

    private fun setActive(value: ActiveAlarm?) {
        state.value = value
        prefs.edit().apply { if (value == null) remove("active") else putString("active", value.toJson().toString()) }.commit()
    }

    // ---------- the alarms of this device ----------

    private fun alarms(): List<AlarmSpec> = runCatching { JSONArray(prefs.getString("alarms", "[]")) }.getOrDefault(JSONArray())
        .let { a -> (0 until a.length()).mapNotNull { i -> a.optJSONObject(i)?.let { AlarmSpec.read(it.optString("id"), it) } } }

    /** Takes over the alarms of the account. Called after every change and every sync. */
    @Synchronized fun arm(alarms: List<AlarmSpec>, secret: String?) {
        val list = JSONArray().apply { alarms.forEach { put(it.toJson().put("id", it.id)) } }.toString()
        val edit = prefs.edit()
        if (list != prefs.getString("alarms", "[]")) edit.putString("alarms", list).putLong("checked", System.currentTimeMillis())
        if (secret != null) {
            // The last few secrets stay valid: two devices may each have made one before they met.
            val known = (listOf(secret) + secrets()).distinct().take(3)
            edit.putString("secrets", JSONArray(known).toString())
        }
        edit.commit()
        schedule()
    }
    private fun secrets() = JSONArray(prefs.getString("secrets", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } }

    /** After signing out or uninstalling the app nothing may ring any more. */
    @Synchronized fun clear() {
        prefs.edit().clear().commit(); state.value = null
        sounds.deleteRecursively(); schedule(); app.stopService(Intent(app, AlarmService::class.java))
    }

    fun next(now: Long = System.currentTimeMillis()): Pair<AlarmSpec, Long>? {
        val from = Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()
        return alarms().mapNotNull { alarm -> alarm.next(from)?.let { alarm to millis(it) } }.minByOrNull { it.second }
    }
    private fun millis(time: LocalDateTime) = time.atZone(zone).toInstant().toEpochMilli()

    private fun schedule() {
        val manager = app.getSystemService(AlarmManager::class.java)
        val tick = PendingIntent.getBroadcast(app, 71, Intent(app, AlarmReceiver::class.java).setAction(TICK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val now = System.currentTimeMillis()
        val running = state.value
        val times = listOfNotNull(next(now)?.second, running?.let { if (it.phase == Phase.SNOOZED) maxOf(it.until, now + 500) else now + 10 * AlarmRules.MINUTE })
        val at = times.minOrNull() ?: run { manager.cancel(tick); return }
        val show = PendingIntent.getActivity(app, 72, app.packageManager.getLaunchIntentForPackage(app.packageName) ?: Intent(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        // Runs at the exact minute, also when the phone sleeps, and shows the alarm symbol in the status bar.
        try { manager.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), tick) }
        catch (_: SecurityException) { manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tick) }
    }

    // ---------- what happens ----------

    /** Something may be due: an alarm, the end of a snooze, or the phone was just switched on. */
    @Synchronized fun check(booted: Boolean = false, now: Long = System.currentTimeMillis()) {
        var running = state.value
        if (running != null && booted) running = running.poweredOn(now)
        if (running != null && running.over(now)) { finish(running, if (booted || running.off.isNotEmpty()) "power_off" else "missed", now); running = null }
        if (running == null) {
            val from = prefs.getLong("checked", now)
            val clock = Instant.ofEpochMilli(now).atZone(zone).toLocalDateTime()
            val due = alarms().mapNotNull { alarm -> alarm.last(clock)?.let { Triple(alarm, millis(it), it.toLocalDate().toString()) } }
                .filter { it.second in (from + 1)..now }.sortedByDescending { it.second }
            due.firstOrNull()?.let { (alarm, at, day) ->
                val started = ActiveAlarm.start(alarm, at, day, now)
                if (now - at <= AlarmRules.LATE) running = started
                else queue(started.copy(rings = emptyList(), phase = Phase.SNOOZED).report(now, "power_off", deviceName()))
            }
        } else if (running!!.phase == Phase.SNOOZED && now >= running!!.until) running = running!!.ring(now)
        prefs.edit().putLong("checked", now).commit()
        setActive(running)
        running?.let { queue(it.report(now, if (it.phase == Phase.RINGING) "ringing" else "snoozed", deviceName())) }
        schedule()
        if (running?.phase == Phase.RINGING) startService()
        flushSoon()
    }

    @Synchronized fun startTest(alarm: AlarmSpec) {
        if (state.value != null) return
        val now = System.currentTimeMillis()
        setActive(ActiveAlarm.start(alarm, now, "test", now, test = true)); startService()
    }

    private fun startService() = app.startForegroundService(Intent(app, AlarmService::class.java))

    @Synchronized fun snooze(byPerson: Boolean = true) {
        val running = state.value ?: return
        val now = System.currentTimeMillis()
        val next = running.snooze(now, byPerson)
        setActive(next); report(next, now, "snoozed"); schedule(); flushSoon()
    }

    /** A sign of life while ringing. Returns false when it has to be quiet for a while. */
    @Synchronized fun beat(): Boolean {
        val running = state.value ?: return false
        if (running.phase != Phase.RINGING) return false
        val now = System.currentTimeMillis()
        if (running.over(now)) { finish(running, "missed", now); setActive(null); schedule(); flushSoon(); return false }
        if (now - running.since >= AlarmRules.RING_AT_MOST) { snooze(byPerson = false); return false }
        if (now - running.beat >= 20_000) setActive(running.alive(now))
        return true
    }

    fun wantedKeys(running: ActiveAlarm) = secrets().map { AlarmRules.key(it, running.day, running.alarm.id) }

    /** True when the key was right and today's alarm is over. */
    @Synchronized fun tryKey(typed: String): Boolean {
        val running = state.value ?: return true
        if (AlarmRules.clean(typed) in wantedKeys(running)) { end(running, "stopped"); return true }
        setActive(running.copy(tries = running.tries + 1))
        return false
    }

    @Synchronized fun giveUp() { state.value?.let { end(it, "gave_up") } }

    private fun end(running: ActiveAlarm, result: String) {
        finish(running, result, System.currentTimeMillis()); setActive(null); schedule(); flushSoon()
    }
    private fun finish(running: ActiveAlarm, result: String, now: Long) = report(running, now, result)
    private fun report(running: ActiveAlarm, now: Long, result: String) { if (!running.test) queue(running.report(now, result, deviceName())) }

    // ---------- reports for the account ----------

    /** Reports wait here until the phone is unlocked and the database can be opened. */
    private fun queue(report: JSONObject) {
        if (report.optString("day") == "test") return
        val all = JSONObject(prefs.getString("reports", "{}")!!)
        all.put(AlarmRules.wakeId(report.getString("day"), report.getString("alarm"), report.getString("device")), report)
        prefs.edit().putString("reports", all.toString()).commit()
    }
    private fun flushSoon() { SCOPE.launch { runCatching { if (app.getSystemService(UserManager::class.java).isUserUnlocked) flush(AnchorDatabase.get(app).dao()) } } }

    suspend fun flush(dao: AnchorDao) = LOCK.withLock {
        val all = JSONObject(prefs.getString("reports", "{}")!!)
        if (all.length() == 0) return@withLock
        for (id in all.keys().asSequence().toList()) {
            val report = all.getJSONObject(id)
            dao.saveLocalChange(RecordEntity(AlarmRules.APP, "wake", id, report.toString(), System.currentTimeMillis()), "upsert")
            synchronized(this) {
                val now = JSONObject(prefs.getString("reports", "{}")!!)
                if (now.optJSONObject(id)?.toString() == report.toString()) { now.remove(id); prefs.edit().putString("reports", now.toString()).commit() }
            }
        }
        AnchorSyncScheduler.runNow(app)
    }

    // ---------- music ----------

    fun soundFile(name: String): File? = File(sounds, name).takeIf { name.matches(Regex("[0-9a-f]{40}")) && it.isFile }

    /** Copies the music into the app, so the alarm still has it when the original is moved or deleted. */
    fun addSound(uri: Uri): Pair<String, String> {
        sounds.mkdirs()
        val temp = File(sounds, "new")
        val digest = MessageDigest.getInstance("SHA-1")
        var total = 0L
        app.contentResolver.openInputStream(uri)?.use { input -> temp.outputStream().use { output ->
            val buffer = ByteArray(32_768)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                require(total <= 80L * 1024 * 1024) { "This file is larger than 80 MB. Choose a shorter one." }
                digest.update(buffer, 0, read); output.write(buffer, 0, read)
            }
        } } ?: throw IllegalArgumentException("The file could not be read.")
        val works = runCatching { android.media.MediaPlayer().run { try { setDataSource(temp.path); prepare(); duration > 0 } finally { release() } } }.getOrDefault(false)
        if (!works) { temp.delete(); throw IllegalArgumentException("This phone cannot play that file. Choose an MP3, M4A, OGG or WAV file.") }
        val name = digest.digest().joinToString("") { "%02x".format(it) }
        temp.renameTo(File(sounds, name))
        val shown = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { if (it.moveToFirst()) it.getString(0) else null }
        return name to (shown?.substringBeforeLast('.')?.take(80) ?: "My music")
    }

    companion object {
        const val TICK = "com.anchor.app.ALARM_TICK"
        private val SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val LOCK = Mutex()
        @Volatile private var instance: AlarmEngine? = null
        fun get(context: Context): AlarmEngine = instance ?: synchronized(this) { instance ?: AlarmEngine(context).also { instance = it } }

        /** The same for every installation on this device, so alarms find their way back after a new install. */
        fun deviceName(): String = listOf(Build.MANUFACTURER.replaceFirstChar(Char::uppercase), Build.MODEL).joinToString(" ").trim().take(60)

        /** Reads the alarms of the account and arms those of this device. */
        suspend fun refresh(context: Context, dao: AnchorDao, installed: Boolean) {
            val engine = get(context)
            if (!installed) { if (engine.prefs.all.isNotEmpty()) engine.clear(); return }
            engine.flush(dao)
            val alarms = dao.records(AlarmRules.APP, "alarm").mapNotNull { row -> runCatching { AlarmSpec.read(row.id, JSONObject(row.payloadJson)) }.getOrNull() }
            val settings = dao.record(AlarmRules.APP, "settings", AlarmRules.settingsId)?.takeIf { !it.deleted }?.let { JSONObject(it.payloadJson) }
            engine.arm(alarms.filter { it.device == deviceName() }, settings?.optString("secret")?.ifBlank { null })
        }

        /** The shared secret is made once, by the device that needs it first. */
        suspend fun ensureSecret(dao: AnchorDao) {
            val old = dao.record(AlarmRules.APP, "settings", AlarmRules.settingsId)?.takeIf { !it.deleted }?.let { JSONObject(it.payloadJson) } ?: JSONObject()
            if (old.optString("secret").length >= 32) return
            val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }
            dao.saveLocalChange(RecordEntity(AlarmRules.APP, "settings", AlarmRules.settingsId, old.put("secret", secret).toString(), System.currentTimeMillis()), "upsert")
        }
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val booted = intent.action == Intent.ACTION_LOCKED_BOOT_COMPLETED || intent.action == Intent.ACTION_BOOT_COMPLETED
        val engine = AlarmEngine.get(context)
        // Android announces a start twice: before and after the phone is unlocked. Only the first one is news.
        val count = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, 0)
        val prefs = context.createDeviceProtectedStorageContext().getSharedPreferences("wake_boot", Context.MODE_PRIVATE)
        val news = booted && prefs.getInt("boot", -1) != count
        if (news) prefs.edit().putInt("boot", count).commit()
        engine.check(booted = news)
    }
}
