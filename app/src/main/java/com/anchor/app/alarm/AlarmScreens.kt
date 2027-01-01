package com.anchor.app.alarm

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.anchor.app.AppHost
import com.anchor.app.NativeApp
import com.anchor.app.NativeWidgetSpec
import com.anchor.app.PageFrame
import com.anchor.app.data.local.AnchorDao
import com.anchor.app.data.local.RecordEntity
import com.anchor.app.ui.components.*
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

private val DAYS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")

internal object WakeAlarmApp : NativeApp {
    override val id = AlarmRules.APP
    override val widgets = listOf(
        NativeWidgetSpec("next", "dashboard", "Next alarm", "When this device rings next."),
        NativeWidgetSpec("mornings", "dashboard", "Mornings", "When you got up in the last seven days.")
    )
    override suspend fun refresh(context: Context, dao: AnchorDao, installed: Boolean) = AlarmEngine.refresh(context, dao, installed)

    @Composable
    override fun Screen(host: AppHost, request: String?) = AlarmPage(host)

    @Composable
    override fun Widget(id: String, host: AppHost) {
        if (id == "next") {
            val alarms by remember { observeAlarms(host.dao) }.collectAsState(initial = null)
            val now = LocalDateTime.now()
            val next = alarms?.filter { it.device == AlarmEngine.deviceName() }?.mapNotNull { a -> a.next(now)?.let { a to it } }?.minByOrNull { it.second }
            if (alarms == null) return
            Text(next?.first?.clock ?: "None", color = Ink, fontSize = 34.sp, fontWeight = FontWeight.Bold)
            Text(next?.let { whenText(it.second, now) } ?: "No alarm on this device.", color = Muted, fontSize = 13.sp)
        } else {
            val wakes by remember { observeWakes(host.dao) }.collectAsState(initial = emptyList())
            if (wakes.isEmpty()) Text("Your first morning appears here.", color = Muted, fontSize = 13.sp)
            wakes.take(7).forEach { wake -> Row(Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
                Text(wake.day.format(DateTimeFormatter.ofPattern("EEE")), Modifier.weight(1f), color = Muted, fontSize = 13.sp)
                Text(wake.short, color = if (wake.result == "stopped") Ink else ErrorText, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            } }
        }
    }
}

private class Wake(json: JSONObject) {
    val day: LocalDate = LocalDate.parse(json.getString("day"))
    val result: String = json.optString("result")
    val name: String = json.optString("alarm_name")
    val alarm: String = json.optString("alarm_time")
    val scheduled: Long = json.optLong("scheduled_at")
    val stopped: Long? = if (json.isNull("stopped_at")) null else json.optLong("stopped_at")
    val ring: Long = json.optLong("ring_seconds")
    val snoozes: Int = json.optInt("snoozes")
    private val clock get() = stopped?.let { Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm")) }
    val short get() = when (result) { "stopped" -> clock ?: "–"; "gave_up" -> "Gave up"; "power_off" -> "Phone off"; "missed" -> "Not up"; else -> "Ringing" }
    val text get() = when (result) {
        "stopped" -> "Up at $clock"; "gave_up" -> "Given up at $clock"; "power_off" -> "The device was switched off or empty"; "missed" -> "Nobody woke up"; else -> "Still going on" }
}

private fun observeAlarms(dao: AnchorDao) = dao.observeRecords(AlarmRules.APP, "alarm").map { rows ->
    rows.mapNotNull { row -> runCatching { AlarmSpec.read(row.id, JSONObject(row.payloadJson)) }.getOrNull() }.sortedBy { it.clock } }
private fun observeWakes(dao: AnchorDao) = dao.observeRecords(AlarmRules.APP, "wake").map { rows ->
    rows.mapNotNull { row -> runCatching { Wake(JSONObject(row.payloadJson)) }.getOrNull() }.sortedByDescending { it.scheduled } }

private fun whenText(time: LocalDateTime, now: LocalDateTime): String {
    val minutes = java.time.Duration.between(now, time).toMinutes()
    val left = if (minutes < 60) "in ${minutes + 1} min" else "in ${minutes / 60} h ${minutes % 60} min"
    return when (time.toLocalDate()) { now.toLocalDate() -> "Today, $left"; now.toLocalDate().plusDays(1) -> if (minutes < 1440) "Tomorrow, $left" else "Tomorrow"; else -> time.format(DateTimeFormatter.ofPattern("EEEE, d MMM")) }
}

@Composable
private fun AlarmPage(host: AppHost) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val engine = remember { AlarmEngine.get(context) }
    val alarms by remember { observeAlarms(host.dao) }.collectAsState(initial = null)
    val wakes by remember { observeWakes(host.dao) }.collectAsState(initial = emptyList())
    val running by engine.active.collectAsState()
    var editing by remember { mutableStateOf<AlarmSpec?>(null) }
    var isNew by remember { mutableStateOf(false) }
    val here = AlarmEngine.deviceName()
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { delay(20_000); now = LocalDateTime.now() } }

    fun save(spec: AlarmSpec, delete: Boolean = false) = scope.launch {
        withContext(Dispatchers.IO) {
            AlarmEngine.ensureSecret(host.dao)
            val old = host.dao.record(AlarmRules.APP, "alarm", spec.id)?.takeIf { !it.deleted }
            if (delete) old?.let { host.dao.saveLocalChange(it.copy(payloadJson = "{}", deleted = true, updatedAt = System.currentTimeMillis()), "delete") }
            else {
                val json = spec.toJson(old?.let { JSONObject(it.payloadJson) } ?: JSONObject()).put("device_name", spec.device)
                host.dao.saveLocalChange(RecordEntity(AlarmRules.APP, "alarm", spec.id, json.toString(), System.currentTimeMillis()), "upsert")
            }
            AlarmEngine.refresh(context, host.dao, true)
        }
        host.changed()
    }
    /** An alarm without weekdays rings once: at the next time the clock shows it. */
    fun withDate(spec: AlarmSpec) = if (spec.weekdays.isNotEmpty()) spec.copy(date = null) else LocalDateTime.now().let { t ->
        spec.copy(date = (if (t.toLocalTime() < java.time.LocalTime.of(spec.hour, spec.minute)) t.toLocalDate() else t.toLocalDate().plusDays(1)).toString()) }

    PageFrame(host.tablet) {
        val list = alarms ?: return@PageFrame
        running?.let { active ->
            AnchorCard {
                Text(if (active.phase == Phase.RINGING) "Ringing now" else "Snoozed", color = AccentText, fontSize = 17.sp, fontWeight = FontWeight.Bold)
                Text("Type today's key from your PC to stop it.", color = Muted, fontSize = 14.sp)
                Spacer(Modifier.height(10.dp))
                AnchorButton("Type the key", { context.startActivity(AlarmActivity.intent(context)) })
            }
            Spacer(Modifier.height(12.dp))
        }
        Permissions()
        val next = list.filter { it.device == here }.mapNotNull { a -> a.next(now)?.let { a to it } }.minByOrNull { it.second }
        Text(next?.first?.clock ?: "No alarm", color = Ink, fontSize = 46.sp, fontWeight = FontWeight.Bold)
        Text(next?.let { whenText(it.second, now) } ?: "This device does not ring.", color = Muted, fontSize = 15.sp)
        Spacer(Modifier.height(16.dp))
        list.forEach { alarm ->
            val busy = running?.let { !it.test && it.alarm.id == alarm.id } == true
            val on = alarm.enabled && alarm.next(now) != null
            AnchorCard(Modifier.clip(RoundedCornerShape(18.dp)).clickable { if (busy) host.notice("This alarm is ringing or snoozed. Type the key first.") else { isNew = false; editing = alarm } }) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(alarm.clock, color = if (on) Ink else Muted, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                        val days = when { alarm.weekdays.isEmpty() -> "Once"; alarm.weekdays.size == 7 -> "Every day"; alarm.weekdays == setOf(0, 1, 2, 3, 4) -> "Weekdays"; else -> alarm.weekdays.sorted().joinToString(" ") { DAYS[it] } }
                        Text(listOf(alarm.name, days).filter { it.isNotBlank() }.joinToString(" · "), color = Muted, fontSize = 14.sp)
                        if (alarm.device != here) Text("Rings on ${alarm.device}", color = Muted, fontSize = 13.sp)
                    }
                    AnchorSwitch(on, "Alarm ${alarm.clock}") { wanted ->
                        if (busy) host.notice("This alarm is ringing or snoozed. Type the key first.")
                        else save(withDate(alarm.copy(enabled = wanted)))
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
        }
        AnchorButton("New alarm", { isNew = true; editing = AlarmSpec(UUID.randomUUID().toString(), "", 7, 0, setOf(0, 1, 2, 3, 4), null, true, here, "", "", 90, true) }, Modifier.fillMaxWidth())
        Spacer(Modifier.height(18.dp))
        AnchorCard {
            Text("Your mornings", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (wakes.isEmpty()) Text("After your first alarm you see here when you got up and how long it rang. The graphs are on your PC.", color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
            wakes.take(14).forEachIndexed { index, wake ->
                if (index > 0) HorizontalDivider(color = Line)
                Row(Modifier.fillMaxWidth().padding(vertical = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(wake.day.format(DateTimeFormatter.ofPattern("EEE, d MMM")) + " · " + wake.alarm, color = Muted, fontSize = 13.sp)
                        Text(wake.text, color = if (wake.result in setOf("stopped", "ringing", "snoozed")) Ink else ErrorText, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    }
                    Column(horizontalAlignment = Alignment.End) {
                        Text(if (wake.ring < 60) "${wake.ring} s" else "${wake.ring / 60} min", color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text("${wake.snoozes} ${if (wake.snoozes == 1) "snooze" else "snoozes"}", color = Muted, fontSize = 12.sp)
                    }
                }
            }
        }
    }
    editing?.let { alarm -> AlarmForm(alarm, isNew, engine, { editing = null }, { save(withDate(it.copy(enabled = true, device = here))); editing = null }, { save(alarm, delete = true); editing = null },
        onTest = { spec -> scope.launch { withContext(Dispatchers.IO) { AlarmEngine.ensureSecret(host.dao); AlarmEngine.refresh(context, host.dao, true) }; engine.startTest(spec); context.startActivity(AlarmActivity.intent(context)) } }) }
}

@Composable
internal fun AnchorSwitch(on: Boolean, label: String, onChange: (Boolean) -> Unit) {
    Box(Modifier.width(52.dp).height(44.dp).toggleable(on, role = Role.Switch, onValueChange = onChange).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.width(50.dp).height(30.dp).clip(CircleShape).background(if (on) Accent else BarFilled).padding(3.dp), contentAlignment = if (on) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(24.dp).clip(CircleShape).background(Color.White)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AlarmForm(alarm: AlarmSpec, isNew: Boolean, engine: AlarmEngine, onDismiss: () -> Unit, onSave: (AlarmSpec) -> Unit, onDelete: () -> Unit, onTest: (AlarmSpec) -> Unit) {
    var draft by remember { mutableStateOf(alarm) }
    var problem by remember { mutableStateOf<String?>(null) }
    var copying by remember { mutableStateOf(false) }
    var sure by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            copying = true; problem = null
            try { val (file, name) = withContext(Dispatchers.IO) { engine.addSound(uri) }; draft = draft.copy(sound = file, soundName = name) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Exception) { problem = e.message ?: "The music could not be used." } finally { copying = false }
        }
    }
    AnchorPanel(if (isNew) "New alarm" else "Alarm", onDismiss, buttons = {
        if (!isNew) AnchorButton(if (sure) "Really delete?" else "Delete", { if (sure) onDelete() else sure = true }, kind = if (sure) ButtonKind.Danger else ButtonKind.Quiet)
        AnchorButton("Cancel", onDismiss, kind = ButtonKind.Quiet)
        AnchorButton("Save", { onSave(draft) }, enabled = !copying)
    }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            NumberWheel(24, draft.hour, "Hour") { draft = draft.copy(hour = it) }
            Text(":", Modifier.padding(horizontal = 10.dp), color = Ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            NumberWheel(60, draft.minute, "Minute") { draft = draft.copy(minute = it) }
        }
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            DAYS.forEachIndexed { index, day ->
                val on = index in draft.weekdays
                Box(Modifier.weight(1f).height(44.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Ink else Track)
                    .toggleable(on, role = Role.Checkbox) { draft = draft.copy(weekdays = if (on) draft.weekdays - index else draft.weekdays + index) }, contentAlignment = Alignment.Center) {
                    Text(day, color = if (on) OnInk else Muted, fontSize = narrowText(13), fontWeight = FontWeight.SemiBold, maxLines = 1) }
            }
        }
        Text(if (draft.weekdays.isEmpty()) "Rings once." else "Repeats on these days.", Modifier.padding(top = 6.dp), color = Muted, fontSize = 13.sp)
        Spacer(Modifier.height(14.dp))
        AnchorTextField(draft.name, { draft = draft.copy(name = it.take(60)) }, "Name", placeholder = "Wake up")
        Spacer(Modifier.height(12.dp))
        val there = draft.sound.isBlank() || engine.soundFile(draft.sound) != null
        AnchorPickField("Music", when { copying -> "Copying…"; draft.sound.isBlank() -> "The phone's alarm sound"; else -> draft.soundName }, { picker.launch(arrayOf("audio/*", "application/ogg")) })
        if (!there) Text("This music is not on this device any more. Choose it again. Until then the phone's alarm sound is used.", Modifier.padding(top = 6.dp), color = ErrorText, fontSize = 13.sp)
        problem?.let { Text(it, Modifier.padding(top = 6.dp), color = ErrorText, fontSize = 13.sp) }
        Spacer(Modifier.height(12.dp))
        Text("Loudness", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(5.dp))
        AnchorSegments(listOf(60 to "Medium", 80 to "Loud", 100 to "Loudest"), listOf(60, 80, 100).minByOrNull { kotlin.math.abs(it - draft.volume) }!!, { draft = draft.copy(volume = it) })
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Vibrate", Modifier.weight(1f), color = Ink, fontSize = 15.sp)
            AnchorSwitch(draft.vibrate, "Vibrate") { draft = draft.copy(vibrate = it) }
        }
        Spacer(Modifier.height(8.dp))
        AnchorButton("Test it now", { onTest(draft) }, Modifier.fillMaxWidth(), ButtonKind.Secondary, enabled = !copying)
        Text("The test shows its key, and nothing is saved.", Modifier.padding(top = 6.dp), color = Muted, fontSize = 13.sp)
    }
}

/** Numbers that turn like a wheel. The one in the middle is chosen. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NumberWheel(count: Int, value: Int, label: String, onChange: (Int) -> Unit) {
    val list = rememberLazyListState(value)
    val scope = rememberCoroutineScope()
    val current by rememberUpdatedState(onChange)
    LaunchedEffect(list) { snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collect { (index, offset) -> current((index + if (offset > 70) 1 else 0).coerceIn(0, count - 1)) } }
    Box(Modifier.width(92.dp).height(156.dp).clip(RoundedCornerShape(16.dp)).background(Track), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 6.dp).clip(RoundedCornerShape(12.dp)).background(CardBg).border(1.dp, Line, RoundedCornerShape(12.dp)))
        LazyColumn(Modifier.fillMaxSize().testTag(label).semantics { contentDescription = "$label $value" }, state = list, flingBehavior = rememberSnapFlingBehavior(list),
            contentPadding = PaddingValues(vertical = 52.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            items(count) { number ->
                Box(Modifier.fillMaxWidth().height(52.dp).clickable { scope.launch { list.animateScrollToItem(number) } }, contentAlignment = Alignment.Center) {
                    Text("%02d".format(number), color = if (number == value) Ink else Muted, fontSize = if (number == value) 30.sp else 20.sp, fontWeight = if (number == value) FontWeight.Bold else FontWeight.Normal, maxLines = 1) }
            }
        }
    }
}

/** Android only lets an app ring reliably when the person allows it. Shows what is missing, and nothing when all is well. */
@SuppressLint("BatteryLife")
@Composable
private fun Permissions() {
    val context = LocalContext.current
    var round by remember { mutableIntStateOf(0) }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) round++ }
        owner.lifecycle.addObserver(observer); onDispose { owner.lifecycle.removeObserver(observer) }
    }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { round++ }
    val self = Uri.parse("package:${context.packageName}")
    fun open(action: String, data: Uri? = self) {
        runCatching { context.startActivity(Intent(action, data)) }.onFailure { runCatching { context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, self)) } } }
    val missing = remember(round) { buildList<Triple<String, String, () -> Unit>> {
        val notes = context.getSystemService(NotificationManager::class.java)
        if (!notes.areNotificationsEnabled()) add(Triple("Notifications", "Needed to show the alarm.") {
            if (Build.VERSION.SDK_INT >= 33) ask.launch(Manifest.permission.POST_NOTIFICATIONS)
            else runCatching { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) } })
        if (Build.VERSION.SDK_INT >= 31 && !context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()) add(Triple("Exact alarms", "Needed to ring at the right minute.") { open(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM) })
        if (Build.VERSION.SDK_INT >= 34 && !notes.canUseFullScreenIntent()) add(Triple("Full screen", "Needed to show the alarm on a locked screen.") { open(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT) })
        if (!context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)) add(Triple("Battery", "Stops the phone from closing ANCHOR at night.") { open(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS) })
    } }
    if (missing.isEmpty()) return
    AnchorCard {
        Text("Before you rely on it", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        missing.forEach { (name, why, fix) ->
            Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 8.dp)) { Text(name, color = Ink, fontSize = 15.sp); Text(why, color = Muted, fontSize = 13.sp) }
                AnchorButton("Allow", fix, kind = ButtonKind.Secondary)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}
