package com.anchor.app

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.auth.AnchorAuthGate
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.AnchorIds
import com.anchor.app.data.local.clearAccountData
import com.anchor.app.docs.DocStore
import com.anchor.app.testutil.DOC_WRITER
import com.anchor.app.testutil.HABITS
import com.anchor.app.testutil.LocalTestHttpServer
import com.anchor.app.testutil.testPackage
import com.anchor.app.ui.components.TopBarBg
import com.anchor.app.ui.components.monthRows
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opens the real screens against a local server, uses them, and keeps a picture of each. */
@RunWith(AndroidJUnit4::class)
class AnchorScreensTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val dao get() = AnchorDatabase.get(context).dao()
    private lateinit var server: LocalTestHttpServer
    private lateinit var auth: AnchorAuth
    private var widthDp by mutableStateOf(411)
    private var fontScale by mutableStateOf(1f)

    @Before fun prepare() = runBlocking(Dispatchers.IO) {
        clearAccountData(context, dao)
        server = LocalTestHttpServer { path, body ->
            val answer = when (path.substringBefore("?").substringAfterLast('/')) {
                "token" -> """{"access_token":"a","refresh_token":"r","expires_at":4102444800,"user":{"id":"screens","email":"sam@example.com"}}"""
                "sync_snapshot" -> """{"snapshot_seq":0,"records":[]}"""
                "market_list" -> JSONObject().put("apps", JSONArray()
                    .put(market("focuslog", "FocusLog", "2.0.2", listOf("windows"), "Tracks how long you focus and which apps you use. Goals, streaks and reports."))
                    .put(market("gym-log", "Gym Log", "1.0.0", listOf("windows", "android"), "Write down your sets and see your progress."))
                    .put(market("habits", "Habits", "1.1.0", listOf("windows", "android"), "Small habits, every day. Now with weekdays."))).toString()
                "sync_changes" -> """{"changes":[],"next_since":0,"has_more":false}"""
                "sync_push" -> {
                    val ops = JSONObject(body).getJSONArray("p_ops")
                    val results = JSONArray()
                    for (i in 0 until ops.length()) results.put(JSONObject().put("op_id", ops.getJSONObject(i).getString("op_id"))
                        .put("status", "applied").put("version", 1).put("server_seq", 1))
                    JSONObject().put("results", results).toString()
                }
                else -> "{}"
            }
            LocalTestHttpServer.Response(200, answer)
        }.start()
        auth = AnchorAuth.get(context)
        auth.saveSupabaseConfig(server.baseUrl, "test-publishable-key")
        auth.login("sam@example.com", "test-password-123456")
        fun app(id: String, name: String, android: Boolean) = JSONObject().put("id", id).put("name", name).put("version", "1.0.0")
            .put("androidSupport", android).put("platforms", JSONArray().put("windows"))
        File(context.filesDir, "installed-apps.json").writeText(JSONArray()
            .put(app("task-tracker", "Tasks", true)).put(app("doc-writer", "Doc Writer", true))
            .put(app("focuslog", "FocusLog", false)).toString())
        for ((id, name, descriptor) in listOf(Triple("doc-writer", "Doc Writer", DOC_WRITER), Triple("habits", "Habits", HABITS), Triple("wake-alarm", "Wake Alarm", JSONObject("""{"schema":1}""")))) {
            val file = File(context.cacheDir, "$id.anc").apply { writeBytes(testPackage(id, "1.0.0", name, JSONObject(descriptor.toString()))) }
            com.anchor.app.packages.PackageInstaller(context).install(android.net.Uri.fromFile(file))
        }
        suspend fun put(app: String, type: String, id: String, json: String) =
            dao.saveLocalChange(com.anchor.app.data.local.RecordEntity(app, type, id, json, System.currentTimeMillis()), "upsert")
        for (back in 0L..29L) {
            val day = LocalDate.now().minusDays(back)
            if (back != 4L) put("focuslog", "day", "f$back", """{"day":"$day","apps":{"code.exe":{"name":"VS Code","focus":${6000 + (back * 7919 % 9000)}},"resolve.exe":{"name":"DaVinci Resolve","focus":${1500 + (back * 3571 % 5000)}}}}""")
            if (back % 3 != 0L) put("doc-writer", "writing_day", "w$back", """{"day":"$day","words":${120 + back * 37 % 300}}""")
        }
        put("anchor", "installed_app", AnchorIds.installedAppRecordId("usage-tracker"), """{"app_id":"usage-tracker","name":"Usage Tracker","version":"1.0.0","platforms":["windows"],"installed":true}""")
        put("anchor", "installed_app", AnchorIds.installedAppRecordId("gym-log"), """{"app_id":"gym-log","name":"Gym Log","version":"1.0.0","sha256":"abc","storage_path":"me/abc.anc","platforms":["windows","android"],"installed":true}""")
        put("habits", "habit", "h1", """{"name":"Read 20 minutes","created_at":"2026-01-01T08:00:00"}""")
        put("habits", "habit", "h2", """{"name":"Drink water","created_at":"2026-01-01T09:00:00"}""")
        for (back in 1L..5L) put("habits", "check", com.anchor.app.kit.KitMath.tickId("habits", "check", "h1", LocalDate.now().minusDays(back)), """{"item":"h1","day":"${LocalDate.now().minusDays(back)}","done":true}""")
        for (back in 1L..5L) LocalDate.now().minusDays(back).let { day -> val at = day.atTime(6, 30).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
            put("wake-alarm", "wake", "wake$back", """{"day":"$day","alarm":"x","alarm_time":"06:30","scheduled_at":$at,"stopped_at":${if (back == 3L) null else at + back * 700_000},"result":"${if (back == 3L) "power_off" else "stopped"}","ring_seconds":${back * 130},"snoozes":${back % 3}}""") }
        val docs = DocStore(context, dao)
        val school = docs.saveFamily(null, "College", "#2F6BFF")
        docs.save("doc-1", LONG_DOCUMENT) { put("title", "Physics report").put("family_id", school).put("starred", true).put("pages", 4).put("preview", "The pendulum. We measured how the period of a pendulum depends on its length and compared it with the theory.") }
        docs.save("doc-2", "<p>Milk, eggs</p>") { put("title", "Shopping").put("pages", 1).put("preview", "Milk, eggs") }
        val tasks = TaskDatabase(context, dao)
        tasks.add("Buy a notebook", LocalDate.now().toString(), 2)
        tasks.add("Prepare the physics presentation for Monday", "", 1)
        tasks.add("Call home", LocalDate.now().plusDays(3).toString(), 0)
    }

    @After fun cleanUp() = runBlocking(Dispatchers.IO) {
        clearAccountData(context, dao)
        auth.logoutLocal()
        server.close()
        context.deleteSharedPreferences("anchor_secrets")
        context.getSharedPreferences("anchor_settings", Context.MODE_PRIVATE).edit().clear().commit()
        Unit
    }

    private fun market(id: String, name: String, version: String, platforms: List<String>, text: String) = JSONObject().put("app_id", id).put("name", name)
        .put("version", version).put("publisher", "Personal").put("description", text).put("platforms", JSONArray(platforms)).put("icon_png", "").put("sha256", "ab")
        .put("storage_path", "x/ab.anc").put("size_bytes", 48211).put("uploaded_at", "2026-12-23T10:00:00Z").put("versions", JSONArray().put(version)).put("mine", id == "habits")

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        val pixels = androidx.compose.ui.platform.LocalView.current.rootView.width.takeIf { it > 0 } ?: androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics.widthPixels
        CompositionLocalProvider(LocalDensity provides Density(pixels / widthDp.toFloat(), fontScale)) {
            Box(Modifier.fillMaxSize().background(TopBarBg).statusBarsPadding()) { content() }
        }
    }

    private fun showApp() = show { AnchorApp(TaskDatabase(context, dao), auth, {}, { "" }) }

    private fun picture(name: String) {
        rule.waitForIdle()
        Thread.sleep(500)
        val folder = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir") ?: return
        val full = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: return
        val small = Bitmap.createScaledBitmap(full.copy(Bitmap.Config.ARGB_8888, false), 480, 480 * full.height / full.width, true)
        File(folder).mkdirs()
        File(folder, "$name.jpg").outputStream().use { small.compress(Bitmap.CompressFormat.JPEG, 72, it) }
    }

    private fun waitFor(text: String) = rule.waitUntil(10_000) { rule.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
    private fun tap(text: String) = rule.onNodeWithText(text).performClick()
    private fun tapIcon(description: String) = rule.onNodeWithContentDescription(description).performClick()

    @Test fun finishingATaskInServicesChangesTheDashboardScore() {
        showApp()
        waitFor("Add widgets"); picture("01-dashboard")
        tap("Add widgets"); waitFor("Words today"); picture("04-widgets")
        rule.onAllNodesWithText("Add")[0].performScrollTo().performClick(); tap("Done"); waitFor("Continue")
        tap("Services"); waitFor("Buy a notebook"); picture("02-services")
        tapIcon("Finish Buy a notebook")
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Buy a notebook").fetchSemanticsNodes().isEmpty() }
        tap("Dashboard"); waitFor("Done today"); picture("03-dashboard-after")
        val before = runBlocking(Dispatchers.IO) { TaskDatabase(context, dao).all().first { it.title == "Buy a notebook" } }
        assertEquals("done", before.status)
    }

    @Test fun tasksCanBeAddedAndOpened() {
        showApp()
        tap("Apps"); waitFor("Runs on Windows"); picture("05-apps")
        rule.onNodeWithText("Tasks").performTouchInput { longClick() }
        waitFor("Uninstall"); picture("06-menu")
        tap("Uninstall"); waitFor("Uninstall Tasks?"); picture("07-uninstall"); tap("Cancel")
        rule.onNodeWithText("Tasks").performClick()
        waitFor("Add task")
        rule.onNodeWithContentDescription("New task").performTextInput("Read chapter 4")
        rule.onNodeWithText("No date").performClick()
        waitFor("Due date"); picture("09-calendar"); tap("Cancel")
        rule.onNodeWithText("Add task").performScrollTo().performClick()
        waitFor("Read chapter 4")
        rule.onNodeWithText("Read chapter 4").performScrollTo().assertIsDisplayed()
        picture("08-tasks")
        tapIcon("Back"); waitFor("Install a file")
    }

    @Test fun accountSettingsSyncAndProductivityOpen() {
        showApp()
        waitFor("Add widgets")
        tapIcon("Account"); waitFor("Sign out"); picture("11-drawer")
        tap("Settings"); waitFor("Your name")
        rule.onNodeWithContentDescription("Your name").performTextInput("Sam")
        tap("Save name"); waitFor("Saved."); tap("Advanced"); picture("12-settings")
        tapIcon("Back"); waitFor("Add widgets")
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Sync:", substring = true)).performClick()
        waitFor("Last sync"); picture("13-sync"); tap("Close")
        rule.onNodeWithText("Today's score").performClick()
        waitFor("Choose apps"); picture("14-productivity")
        tap("Last 30 days"); tap("Choose apps"); waitFor("Productivity apps"); picture("15-productivity-apps"); tap("Cancel"); picture("16-productivity-30")
    }

    @Test fun nothingIsCutOffAtOtherSizes() {
        showApp()
        waitFor("Add widgets")
        for ((width, scale) in listOf(360 to 1f, 411 to 2f, 800 to 1f)) {
            rule.runOnUiThread { widthDp = width; fontScale = scale }
            val tag = "$width-${(scale * 100).toInt()}"
            tap("Apps"); waitFor("Runs on Windows"); picture("21-apps-$tag")
            rule.onNodeWithText("Tasks").performClick(); waitFor("Add task"); picture("22-tasks-$tag")
            tapIcon("Back"); waitFor("Install a file")
            tap("Dashboard"); waitFor("Add widgets"); picture("20-dashboard-$tag")
        }
    }

    @Test fun theMarketShowsWhatThisPhoneCanDo() {
        showApp()
        tap("Apps"); waitFor("On your PC"); waitFor("Tap to install"); picture("40-apps-account")
        tap("App Market"); waitFor("Update"); waitFor("Runs on Windows"); waitFor("Get"); picture("41-market")
        tap("Get"); waitFor("Get Gym Log?"); tap("Cancel")
        rule.onNodeWithText("Small habits, every day. Now with weekdays.").performClick(); waitFor("Remove from market"); picture("42-market-details"); tap("Close")
    }

    @Test fun aKitAppWorksWithoutNewCode() {
        showApp()
        tap("Apps"); waitFor("Habits"); tap("Habits")
        waitFor("Drink water"); waitFor("5 days"); tapIcon("Drink water"); picture("50-kit-today")
        rule.waitUntil(10_000) { runBlocking { dao.record("habits", "check", com.anchor.app.kit.KitMath.tickId("habits", "check", "h2", LocalDate.now())) } != null }
        tap("Gym"); waitFor("Add workout"); tap("Add workout"); waitFor("New workout")
        rule.onNodeWithContentDescription("Exercise").performTextInput("Push ups")
        rule.onNodeWithContentDescription("Time (min)").performTextInput("20")
        tap("Strength"); picture("51-kit-form"); tap("Save")
        waitFor("Push ups"); picture("52-kit-gym")
        rule.onNodeWithText("Strength · 20 min · ${LocalDate.now()}").performScrollTo().assertIsDisplayed()
    }

    @Test fun documentsOpenEditAndSave() {
        showApp()
        tap("Apps"); waitFor("Doc Writer"); tap("Doc Writer")
        waitFor("Physics report"); picture("60-docs")
        tap("Physics report"); waitFor("Edit"); Thread.sleep(1500); picture("61-document")
        tap("Edit"); rule.waitUntil(10_000) { rule.onAllNodesWithText("Normal text ▾").fetchSemanticsNodes().isNotEmpty() || rule.onAllNodesWithText("Done").fetchSemanticsNodes().isNotEmpty() }; Thread.sleep(1200)
        for (letter in "Typed on the phone, twice. ") { InstrumentationRegistry.getInstrumentation().sendStringSync(letter.toString()); Thread.sleep(70) }
        Thread.sleep(700); picture("62-editing")
        fun text() = runBlocking { DocStore(context, dao).let { it.html(it.document("doc-1")!!) } }
        runCatching { rule.waitUntil(8_000) { text().contains("Typed on the phone, twice.") } }
        assert(text().contains("Typed on the phone, twice.")) { "The text begins with: ${text().take(400)}" }
        val saved = runBlocking { DocStore(context, dao).document("doc-1")!! }
        assertEquals(setOf("College"), runBlocking { dao.records("doc-writer", "family") }.map { JSONObject(it.payloadJson).getString("name") }.toSet())
        assert(saved.words > 300) { "words ${saved.words}" }
        assert(saved.pages in 2..6) { "pages ${saved.pages}" }
        tap("Done"); tapIcon("More"); waitFor("Fit text to screen"); picture("63-document-menu"); tap("Fit text to screen")
        Thread.sleep(2500); picture("64-text-view")
        tapIcon("Back"); waitFor("New document"); tap("New document"); waitFor("Meeting notes"); tap("Meeting notes")
        waitFor("Done"); Thread.sleep(1500); picture("65-new")
        tapIcon("Back"); tapIcon("Back"); waitFor("New document")
        assertEquals("An untouched new document is not kept.", 2, runBlocking { dao.records("doc-writer", "document") }.size)
    }

    @Test fun aDocumentBecomesAPdfWithTheSamePages() {
        val store = DocStore(context, dao)
        lateinit var session: com.anchor.app.docs.DocSession
        rule.runOnUiThread { session = com.anchor.app.docs.DocSession(rule.activity, store, {}, "doc-1", "", null) }
        show { androidx.compose.ui.viewinterop.AndroidView({ session.web }, Modifier.fillMaxSize()) }
        val scope = kotlinx.coroutines.CoroutineScope(Dispatchers.Main)
        kotlinx.coroutines.runBlocking { scope.async { session.open() }.await() }
        rule.waitUntil(15_000) { session.ready }
        Thread.sleep(1500)
        val pages = session.look.pages
        val file = runBlocking { scope.async { session.pdf() }.await() }
        android.graphics.pdf.PdfRenderer(android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY)).use { pdf ->
            for (index in listOf(0, 1)) pdf.openPage(index).use { page ->
                val image = Bitmap.createBitmap(480, 480 * page.height / page.width, Bitmap.Config.ARGB_8888).apply { eraseColor(-1) }
                page.render(image, null, null, android.graphics.pdf.PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { File(it).mkdirs(); File(it, "70-pdf-${index + 1}.jpg").outputStream().use { out -> image.compress(Bitmap.CompressFormat.JPEG, 80, out) } }
            }
            assertEquals(pages, pdf.pageCount)
        }
    }

    @Test fun anAlarmIsMadeAndTurnedOff() {
        showApp()
        tap("Apps"); waitFor("Wake Alarm"); tap("Wake Alarm"); waitFor("New alarm"); picture("83-alarm-empty")
        rule.onNodeWithText("New alarm").performScrollTo().performClick(); waitFor("Test it now")
        rule.onNode(androidx.compose.ui.test.hasTestTag("Hour")).performScrollToIndex(6)
        rule.onNode(androidx.compose.ui.test.hasTestTag("Minute")).performScrollToIndex(30)
        rule.onNodeWithContentDescription("Name").performTextInput("College"); picture("84-alarm-form")
        tap("Save"); rule.waitUntil(10_000) { runBlocking { dao.records("wake-alarm", "alarm") }.isNotEmpty() }
        val saved = JSONObject(runBlocking { dao.records("wake-alarm", "alarm") }.single().payloadJson)
        assertEquals("06:30", saved.getString("time")); assertEquals(5, saved.getJSONArray("weekdays").length())
        val engine = com.anchor.app.alarm.AlarmEngine.get(context)
        rule.waitUntil(10_000) { engine.next()?.first?.name == "College" }
        picture("85-alarm-list")
        rule.onNodeWithContentDescription("Alarm 06:30").performScrollTo().performClick()
        rule.waitUntil(10_000) { engine.next() == null }
    }

    @Test fun tabletsShowDocumentsLikeThePc() {
        rule.runOnUiThread { rule.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE; widthDp = 1200 }
        Thread.sleep(2500); showApp()
        tap("Apps"); waitFor("Doc Writer"); tap("Doc Writer"); waitFor("Physics report"); tap("Physics report")
        waitFor("Edit"); waitFor("Outline"); waitFor("Experiment 2"); Thread.sleep(1500); picture("86-tablet-document")
        rule.onNodeWithContentDescription("Zoom out").performClick(); waitFor("90%")
        tap("Edit"); Thread.sleep(1500); picture("87-tablet-edit"); tap("Done"); tap("Family"); waitFor("College")
        rule.runOnUiThread { rule.activity.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        Thread.sleep(1500)
    }

    @Test fun signInPage() {
        show { AnchorAuthGate(auth) {} }
        waitFor("Create an account"); picture("30-sign-in")
    }

    @Test fun theCalendarStartsOnMonday() {
        val rows = monthRows(YearMonth.of(2026, 12))
        assertEquals(listOf(null, 1, 2, 3, 4, 5, 6), rows.first().map { it?.dayOfMonth })
        assertEquals(5, rows.size)
        assertEquals(31, rows.last().filterNotNull().last().dayOfMonth)
    }
}

private val LONG_DOCUMENT: String = run {
    val p = "margin-top:0px;margin-bottom:8px;line-height:115%;"
    val text = "The period of a pendulum depends on its length and on gravity, but not on its mass. We let it swing twenty times and divided the time by twenty. "
    buildString {
        append("<p style=\"margin-top:0px;margin-bottom:4px;line-height:115%;\"><span style=\"font-size:28pt;font-weight:700;\">The pendulum</span></p>")
        for (section in 1..7) {
            append("<h2 style=\"margin-top:16px;margin-bottom:6px;line-height:115%;\"><span style=\"font-size:16pt;font-weight:700;\">Experiment $section</span></h2>")
            append("<p style=\"$p\">${text.repeat(3)}</p><p style=\"$p\">${text.repeat(2)}</p>")
            append("<ul><li class=\"${if (section == 1) "checked" else "unchecked"}\" style=\"margin-top:0px;margin-bottom:4px;line-height:115%;\">Measure the length</li><li class=\"unchecked\" style=\"margin-top:0px;margin-bottom:4px;line-height:115%;\">Write down the time</li></ul>")
            if (section == 1) append("<table border=\"1\" width=\"100%\" cellspacing=\"0\" cellpadding=\"6\" style=\"border-collapse:collapse;border-color:#C9CDD3;\"><tr><td width=\"50%\" bgcolor=\"#F1F2F4\"><p style=\"$p\">Length</p></td><td width=\"50%\" bgcolor=\"#F1F2F4\"><p style=\"$p\">Period</p></td></tr><tr><td><p style=\"$p\">50 cm</p></td><td><p style=\"$p\">1.42 s</p></td></tr></table>")
        }
    }
}
