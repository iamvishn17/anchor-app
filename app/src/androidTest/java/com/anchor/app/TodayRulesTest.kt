package com.anchor.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.hub.Books
import com.anchor.app.hub.Hub
import com.anchor.app.hub.TaskKeeper
import com.anchor.app.hub.write
import com.anchor.app.rules.*
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Tasks, Balance, Attack Mode and the Grid give the same results as Windows. The tables come from the handoff of 1 January 2027. */
@RunWith(AndroidJUnit4::class)
class TodayRulesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val t = "11111111-2222-4333-8444-555555555555"
    private fun day(text: String) = LocalDate.parse(text)
    private fun at(text: String) = LocalDateTime.parse(text)
    private fun book(vararg rows: Triple<String, String, String>) = Book(rows.groupBy({ it.first }, { Row(it.second, JSONObject(it.third)) }))
    private fun model(now: String, vararg rows: Triple<String, String, String>) = book(*rows).let { TasksModel(it, Others(it, emptyList()), at(now)) }
    private fun withDao(block: suspend (AnchorDao) -> Unit) = runBlocking(Dispatchers.IO) {
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java).build()
        try { context.getSharedPreferences("anchor_account_state", 0).edit().clear().commit(); block(database.dao()) } finally { database.close() }
    }
    private suspend fun AnchorDao.put(app: String, type: String, id: String, json: String) = putRecord(RecordEntity(app, type, id, json, 1, syncState = "synced"))

    @Test fun idsEqualWindows() {
        assertEquals("7825aa26-51e7-580e-a0a1-be8aa76a386d", Tasks.fixed("gone:$t"))
        assertEquals("a7b899d7-5440-5363-8724-037b55b1ae25", Tasks.fixed("pick:attack-mode:$t:2027-01-04"))
        assertEquals("31b20adf-fea7-50e3-b9d1-fb4ecf57d4b3", Tasks.fixed("habit:$t:2027-01-04"))
        assertEquals("81c3e248-f2a4-529a-b5a5-40017470982b", Tasks.fixed("settings"))
        assertEquals("ba96f72e-f021-5d29-ac46-eb2135bea55f", Ids.tick("attack-mode", "check", t, day("2027-01-04")))
        assertEquals("e0bc07bb-f577-528c-8ddd-1c04c4d88c30", Ids.tick("nine-grid", "check", t, day("2027-01-04")))
        assertEquals("9da23c54-1c7b-587d-be83-cbe9c4cca666", AnchorIds.anchorRecordId("balance"))
        assertEquals("4ec5c4a6-8c71-56de-bbd2-6ee91c51f532", AnchorIds.anchorRecordId("balance:2027-01"))
        assertEquals("e1aa1b8a-095b-5d9b-8a3c-13148818ac96", Attack.fixed("power:0"))
    }

    @Test fun theDayEndsWhenThePersonSays() {
        fun of(settings: String, now: String) = DayClock(TaskSettings(JSONObject(settings))).day(at(now)).toString()
        assertEquals("2027-01-04", of("""{"day_end":"02:00"}""", "2027-01-05T01:59"))
        assertEquals("2027-01-05", of("""{"day_end":"02:00"}""", "2027-01-05T02:00"))
        assertEquals("2027-01-04", of("""{"day_end":"bedtime","bedtime":"00:30"}""", "2027-01-05T00:29"))
        assertEquals("2027-01-05", of("""{"day_end":"13:00"}""", "2027-01-05T00:01"))
    }

    @Test fun aTaskLivesForThreeDaysAndGetsMoreImportant() {
        fun task(id: String, priority: Int, due: String?) = Triple("task-tracker/task", id, """{"title":"$id","priority":$priority,"status":"todo","created_at":"2027-01-04T09:00:00","due":${due?.let { "\"$it\"" }}}""")
        val m = model("2027-01-04T10:00", Triple("task-tracker/settings", "s", """{"since":"2027-01-01"}"""), task("Call", 0, null), task("Tonight", 1, "2027-01-05"), task("Next week", 1, "2027-01-11"))
        fun row(title: String) = listOf(4, 5, 6, 7, 11, 12, 13, 14).map { d -> m.entries(LocalDate.of(2027, 1, d)).firstOrNull { it.title == title }?.let { Tasks.PRIORITIES[it.rank] } ?: "-" }.joinToString(" ")
        assertEquals("Low Mid High - - - - -", row("Call"))
        assertEquals("- High High - - - - -", row("Tonight"))
        assertEquals("- - - - Mid High High -", row("Next week"))
    }

    @Test fun habitsGrowAsOnWindows() {
        assertEquals(listOf(listOf(2, 4), listOf(0, 3, 5), listOf(0, 2, 5, 6), listOf(0, 3, 5, 6)), listOf(1 to 2, 2 to 3, 3 to 4, 4 to 4).map { randomDays(t, it.first, it.second) })
        assertEquals(listOf(3, 5), randomDays("0b7f3c52-9d1e-4a68-8c3f-2e5a7d904b16", 1, 2))
        val start = day("2027-01-04")
        val row = Row(t, JSONObject("""{"name":"Read","mode":"grow","start":"$start"}"""))
        val done = JSONObject("""{"done":true}""")
        val all = Habit(row, (0L..90L).associate { start.plusDays(it) to done }, start.plusDays(90))
        assertEquals("0 1 2 3 4 5 6 7 8 9 10 11 11", all.weeks.take(13).joinToString(" ") { "${it.step}" })
        assertEquals(listOf(0, 1, 3, 4, 5), all.weeks[7].days.withIndex().filter { it.value in all.weeks[7].planned }.map { it.index })
        assertEquals(listOf(20, 17, 14, 11, 9, 7, 5, 4, 3, 2, 1, 0), Habit.limits(20))
        // Week 3 with 3 of 4, week 4 with nothing, the rest done.
        val plan = all.weeks
        val logs = (0L..41L).map { start.plusDays(it) }.filter { d -> val n = ((d.toEpochDay() - start.toEpochDay()) / 7).toInt(); n != 3 && !(n == 2 && d == plan[2].planned.min()) }.associateWith { done }
        val weak = Habit(row, logs, start.plusDays(42))
        assertEquals("0 1 2 2 1 2", weak.weeks.take(6).joinToString(" ") { "${it.step}" })
        assertEquals("up up again back up up", weak.weeks.take(6).joinToString(" ") { it.verdict!! })
    }

    @Test fun balanceEqualsWindows() {
        val d = day("2027-01-05")
        val values = mapOf("attack-mode:power0" to .5, "attack-mode:power1" to .5, "attack-mode:power2" to 0.0, "task-tracker:main" to 1.0, "task-tracker:habits-Health" to .25)
        val parts = listOf(Part("attack-mode:power0", "", listOf("Work"), "", 7), Part("attack-mode:power1", "", listOf("Health"), "", 7), Part("attack-mode:power2", "", listOf("Knowledge"), "", 7),
            Part("task-tracker:main", "", listOf("Daily life"), "", 7), Part("task-tracker:habits-Health", "", listOf("Health"), "", 7)).associateBy { it.key }
        fun score(links: String = "{}", since: String = "{}", healthNeed: Int = 1, read: (String) -> Double? = { values[it] }): Double? {
            val categories = BalanceRules.DEFAULT.joinToString(",") { """{"id":"${it.id}","name":"${it.name}","color":${it.color},"need":${if (it.id == "health") healthNeed else 1}}""" }
            val rules = BalanceRules(JSONObject("""{"on":true,"versions":[{"from":"0001-01-01","categories":[$categories],"links":$links}],"since":$since}"""))
            return Balance(rules, parts, emptyMap(), d.plusDays(1)) { key, on -> if (on == d) read(key) else null }.day(d).score
        }
        assertEquals(5.625, score()!!, .0005)
        assertEquals(4.688, score(healthNeed = 0)!!, .0005)
        assertEquals(6.5, score(links = """{"task-tracker:main":{"to":{"life":0.5,"mind":0.5}}}""")!!, .0005)
        assertEquals(7.5, score(links = """{"attack-mode:power2":{"to":{}}}""")!!, .0005)
        assertEquals(4.167, score(since = """{"task-tracker:main":"2027-01-06"}""")!!, .0005)
        assertNull(score { null })
    }

    @Test fun aTickInTasksIsATickInTheOtherApp() = withDao { dao ->
        val today = LocalDate.now()
        dao.put("attack-mode", "power", Attack.fixed("power:0"), """{"name":"Rich"}""")
        dao.put("attack-mode", "task", "a1", """{"name":"Draw","power":"${Attack.fixed("power:0")}","weekdays":[],"created_at":"2026-12-01T08:00:00"}""")
        val kinds = Books.kinds(Tasks.APP, Tasks.KINDS) + Books.kinds(Attack.APP, Attack.KINDS)
        suspend fun model() = Books.read(dao, kinds).let { TasksModel(it, Others(it, emptyList()), LocalDateTime.now()) }
        dao.write(TasksActions(model()).addAll("attack-mode", today).changes)
        val entry = model().entries(today).single()
        assertEquals("Attack Mode, Rich", entry.source)
        val act = TasksActions(model()).finish(entry)
        dao.write(act.changes)
        assertTrue(model().entries(today).single().done)
        assertEquals(1 to 1, AttackModel(Books.read(dao, kinds)).counts(today))
        dao.write(act.undo)
        assertEquals(0 to 1, AttackModel(Books.read(dao, kinds)).counts(today))
    }

    @Test fun tasksThatRanOutLeaveOnlyOnceAndPlannedItemsJoin() = withDao { dao ->
        val now = LocalDateTime.now().withHour(12)
        val today = now.toLocalDate()
        dao.put("task-tracker", "settings", Tasks.fixed("settings"), """{"since":"${today.minusDays(9)}","auto":["attack-mode"],"mystery":5}""")
        dao.put("task-tracker", "task", "old", """{"title":"Old","priority":0,"status":"doing","created_at":"${today.minusDays(3)}T09:00:00"}""")
        dao.put("task-tracker", "task", "new", """{"title":"New","priority":0,"status":"todo","created_at":"${today.minusDays(2)}T09:00:00"}""")
        dao.put("attack-mode", "task", "a1", """{"name":"Draw","power":"x","weekdays":[]}""")
        assertTrue(TaskKeeper.afterPull(context, dao, "me", now))
        assertEquals(listOf("new"), dao.records("task-tracker", "task").map { it.id })
        assertEquals(Tasks.fixed("gone:old"), dao.records("task-tracker", "gone").single().id)
        val pick = dao.records("task-tracker", "pick").single()
        dao.saveLocalChange(pick.copy(deleted = true, payloadJson = "{}"), "delete")
        assertTrue("What was taken off the list does not come back.", !TaskKeeper.afterPull(context, dao, "me", now))
        assertEquals(0, dao.records("task-tracker", "pick").size)
    }

    @Test fun balanceCountsAppsThatAreNotOnThisPhone() = withDao { dao ->
        val today = LocalDate.now()
        fun installed(id: String, name: String) = """{"app_id":"$id","name":"$name","version":"1","platforms":["windows"],"installed":true}"""
        dao.put("anchor", "installed_app", "i1", installed("focuslog", "FocusLog")); dao.put("anchor", "installed_app", "i2", installed("gym", "Gym"))
        dao.put("anchor", "balance", AnchorIds.anchorRecordId("balance"), """{"v":1,"on":true,"versions":[]}""")
        dao.put("anchor", "balance_month", "m", """{"v":1,"month":"${today.toString().take(7)}","days":{"${today.dayOfMonth}":{"gym:main":0.5}},"names":{"gym:main":{"kind":"part","label":"","rule":"","categories":["Health"],"per_week":7}}}""")
        dao.put("focuslog", "settings", "d5a888d3-d7c0-5f6c-8292-3cc51535a803", """{"goal_hours":4}""")
        dao.put("focuslog", "day", "pc-1", """{"v":1,"day":"$today","apps":{"code.exe":{"name":"VS Code","focus":5400}}}""")
        dao.put("focuslog", "day", "pc-2", """{"v":1,"day":"$today","apps":{"code.exe":{"name":"VS Code","focus":1800}}}""")
        dao.put("focuslog", "day", "broken", """{"day":5,"apps":[]}""")
        val scope = CoroutineScope(Dispatchers.Default + Job())
        try {
            val state = withTimeout(10_000) { Hub(context, dao, emptyList(), scope).balance.first { it != null } }!!
            val day = state.balance!!.day(today)
            assertEquals(mapOf("health" to .5, "work" to .5), day.slices.associate { it.category.id to it.fill })
            assertEquals(5.0, day.score!!, .001)
        } finally { scope.cancel() }
    }
}
