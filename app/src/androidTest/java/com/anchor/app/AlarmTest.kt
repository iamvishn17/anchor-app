package com.anchor.app

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anchor.app.alarm.ActiveAlarm
import com.anchor.app.alarm.AlarmActivity
import com.anchor.app.alarm.AlarmEngine
import com.anchor.app.alarm.AlarmRules
import com.anchor.app.alarm.AlarmSpec
import com.anchor.app.alarm.Phase
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.clearAccountData
import java.io.File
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
    private fun picture(name: String) {
        Thread.sleep(900)
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val full = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        File(folder).mkdirs()
        File(folder, "$name.jpg").outputStream().use { Bitmap.createScaledBitmap(full.copy(Bitmap.Config.ARGB_8888, false), 480, 480 * full.height / full.width, true).compress(Bitmap.CompressFormat.JPEG, 72, it) }
    }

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
        picture("81-snoozed")
        engine.check(now = System.currentTimeMillis() + AlarmRules.SNOOZE + 1_000)
        until("ringing again") { engine.active.value?.phase == Phase.RINGING }
        rule.onNodeWithContentDescription("Key").performTextInput(AlarmRules.key(secret, at.toLocalDate().toString(), id).lowercase())
        until("stopped") { engine.active.value == null }
        picture("82-good-morning")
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
}
