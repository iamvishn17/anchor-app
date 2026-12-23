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
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.auth.AnchorAuthGate
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.clearAccountData
import com.anchor.app.testutil.LocalTestHttpServer
import com.anchor.app.ui.components.TopBarBg
import com.anchor.app.ui.components.monthRows
import java.io.File
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.Dispatchers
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

    private fun show(content: @androidx.compose.runtime.Composable () -> Unit) = rule.setContent {
        val pixels = context.resources.displayMetrics.widthPixels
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
        waitFor("0%"); waitFor("Add widgets"); picture("01-dashboard")
        tap("Services"); waitFor("Buy a notebook"); picture("02-services")
        tapIcon("Finish Buy a notebook")
        rule.waitUntil(10_000) { rule.onAllNodesWithText("Buy a notebook").fetchSemanticsNodes().isEmpty() }
        tap("Dashboard"); waitFor("100%"); picture("03-dashboard-after")
        tap("Add widgets"); waitFor("Done"); picture("04-widgets"); tap("Done")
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
        rule.onNodeWithText("Doc Writer").performClick()
        waitFor("This app needs a newer version of ANCHOR."); picture("10-newer")
    }

    @Test fun accountSettingsSyncAndProductivityOpen() {
        showApp()
        waitFor("0%")
        tapIcon("Account"); waitFor("Sign out"); picture("11-drawer")
        tap("Settings"); waitFor("Your name")
        rule.onNodeWithContentDescription("Your name").performTextInput("Sam")
        tap("Save name"); waitFor("Saved."); tap("Advanced"); picture("12-settings")
        tapIcon("Back"); waitFor("Add widgets")
        rule.onNode(androidx.compose.ui.test.hasContentDescription("Sync:", substring = true)).performClick()
        waitFor("Last sync"); picture("13-sync"); tap("Close")
        rule.onNodeWithText("Today's score").performClick()
        waitFor("Daily score"); picture("14-productivity")
    }

    @Test fun nothingIsCutOffAtOtherSizes() {
        showApp()
        waitFor("Add widgets")
        for ((width, scale) in listOf(360 to 1f, 411 to 2f, 800 to 1f)) {
            rule.runOnUiThread { widthDp = width; fontScale = scale }
            val tag = "$width-${(scale * 100).toInt()}"
            waitFor("Add widgets"); picture("20-dashboard-$tag")
            tap("Apps"); waitFor("Runs on Windows"); picture("21-apps-$tag")
            rule.onNodeWithText("Tasks").performClick(); waitFor("Add task"); picture("22-tasks-$tag")
            tapIcon("Back"); waitFor("Install a file")
            tap("Dashboard")
        }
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
