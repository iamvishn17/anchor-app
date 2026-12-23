package com.anchor.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.data.local.clearAccountData
import com.anchor.app.docs.DocIds
import com.anchor.app.docs.DocStore
import com.anchor.app.docs.IncompleteDocument
import com.anchor.app.kit.KitDefinition
import com.anchor.app.kit.KitMath
import com.anchor.app.market.AccountApps
import com.anchor.app.market.Market
import com.anchor.app.market.compareVersions
import com.anchor.app.market.contentHash
import com.anchor.app.productivity.DayPart
import com.anchor.app.productivity.ProductivityReport
import com.anchor.app.productivity.ProductivitySource
import com.anchor.app.productivity.ScoreSettings
import com.anchor.app.testutil.HABITS
import com.anchor.app.testutil.LocalTestHttpServer
import com.anchor.app.testutil.sha256
import com.anchor.app.testutil.testPackage
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AnchorRulesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun day(text: String) = LocalDate.parse(text)

    private fun withDao(block: suspend (AnchorDao) -> Unit) = runBlocking(Dispatchers.IO) {
        val database = Room.inMemoryDatabaseBuilder(context, AnchorDatabase::class.java).build()
        try { clearAccountData(context, database.dao()); block(database.dao()) } finally { clearAccountData(context, database.dao()); database.close() }
    }
    private suspend fun AnchorDao.put(app: String, type: String, id: String, json: String) =
        putRecord(RecordEntity(app, type, id, json, 1, syncState = "synced"))

    // ---------- productivity ----------

    @Test fun scoresEqualTheOnesOnThePc() {
        fun report(focus: Double?, tasks: Double, on: String): Double? {
            val scores = mapOf("focuslog" to buildMap { put(day("2026-12-01"), DayPart(50.0, "")); focus?.let { put(day(on), DayPart(it, "")) } },
                "task-tracker" to mapOf(day(on) to DayPart(tasks, "")))
            val rules = ScoreSettings.read(JSONObject("""{"apps":["focuslog","task-tracker"],"weights":{"focuslog":3,"task-tracker":2},"expected":["focuslog"],"days_off":[6]}"""))
            return ProductivityReport(scores, rules, emptyMap(), day("2026-12-23")).day(day(on)).score
        }
        assertEquals(66.0, report(60.0, 75.0, "2026-12-22")!!, .001)
        assertEquals(32.0, report(null, 80.0, "2026-12-22")!!, .001)
        assertEquals(80.0, report(null, 80.0, "2026-12-20")!!, .001)
        assertEquals(80.0, report(null, 80.0, "2026-12-23")!!, .001)
    }

    @Test fun streakSkipsDaysOffAndNeverEndsToday() {
        val scores = mapOf("a" to listOf("21" to 90.0, "19" to 75.0, "18" to 20.0, "23" to 10.0, "22" to 70.0).associate { day("2026-12-${it.first}") to DayPart(it.second, "") })
        assertEquals(3, ProductivityReport(scores, ScoreSettings(daysOff = setOf(6)), emptyMap(), day("2026-12-23")).streak())
    }

    @Test fun pcAppsAreScoredWithoutBeingInstalledHere() = withDao { dao ->
        val today = LocalDate.now().toString()
        dao.put("anchor", "installed_app", AnchorIds.installedAppRecordId("focuslog"), """{"app_id":"focuslog","name":"FocusLog","version":"2.0.2","platforms":["windows"],"installed":true}""")
        dao.put("focuslog", "settings", "d5a888d3-d7c0-5f6c-8292-3cc51535a803", """{"goal_hours":4}""")
        dao.put("focuslog", "day", "pc-1", """{"v":1,"day":"$today","apps":{"code.exe":{"name":"VS Code","focus":5400,"screen":6000},"chrome.exe":{"name":"Chrome","focus":0,"screen":900}}}""")
        dao.put("focuslog", "day", "pc-2", """{"v":1,"day":"$today","apps":{"code.exe":{"name":"VS Code","focus":1800}}}""")
        dao.put("focuslog", "day", "broken", """{"day":5,"apps":[]}""")
        dao.put("doc-writer", "writing_day", "w1", """{"day":"$today","words":150}""")
        dao.put("night-reader", "day_score", "r1", """{"day":"$today","score":40,"detail":"20 pages"}""")
        val report = ProductivitySource(context, dao).observe(emptyList()).first()
        val total = report.day(LocalDate.now())
        val parts = total.apps.associate { it.appId to it.part }
        assertEquals(50.0, parts["focuslog"]!!.score, .001)
        assertTrue(parts["focuslog"]!!.detail, parts["focuslog"]!!.detail.startsWith("2 h of 4 h focus"))
        assertEquals(50.0, parts["doc-writer"]!!.score, .001)
        assertEquals("20 pages", parts["night-reader"]!!.detail)
        assertEquals((50 + 50 + 40) / 3.0, total.score!!, .001)
        assertEquals("FocusLog", report.nameOf("focuslog"))
    }

    // ---------- app kit ----------

    @Test fun kitAppsAreReadAndScored() = withDao { dao ->
        val kit = KitDefinition.read(JSONObject(HABITS.toString()).put("app_id", "habits"), "habits", "Habits")!!
        assertEquals(listOf("Today", "Gym"), kit.screens.map { it.title })
        assertNull("A newer kit must not be guessed.", KitDefinition.read(JSONObject(HABITS.toString()).put("app_id", "habits").put("kit", 99), "habits", "Habits"))
        val today = LocalDate.now()
        assertEquals(KitMath.tickId("habits", "check", "h1", today), KitMath.tickId("habits", "check", "h1", today))
        val rows = listOf("h1" to "{}", "h2" to "{}", "h3" to """{"weekdays":[${(today.dayOfWeek.value) % 7}]}""").map { com.anchor.app.productivity.Digest("habit", it.first, com.anchor.app.kit.KitRow("habit", it.first, JSONObject(it.second))) } +
            com.anchor.app.productivity.Digest("check", "t", com.anchor.app.kit.KitRow("check", "t", JSONObject("""{"item":"h1","day":"$today","done":true}""")))
        assertEquals("1 of 2 done", kit.score!!.days(rows)[today]!!.detail)
        assertEquals(3, KitMath.streak(setOf(today.minusDays(1), today.minusDays(2), today.minusDays(3)), today))
        assertEquals("5 × 12.5", KitMath.fill("{sets} × {kg}", JSONObject("""{"sets":5,"kg":12.5}""")))
    }

    // ---------- market ----------

    @Test fun versionsAndFingerprintsEqualWindows() {
        assertTrue(compareVersions("1.10.0", "1.9.0") > 0)
        assertEquals(0, compareVersions("1.2", "1.2.0"))
        val a = "a".repeat(64); val b = "b".repeat(64)
        val manifest = JSONObject("""{"format":2,"id":"test-app","name":"Tést 😀 a/b","version":"1.2.0","platforms":["windows","android"],"files":[{"path":"windows/app/t/b.py","sha256":"$b"},{"path":"android/app.json","sha256":"$a"}],"signature":{"key_id":"x","value":"y"}}""")
        assertEquals("4a74ba3ed808c09d0d4a706c84b60e3316985852e272de02e5f5c7d7283afe0e", contentHash(manifest))
    }

    private fun withMarket(file: ByteArray, sha: String, calls: MutableList<JSONObject>, block: suspend (AnchorDao, AnchorAuth) -> Unit) = withDao { dao ->
        context.deleteSharedPreferences("anchor_secrets")
        val server = LocalTestHttpServer { path, body ->
            val name = path.substringBefore("?")
            when {
                name == "/auth/v1/token" -> LocalTestHttpServer.Response(200, """{"access_token":"a","refresh_token":"r","expires_at":4102444800,"user":{"id":"me","email":"me@example.com"}}""")
                name.endsWith("market_list") -> LocalTestHttpServer.Response(200, JSONObject().put("apps", JSONArray().put(JSONObject().put("app_id", "habits").put("name", "Habits").put("version", "1.0.0")
                    .put("publisher", "Test").put("platforms", JSONArray().put("android")).put("icon_png", "").put("sha256", sha).put("size_bytes", file.size).put("storage_path", "someone/$sha.anc").put("versions", JSONArray().put("1.0.0")).put("mine", false))).toString())
                name.endsWith("market_publish") -> { calls += JSONObject(body); LocalTestHttpServer.Response(200, """{"status":"${if (JSONObject(body).getBoolean("p_uploaded")) "listed" else "need_upload"}"}""") }
                name.contains("/object/authenticated/") -> LocalTestHttpServer.Response(200, "", "application/octet-stream", file)
                else -> LocalTestHttpServer.Response(200, "{}")
            }
        }.start()
        try {
            val auth = AnchorAuth(context)
            auth.saveSupabaseConfig(server.baseUrl, "test-publishable-key"); auth.login("me@example.com", "test-password-123456")
            block(dao, auth)
        } finally { server.close(); context.deleteSharedPreferences("anchor_secrets"); context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit() }
    }

    @Test fun anUntrustedDeviceStartsSignedOut() = withMarket(ByteArray(1), "", mutableListOf()) { _, auth ->
        val own = AnchorAuth.get(context)       // the one the app itself uses
        own.saveSupabaseConfig(auth.serverUrl(), "test-publishable-key"); own.login("me@example.com", "test-password-123456")
        assertNotNull(own.accountState.value); assertTrue(own.isSignedIn())
        own.untrusted = true
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { assertNull(own.accountState.value); assertFalse(own.isSignedIn()) }
    }

    @Test fun anAppIsInstalledFromTheMarketAndNotSharedAgain() {
        val file = testPackage("habits", "1.0.0", "Habits", JSONObject(HABITS.toString()))
        val calls = mutableListOf<JSONObject>()
        withMarket(file, sha256(file), calls) { _, auth ->
            val market = Market(context, auth)
            market.install(market.refresh().single())
            val app = loadApps(context).single()
            assertEquals("habits", app.id)
            assertEquals("Habits", AppCatalog.find(context, app)!!.let { KitDefinition.load(context, app)!!.name })
            market.share()
            assertEquals(0, calls.size)
            market.installedFromFile("habits"); market.share()
            assertEquals(listOf(false, true), calls.map { it.getBoolean("p_uploaded") })
            assertTrue(calls.first().getBoolean("p_relist"))
            assertFalse("Nothing personal is shared.", calls.first().toString().contains("example.com"))
            market.share()
            assertEquals(2, calls.size)
        }
    }

    @Test fun aChangedFileIsRefused() {
        val file = testPackage("habits", "1.0.0", "Habits", JSONObject(HABITS.toString()))
        withMarket(file, "0".repeat(64), mutableListOf()) { _, auth ->
            val market = Market(context, auth)
            assertTrue(runCatching { market.install(market.refresh().single()) }.exceptionOrNull()!!.message!!.contains("damaged"))
            assertTrue(loadApps(context).isEmpty())
        }
    }

    @Test fun appsFollowTheAccount() {
        val file = testPackage("habits", "1.0.0", "Habits", JSONObject(HABITS.toString()))
        val sha = sha256(file)
        withMarket(file, sha, mutableListOf()) { dao, auth ->
            val id = AnchorIds.installedAppRecordId("habits")
            fun record(on: Boolean) = """{"app_id":"habits","name":"Habits","version":"1.0.0","sha256":"$sha","storage_path":"me/$sha.anc","platforms":["windows","android"],"installed":$on}"""
            dao.put("anchor", "installed_app", id, record(true))
            val waiting = AccountApps.waiting(AccountApps.observe(dao).first(), loadApps(context)).single()
            AccountApps.install(context, auth, waiting)
            assertEquals(1, loadApps(context).size)
            assertTrue(AccountApps.waiting(AccountApps.observe(dao).first(), loadApps(context)).isEmpty())
            dao.put("anchor", "installed_app", id, record(false))
            AccountApps.removeUninstalled(context, dao)
            assertTrue(loadApps(context).isEmpty())
        }
    }

    // ---------- documents ----------

    @Test fun longDocumentsAreSplitAndNeverHalfRead() = withDao { dao ->
        val store = DocStore(context, dao)
        val text = (1..4000).joinToString("") { "<p style=\"margin-top:0px;\">Line $it with \"quotes\" / é 日本 😀</p>" }
        val doc = store.save("d1", text) { put("title", "  Long   one ") }
        assertEquals("Long one", doc.title)
        assertTrue(doc.parts.size > 2)
        assertEquals(text, store.html(store.document("d1")!!))
        dao.queued(Long.MAX_VALUE).forEach { assertTrue((it.payloadJson ?: "").toByteArray().size <= 60_000) }
        val part = dao.record("doc-writer", "document_part", DocIds.part("d1", 1))!!
        dao.putRecord(part.copy(payloadJson = JSONObject(part.payloadJson).put("hash", "old").toString()))
        assertTrue(runCatching { store.html(store.document("d1")!!) }.exceptionOrNull() is IncompleteDocument)
        store.save("d1", "<p>short</p>")
        assertTrue(dao.record("doc-writer", "document_part", DocIds.part("d1", 0))!!.deleted)
    }

    @Test fun unknownFieldsAndPicturesStay() = withDao { dao ->
        val store = DocStore(context, dao)
        val picture = java.io.ByteArrayOutputStream().also { android.graphics.Bitmap.createBitmap(300, 200, android.graphics.Bitmap.Config.ARGB_8888).compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val sha = store.addImage(picture)!!
        store.save("d1", "<p><img src=\"dw-image:$sha\" /></p>") { put("title", "Pic").put("future", 7) }
        java.io.File(context.filesDir, "doc-images").deleteRecursively()
        val again = DocStore(context, dao)
        assertEquals(sha, DocStore.sha1(again.image(sha, "d1")!!))
        val copy = again.duplicate(again.document("d1")!!)
        assertNotEquals("d1", copy)
        assertEquals("Pic (copy)", again.document(copy)!!.title)
        assertTrue(dao.record("doc-writer", "document_image", DocIds.image(copy, sha, 0)) != null)
        again.save("d1", "<p>no picture</p>")
        assertEquals(7, again.document("d1")!!.payload.getInt("future"))
        assertTrue(dao.record("doc-writer", "document_image", DocIds.image("d1", sha, 0))!!.deleted)
    }

    @Test fun deletingAFamilyKeepsItsDocuments() = withDao { dao ->
        val store = DocStore(context, dao)
        val family = store.saveFamily(null, " College ", "#2F6BFF")
        assertTrue(runCatching { store.saveFamily(null, "college", "#2F6BFF") }.isFailure)
        store.save("d1", "<p>x</p>") { put("family_id", family) }
        store.deleteFamily(family)
        assertNull(store.document("d1")!!.family)
    }
}
