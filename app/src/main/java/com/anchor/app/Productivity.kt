package com.anchor.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.launch

internal fun percent(value: Double?): String =
    value?.let { String.format(Locale.US, "%.0f%%", it) } ?: "–"

/** Columns from 0 to 100. A day without a score shows only the empty base. */
@Composable
internal fun ScoreBars(
    days: List<LocalDate>, scores: Map<String, Double?>, highlighted: LocalDate, modifier: Modifier = Modifier,
    onSelect: ((LocalDate) -> Unit)? = null
) {
    val narrow = days.size > 7
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (narrow) 2.dp else 6.dp)) {
        days.forEach { day ->
            val value = scores[day.toString()]
            Column(
                Modifier.weight(1f).fillMaxHeight()
                    .then(if (onSelect != null) Modifier.clickable { onSelect(day) } else Modifier),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.BottomCenter) {
                    val share = ((value ?: 0.0) / 100.0).toFloat().coerceIn(.03f, 1f)
                    Box(Modifier.fillMaxWidth(.78f).fillMaxHeight(share)
                        .clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))
                        .background(if (value == null) BarEmpty else if (day == highlighted) Accent else BarFilled))
                }
                Spacer(Modifier.height(4.dp))
                val label = if (!narrow) day.dayOfWeek.name.take(1)
                    else if (day.dayOfMonth % 5 == 0) day.dayOfMonth.toString() else ""
                Text(label, fontSize = narrowText(11), maxLines = 1, softWrap = false, color = if (day == highlighted) Ink else Muted)
            }
        }
    }
}

@Composable
private fun ScoreGauge(score: Double?, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, maxHeight * 1.7f, 190.dp)
        Box(Modifier.width(width).height(width * .58f), contentAlignment = Alignment.BottomCenter) {
            Canvas(Modifier.fillMaxSize()) {
                val stroke = size.width * .1f
                val box = Size(size.width - stroke, size.width - stroke)
                val start = Offset(stroke / 2, stroke / 2)
                drawArc(BarEmpty, 180f, 180f, false, start, box, style = Stroke(stroke, cap = StrokeCap.Round))
                val sweep = 180f * ((score ?: 0.0) / 100.0).toFloat().coerceIn(0f, 1f)
                if (score != null && sweep > 0f)
                    drawArc(Accent, 180f, sweep, false, start, box, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            Text(percent(score), color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
    }
}

/** The two permanent Dashboard tiles. They have the same size as every other tile. */
@Composable
internal fun ProductivityTiles(tasks: List<TaskItem>, gap: Int, onOpen: () -> Unit) {
    val today = LocalDate.now()
    val days = (6 downTo 0).map { today.minusDays(it.toLong()) }
    val scores by produceState<Map<String, Double?>>(emptyMap(), tasks, today) {
        val reader = RecordReader { tasks }
        val result = mutableMapOf<String, Double?>()
        for (day in days) result[day.toString()] = NativeAppRegistry.score(day, reader)
        value = result
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
        TileFrame("Productivity", "Last 7 days", Modifier.weight(1f), onClick = onOpen, scroll = false) {
            ScoreBars(days, scores, today, Modifier.weight(1f))
        }
        TileFrame("Today's score", "All your apps", Modifier.weight(1f), onClick = onOpen, scroll = false) {
            val score = scores[today.toString()]
            ScoreGauge(score, Modifier.fillMaxWidth().weight(1f))
            if (score == null) Text("Nothing due today", Modifier.align(Alignment.CenterHorizontally), color = Muted, fontSize = 12.sp, maxLines = 1)
        }
    }
}

@Composable
internal fun ProductivityScreen(
    db: TaskDatabase, tasks: List<TaskItem>, apps: List<InstalledApp>, revision: Int,
    tablet: Boolean, onChanged: () -> Unit
) {
    val today = LocalDate.now()
    var selectedDay by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(today) }
    var period by rememberSaveable { mutableIntStateOf(7) }
    var selectedApps by remember { mutableStateOf(listOf("task-tracker")) }
    var showApps by remember { mutableStateOf(false) }
    var showDays by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(revision) { selectedApps = db.productivityApps() }
    val days = (period - 1 downTo 0).map { today.minusDays(it.toLong()) }
    val scores by produceState<Map<String, Double?>>(emptyMap(), selectedApps, tasks, period, selectedDay) {
        val reader = RecordReader { tasks }
        val result = mutableMapOf<String, Double?>()
        for (day in (days + selectedDay).distinct()) {
            val values = selectedApps.mapNotNull { NativeAppRegistry.get(it)?.score(day, reader) }
            result[day.toString()] = if (values.isEmpty()) null else values.average()
        }
        value = result
    }
    val appScores by produceState<Map<String, Double?>>(emptyMap(), selectedApps, tasks, selectedDay) {
        val reader = RecordReader { tasks }
        val result = mutableMapOf<String, Double?>()
        for (id in selectedApps) result[id] = NativeAppRegistry.get(id)?.score(selectedDay, reader)
        value = result
    }
    PageFrame(tablet) {
        AnchorSegments(listOf(7 to "Last 7 days", 30 to "Last 30 days"), period, { period = it })
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            Text("Daily score", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(12.dp))
            ScoreBars(days, scores, selectedDay, Modifier.height(170.dp)) { selectedDay = it }
        }
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            Text(selectedDay.format(longDate), color = Muted, fontSize = 13.sp)
            Text(scores[selectedDay.toString()]?.let { percent(it) } ?: "No data", color = Ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(8.dp))
            selectedApps.forEach { id ->
                val value = appScores[id]
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(apps.firstOrNull { it.id == id }?.name ?: id, Modifier.weight(1f), color = Ink, fontSize = 14.sp)
                    Text(if (!NativeAppRegistry.isNativeApp(id)) "Scored on Windows" else value?.let { percent(it) } ?: "No data",
                        color = Muted, fontSize = 13.sp)
                }
                Spacer(Modifier.height(6.dp))
                Box(Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp)).background(Track)) {
                    if (value != null) Box(Modifier.fillMaxHeight().fillMaxWidth((value / 100).toFloat().coerceIn(0f, 1f))
                        .clip(RoundedCornerShape(4.dp)).background(Accent))
                }
            }
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AnchorButton("Choose day", { showDays = true }, Modifier.weight(1f), ButtonKind.Secondary)
                AnchorButton("Choose apps", { showApps = true }, Modifier.weight(1f), ButtonKind.Secondary)
            }
        }
    }
    if (showDays) AnchorDatePanel("Choose a day", selectedDay, { showDays = false },
        { picked -> picked?.let { selectedDay = it }; showDays = false }, pickLabel = "Show day")
    if (showApps) {
        var draft by remember { mutableStateOf(selectedApps) }
        AnchorPanel("Productivity apps", { showApps = false }, "Choose the apps that count towards your score.", buttons = {
            AnchorButton("Cancel", { showApps = false }, kind = ButtonKind.Quiet)
            AnchorButton("Save", { scope.launch { db.saveProductivityApps(draft); selectedApps = draft; showApps = false; onChanged() } })
        }) {
            val choices = apps.filter { NativeAppRegistry.isNativeApp(it.id) }
            if (choices.isEmpty()) Text("No installed app has a score yet.", color = Muted, fontSize = 14.sp)
            choices.forEach { app ->
                fun toggle() { draft = if (app.id in draft) draft - app.id else draft + app.id }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                    AnchorCheckBox(app.id in draft, { toggle() }, app.name)
                    Spacer(Modifier.width(6.dp))
                    Text(app.name, color = Ink, fontSize = 15.sp)
                }
            }
        }
    }
}
