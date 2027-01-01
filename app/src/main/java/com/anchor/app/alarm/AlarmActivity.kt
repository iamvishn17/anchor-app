package com.anchor.app.alarm

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.ui.components.*
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** What the phone shows while an alarm rings or is snoozed, also above the lock screen. */
class AlarmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
        else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
        val engine = AlarmEngine.get(this)
        setContent {
            com.anchor.app.ui.components.AnchorTheme.Apply(this)
            val alarm by engine.active.collectAsState()
            var done by remember { mutableStateOf(false) }
            val running = alarm
            LaunchedEffect(running == null) { if (running == null) { delay(if (done) 2500 else 0); finishAndRemoveTask() } }
            LaunchedEffect(running?.phase) {
                if (running?.phase == Phase.RINGING) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            BackHandler { if (running?.phase != Phase.RINGING) finishAndRemoveTask() }
            Box(Modifier.fillMaxSize().background(CanvasBg)) {
                if (running != null) RingingScreen(running, if (running.test) engine.wantedKeys(running).firstOrNull() else null,
                    onSnooze = { engine.snooze() }, onKey = { typed -> engine.tryKey(typed).also { if (it) done = true } }, onGiveUp = { engine.giveUp() })
                else if (done) Column(Modifier.align(Alignment.Center).padding(30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("Good morning", color = Ink, fontSize = 34.sp, fontWeight = FontWeight.Bold)
                    Text("Your alarm is off for today.", color = Muted, fontSize = 16.sp)
                }
            }
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)
    }
}

/** Typing this takes a minute of being awake. It is for the morning when the PC is broken or far away. */
internal const val GIVE_UP_TEXT = "I am awake but I cannot use my PC today so this day does not count as a normal morning"

@Composable
internal fun RingingScreen(running: ActiveAlarm, testKey: String?, onSnooze: () -> Unit, onKey: (String) -> Boolean, onGiveUp: () -> Unit) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    var typed by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    var stuck by remember { mutableStateOf(false) }
    val ringing = running.phase == Phase.RINGING
    LaunchedEffect(running.phase) { wrong = false }
    fun enter(text: String) {
        typed = AlarmRules.clean(text); wrong = false
        if (typed.length == 6 && !onKey(typed)) { wrong = true; typed = "" }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(24.dp))
        Text(LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm")), color = Ink, fontSize = 76.sp, fontWeight = FontWeight.Bold)
        Text(running.alarm.name.ifBlank { "Wake up" }, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        val left = ((running.until - now) / 1000).coerceIn(0, AlarmRules.SNOOZE / 1000)
        Text(if (ringing) "Alarm for ${running.alarm.clock}" else "Rings again in %d:%02d".format(left / 60, left % 60), color = if (ringing) Muted else AccentText, fontSize = 16.sp)
        Spacer(Modifier.height(28.dp))
        if (ringing) AnchorButton("Snooze 15 minutes", onSnooze, Modifier.widthIn(max = 420.dp).fillMaxWidth().height(64.dp))
        Spacer(Modifier.height(20.dp))
        AnchorCard(Modifier.widthIn(max = 420.dp)) {
            Text("Today's key", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
            Text(if (testKey != null) "This is a test. The key is $testKey." else "Start your PC and use one of your chosen programs for 5 minutes. Wake Alarm on the PC then shows 6 letters.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(14.dp))
            BasicTextField(typed, { enter(it) }, Modifier.fillMaxWidth().semantics { contentDescription = "Key" }, singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = {}), decorationBox = {
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) { repeat(6) { index ->
                        Box(Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(12.dp)).background(Track)
                            .border(1.5.dp, if (wrong) Red else if (index == typed.length) Accent else Line, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
                            Text(typed.getOrNull(index)?.toString().orEmpty(), color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold) }
                    } }
                })
            if (wrong) { Spacer(Modifier.height(8.dp)); Text("That is not today's key.", color = ErrorText, fontSize = 14.sp) }
        }
        Spacer(Modifier.height(16.dp))
        if (!stuck) AnchorButton("I cannot reach my PC", { stuck = true }, kind = ButtonKind.Quiet)
        else AnchorCard(Modifier.widthIn(max = 420.dp)) {
            var text by remember { mutableStateOf("") }
            Text("Type this sentence to stop the alarm. The day is saved as given up.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            Spacer(Modifier.height(8.dp))
            Text(GIVE_UP_TEXT, color = Ink, fontSize = 15.sp, lineHeight = 21.sp)
            Spacer(Modifier.height(12.dp))
            // Pasting or a suggestion adds many letters at once. That does not prove that anybody is awake.
            AnchorTextField(text, { if (it.length <= text.length + 1) text = it }, "Sentence", lines = 3)
            Spacer(Modifier.height(12.dp))
            AnchorButton("Stop today's alarm", onGiveUp, enabled = text.trim().replace(Regex("\\s+"), " ").equals(GIVE_UP_TEXT, true), kind = ButtonKind.Danger)
        }
    }
}
