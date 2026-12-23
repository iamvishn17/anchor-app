package com.anchor.app

import android.content.Context
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anchor.app.alarm.ActiveAlarm
import com.anchor.app.alarm.AlarmActivity
import com.anchor.app.alarm.AlarmEngine
import com.anchor.app.alarm.AlarmRules
import com.anchor.app.alarm.AlarmSpec
import com.anchor.app.alarm.Phase
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.clearAccountData
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlarmTest {
    @get:Rule val rule = createEmptyComposeRule()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val engine get() = AlarmEngine.get(context)
    private val dao get() = AnchorDatabase.get(context).dao()
    private val secret = "a".repeat(64)
    private val id = "11111111-2222-3333-4444-555555555555"

    @Before fun prepare() = clean()
    @After fun clean() = runBlocking(Dispatchers.IO) { engine.clear(); clearAccountData(context, dao) }

    private fun spec(time: LocalDateTime, days: Set<Int> = emptySet()) =
        AlarmSpec(id, "College", time.hour, time.minute, days, time.toLocalDate().toString(), true, AlarmEngine.deviceName(), "", "", 60, true)
    private fun until(what: String, done: () -> Boolean) { val end = System.currentTimeMillis() + 15_000; while (!done()) { assertTrue("Waited too long: $what", System.currentTimeMillis() < end); Thread.sleep(100) } }
    private fun wake(): JSONObject? = runBlocking { dao.records(AlarmRules.APP, "wake").firstOrNull()?.let { JSONObject(it.payloadJson) } }
    private fun picture(name: String) { Thread.sleep(900); com.anchor.app.testutil.Emulator.picture(name) }

    @Test fun theKeyEqualsTheOneOnThePc() {
        assertEquals("FBSTFE", AlarmRules.key(secret, "2026-12-24", id))
        assertEquals("e0dca803-0b41-540a-b072-36fcee6e8787", AlarmRules.settingsId)
        assertEquals("ABCDEF", AlarmRules.clean(" ab-cd ef7gh"))
    }

    @Test fun nextAndLastTimesAreRight() {
        val thursday = LocalDateTime.parse("2026-12-24T06:30")
        val weekdays = spec(thursday, setOf(0, 1, 2, 3, 4))
        assertEquals(thursday, weekdays.next(thursday.minusMinutes(1)))
        assertEquals("2026-12-28T06:30", weekdays.next(thursday.plusDays(1))!!.toString())
        assertEquals(thursday, weekdays.last(thursday))
        val once = spec(thursday)
        assertNull(once.next(thursday))
        assertNull(once.copy(enabled = false).next(thursday.minusHours(1)))
        assertEquals(weekdays, AlarmSpec.read(id, weekdays.copy(date = null).toJson())!!.copy(date = weekdays.date))
    }

    @Test fun ringingSnoozingAndAnEmptyBatteryAreMeasured() {
        val m = AlarmRules.MINUTE
        val start = 1_000 * m
        var a = ActiveAlarm.start(spec(LocalDateTime.now()), start, "2026-12-24", start)
        a = a.snooze(start + 2 * m)
        assertEquals(start + 17 * m, a.until)
        a = a.ring(start + 17 * m).alive(start + 18 * m).poweredOn(start + 40 * m)
        assertEquals(listOf(start + 18 * m to start + 40 * m), a.off)
        val report = a.ring(start + 40 * m).report(start + 41 * m, "stopped", "Tab")
        assertEquals(4 * 60, report.getInt("ring_seconds"))
        assertEquals(1, report.getInt("snoozes"))
        assertEquals(a, ActiveAlarm.read(JSONObject(a.toJson().toString())))
        assertTrue(a.over(start + 4 * 60 * m))
    }

    @Test fun anAlarmRingsAndOnlyTheKeyStopsIt() {
        val at = LocalDateTime.now().withSecond(0).withNano(0)
        engine.arm(listOf(spec(at)), secret)
        context.createDeviceProtectedStorageContext().getSharedPreferences("wake_alarm", Context.MODE_PRIVATE).edit().putLong("checked", System.currentTimeMillis() - 120_000).commit()
        engine.check()
        until("ringing") { engine.active.value?.phase == Phase.RINGING }
        context.startActivity(AlarmActivity.intent(context))
        rule.waitUntil(15_000) { rule.onAllNodesWithText("Snooze 15 minutes").fetchSemanticsNodes().isNotEmpty() }
        until("the report") { wake()?.optString("result") == "ringing" }
        val sound = context.getSystemService(android.media.AudioManager::class.java)
        until("sound") { sound.activePlaybackConfigurations.any { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_ALARM } }
        rule.onNodeWithContentDescription("Key").performTextInput("ABCABC")
        rule.waitUntil(5_000) { rule.onAllNodesWithText("That is not today's key.").fetchSemanticsNodes().isNotEmpty() }
        assertNotNull(engine.active.value); picture("80-ringing")
        rule.onNodeWithText("Snooze 15 minutes").performClick()
        until("snoozed") { engine.active.value?.phase == Phase.SNOOZED }
        until("silence") { sound.activePlaybackConfigurations.none { it.audioAttributes.usage == android.media.AudioAttributes.USAGE_ALARM } }
        rule.waitUntil(5_000) { rule.onAllNodesWithText("Snooze 15 minutes").fetchSemanticsNodes().isEmpty() && rule.onAllNodesWithText("Rings again in", substring = true).fetchSemanticsNodes().isNotEmpty() }; picture("81-snoozed")
        engine.check(now = System.currentTimeMillis() + AlarmRules.SNOOZE + 1_000)
        until("ringing again") { engine.active.value?.phase == Phase.RINGING }
        rule.onNodeWithContentDescription("Key").performTextInput(AlarmRules.key(secret, at.toLocalDate().toString(), id).lowercase())
        until("stopped") { engine.active.value == null }
        rule.waitUntil(8_000) { rule.onAllNodesWithText("Today's key").fetchSemanticsNodes().isEmpty() }; picture("82-good-morning")
        until("the final report") { wake()?.optString("result") == "stopped" }
        assertEquals(1, wake()!!.getInt("snoozes")); assertEquals(1, wake()!!.getInt("wrong_keys")); assertFalse(wake()!!.isNull("stopped_at"))
    }

    @Test fun aPhoneThatWasOffTellsSo() {
        val at = LocalDateTime.now().minusHours(5).withSecond(0).withNano(0)
        engine.arm(listOf(spec(at)), secret)
        context.createDeviceProtectedStorageContext().getSharedPreferences("wake_alarm", Context.MODE_PRIVATE).edit().putLong("checked", System.currentTimeMillis() - 6 * 3_600_000L).commit()
        engine.check(booted = true)
        assertNull(engine.active.value)
        until("the report") { wake()?.optString("result") == "power_off" }
    }

    @Test fun signingOutLeavesNoAlarmBehind() {
        engine.arm(listOf(spec(LocalDateTime.now().plusHours(2))), secret)
        assertNotNull(engine.next())
        runBlocking(Dispatchers.IO) { clearAccountData(context, dao) }
        assertNull(engine.next())
    }

    /** The same manifest as the real package, with small files in place of the Windows code. */
    @Test fun thePackageInstalls() = runBlocking {
        val app = """{"runtime": "anchor.compose-schema.v1", "schema": 1, "app_id": "wake-alarm", "native": "wake-alarm", "anchor_android_min": "1.3.0", "record_type": "alarm", "namespace": "b3d0c1f4-6a57-4e0c-9b1e-2f7a5c8d4e60", "widgets": [{"surface": "dashboard", "id": "next", "title": "Next alarm"}, {"surface": "dashboard", "id": "mornings", "title": "Mornings"}]}"""
        val paths = listOf("android/app.json", "android/icon.png", "windows/app/wake_alarm/charts.py", "windows/app/wake_alarm/dashboard.py", "windows/app/wake_alarm/icon.png", "windows/app/wake_alarm/plugin.py", "windows/app/wake_alarm/services.py", "windows/app/wake_alarm/store.py", "windows/app/wake_alarm/watch.py", "windows/app/wake_alarm/widgets.py")
        val content = paths.associateWith { if (it == "android/app.json") app.toByteArray() else it.toByteArray() }
        val manifest = JSONObject("""{"format": 2, "id": "wake-alarm", "name": "Wake Alarm", "version": "1.0.0", "publisher": "Personal", "description": "Test", "color": "#E8602C", "icon": "windows/app/wake_alarm/icon.png", "anchor_min": "0.9.7", "platforms": ["windows", "android"], "implementations": {"windows": {"runtime": "anchor.python.v1", "entry": "windows/app/wake_alarm/plugin.py"}, "android": {"runtime": "anchor.compose-schema.v1", "entry": "android/app.json"}}, "dashboard_entry": "windows/app/wake_alarm/dashboard.py", "icons": {"windows": "windows/app/wake_alarm/icon.png", "android": "android/icon.png"}, "record_types": [{"name": "settings", "sync": true, "schema": 1}, {"name": "alarm", "sync": true, "schema": 1}, {"name": "wake", "sync": true, "schema": 1}, {"name": "unlock", "sync": true, "schema": 1}], "services_entry": "windows/app/wake_alarm/services.py"}""")
            .put("files", org.json.JSONArray(content.map { JSONObject().put("path", it.key).put("sha256", com.anchor.app.testutil.sha256(it.value)) }))
        val file = java.io.File(context.cacheDir, "wake-alarm.anc")
        java.util.zip.ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(java.util.zip.ZipEntry("manifest.json")); zip.write(manifest.toString().toByteArray()); zip.closeEntry()
            content.forEach { (path, bytes) -> zip.putNextEntry(java.util.zip.ZipEntry("files/$path")); zip.write(bytes); zip.closeEntry() }
        }
        com.anchor.app.packages.PackageInstaller(context).install(android.net.Uri.fromFile(file))
        val registry = java.io.File(context.filesDir, "installed-apps.json")
        val list = org.json.JSONArray(registry.readText())
        assertTrue((0 until list.length()).map { list.getJSONObject(it) }.single { it.getString("id") == "wake-alarm" }.getBoolean("androidSupport"))
        registry.delete(); Unit
    }
}
