package com.anchor.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.productivity.ProductivityReport
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.util.Locale
import kotlinx.coroutines.launch

internal fun percent(value: Double?): String = value?.let { String.format(Locale.US, "%.0f%%", it) } ?: "–"

/** The same colours, in the same order, as the PC. */
private val APP_COLORS = listOf(0xFFE8602C, 0xFF2F6BFF, 0xFFD99A00, 0xFF0E9AA7, 0xFF8B5CF6, 0xFF5B8C2A, 0xFFC0399F, 0xFF12A150).map { Color(it) }
private fun ProductivityReport.color(id: String) = APP_COLORS[(colorOf[id] ?: 0) % APP_COLORS.size]

/** Columns from 0 to 100, built from the points of every app, with the target as a dashed line. */
@Composable
private fun ScoreBars(report: ProductivityReport, days: List<LocalDate>, chosen: LocalDate, modifier: Modifier = Modifier, onSelect: ((LocalDate) -> Unit)? = null) {
    val narrow = days.size > 7
    val target = report.settings.target / 100f
    Column(modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().weight(1f).drawWithContent {
            drawContent()
            val y = size.height * (1 - target)
            drawLine(Muted.copy(alpha = .55f), Offset(0f, y), Offset(size.width, y), 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx())))
        }, horizontalArrangement = Arrangement.spacedBy(if (narrow) 2.dp else 6.dp)) {
            days.forEach { day ->
                val total = remember(report, day) { report.day(day) }
                Box(Modifier.weight(1f).fillMaxHeight().then(if (onSelect != null) Modifier.clickable(onClickLabel = day.format(longDate)) { onSelect(day) } else Modifier), contentAlignment = Alignment.BottomCenter) {
                    val score = total.score
                    if (score == null || score < 1) Box(Modifier.fillMaxWidth(.78f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (day == chosen) Accent else BarEmpty))
                    else Column(Modifier.fillMaxWidth(.78f).fillMaxHeight((score / 100).toFloat().coerceIn(.02f, 1f)).clip(RoundedCornerShape(topStart = 5.dp, topEnd = 5.dp))) {
                        total.apps.filter { it.points > 0 }.reversed().forEach { part ->
                            Box(Modifier.fillMaxWidth().weight(part.points.toFloat()).background(report.color(part.appId).copy(alpha = if (onSelect == null || day == chosen) 1f else .55f))) }
                    }
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (narrow) 2.dp else 6.dp)) {
            days.forEach { day ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(if (!narrow) day.dayOfWeek.name.take(1) else if (day.dayOfMonth % 5 == 0) day.dayOfMonth.toString() else "",
                        Modifier.wrapContentWidth(unbounded = true), fontSize = narrowText(11), maxLines = 1, softWrap = false, color = if (day == chosen) Ink else Muted) }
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
                if (sweep > 0f) drawArc(Accent, 180f, sweep, false, start, box, style = Stroke(stroke, cap = StrokeCap.Round))
            }
            Text(percent(score), color = Ink, fontSize = 24.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
    }
}

/** The two permanent Dashboard tiles. They stand in the same grid as all others. */
internal fun productivityTiles(report: ProductivityReport?, onOpen: () -> Unit): List<@Composable (Modifier) -> Unit> = listOf(
    { modifier ->
        val today = LocalDate.now()
        TileFrame("Productivity", "Last 7 days", modifier, onClick = onOpen, scroll = false) {
            if (report != null) ScoreBars(report, (6L downTo 0L).map { today.minusDays(it) }, today, Modifier.weight(1f))
        }
    },
    { modifier ->
        val total = remember(report, LocalDate.now()) { report?.day(LocalDate.now()) }
        val apps = total?.apps?.count { it.part != null } ?: 0
        TileFrame("Today's score", if (apps == 0) "All your apps" else "From $apps ${if (apps == 1) "app" else "apps"}", modifier, onClick = onOpen, scroll = false) {
            if (total != null) {
                ScoreGauge(total.score, Modifier.fillMaxWidth().weight(1f))
                if (total.score == null) Text("Nothing scored yet", Modifier.align(Alignment.CenterHorizontally), color = Muted, fontSize = 12.sp, maxLines = 1)
            }
        }
    }
)

@Composable
internal fun ProductivityScreen(db: TaskDatabase, report: ProductivityReport?, tablet: Boolean, onChanged: () -> Unit) {
    val today = LocalDate.now()
    var selected by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(today) }
    var period by rememberSaveable { mutableIntStateOf(7) }
    var showApps by remember { mutableStateOf(false) }
    var showDays by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    if (report == null) return
    val days = (period - 1 downTo 0).map { today.minusDays(it.toLong()) }
    val total = report.day(selected)
    PageFrame(tablet) {
        AnchorSegments(listOf(7 to "Last 7 days", 30 to "Last 30 days"), period, { period = it })
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            ScoreBars(report, days, selected, Modifier.height(190.dp)) { selected = it }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.fillMaxWidth()) {
                Figure("Average", percent(report.average(days)), Modifier.weight(1f))
                Figure("Target", "${report.settings.target}%", Modifier.weight(1f))
                val streak = report.streak()
                Figure("Streak", "$streak ${if (streak == 1) "day" else "days"}", Modifier.weight(1f))
            }
        }
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            Text(selected.format(longDate) + if (total.off) " · day off" else "", color = Muted, fontSize = 13.sp)
            Text(total.score?.let { percent(it) } ?: "No data", color = Ink, fontSize = 32.sp, fontWeight = FontWeight.Bold)
            total.apps.forEach { item ->
                Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 5.dp).size(10.dp).clip(CircleShape).background(report.color(item.appId)))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(report.nameOf(item.appId), color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                        Text(item.part?.detail ?: if (report.canScore(item.appId)) "Nothing on this day" else "Its score is not shared by the PC yet", color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
                    }
                    Text(item.part?.let { percent(it.score) } ?: "–", color = if (item.part == null) Muted else Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                }
            }
            if (total.apps.isEmpty()) Text("No app counts towards your score. Choose at least one.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(16.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AnchorButton("Choose day", { showDays = true }, Modifier.weight(1f), ButtonKind.Secondary)
                AnchorButton("Choose apps", { showApps = true }, Modifier.weight(1f), ButtonKind.Secondary)
            }
        }
    }
    if (showDays) AnchorDatePanel("Choose a day", selected, { showDays = false },
        { picked -> picked?.let { selected = it }; showDays = false }, pickLabel = "Show day")
    if (showApps) {
        var draft by remember { mutableStateOf(report.counted) }
        var weights by remember { mutableStateOf(emptyMap<String, Int>()) }
        AnchorPanel("Productivity apps", { showApps = false }, "Choose what counts towards your score and how much. PC apps are here too. The choice is the same on all your devices.", buttons = {
            AnchorButton("Cancel", { showApps = false }, kind = ButtonKind.Quiet)
            AnchorButton("Save", { scope.launch { db.saveProductivityApps(draft, weights); showApps = false; onChanged() } })
        }) {
            if (report.choices.isEmpty()) Text("None of your apps has a score yet.", color = Muted, fontSize = 14.sp)
            report.choices.forEach { id ->
                val on = id in draft
                fun toggle() { draft = if (on) draft - id else draft + id }
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable { toggle() }, verticalAlignment = Alignment.CenterVertically) {
                    AnchorCheckBox(on, { toggle() }, report.nameOf(id))
                    Spacer(Modifier.width(6.dp))
                    Text(report.nameOf(id), color = Ink, fontSize = 15.sp)
                }
                if (on) { AnchorSegments(listOf(1 to "Low", 2 to "Normal", 3 to "High"), weights[id] ?: report.weight(id), { weights = weights + (id to it) }); Spacer(Modifier.height(10.dp)) }
            }
        }
    }
}

@Composable
private fun Figure(label: String, value: String, modifier: Modifier) {
    Column(modifier) {
        Text(value, color = Ink, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Muted, fontSize = 12.sp)
    }
}
