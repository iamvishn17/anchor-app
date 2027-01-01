package com.anchor.app.power

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.AppHost
import com.anchor.app.NativeApp
import com.anchor.app.PageFrame
import com.anchor.app.kit.KitApp
import com.anchor.app.localDateSaver
import com.anchor.app.rules.*
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** Attack Mode: its own page for the day. Everything else of its package is drawn by the app kit. */
internal class AttackApp(private val kit: KitApp) : NativeApp {
    override val id = Attack.APP
    override val widgets get() = kit.widgets
    @Composable override fun Widget(id: String, host: AppHost) = kit.Widget(id, host)

    @Composable
    override fun Screen(host: AppHost, request: String?) {
        var page by rememberSaveable { mutableStateOf("today") }
        PageFrame(host.tablet) {
            AnchorSegments(listOf("today" to "Today") + kit.pages.filter { it.first != "today" }, page, { page = it })
            Spacer(Modifier.height(12.dp))
            if (page == "today") AttackToday(host) else kit.Page(page, host)
        }
    }
}

/** The app's sign: three arcs, one for each power, filled with done out of planned. */
@Composable
private fun PowerRing(model: AttackModel, day: LocalDate, size: Dp, faded: Boolean, label: @Composable () -> Unit) {
    val rows = model.day(day)
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = this.size.width * .13f
            val box = Size(this.size.width - w, this.size.height - w)
            rows.forEachIndexed { slot, (done, planned) ->
                val start = -90f + slot * 120f + 14f
                drawArc(Track, start, 92f, false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
                if (!faded && planned > 0 && done > 0) drawArc(graphColor(model.powers[slot].color), start, 92f * done / planned, false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
            }
        }
        label()
    }
}

@Composable
private fun AttackToday(host: AppHost) {
    val model = host.hub.attack.collectAsState().value ?: return
    val today = LocalDate.now()
    var day by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(today) }
    val first = monday(day)
    val week = first.daysTo(first.plusDays(6))
    if (model.all.isEmpty()) { AnchorCard { Heading("Your week is empty"); Small("Set up your week in Attack Mode on your PC, or add tasks on the Week page.", Modifier.padding(top = 4.dp)) }; return }
    AnchorCard {
        val number = ((first.toEpochDay() - model.firstWeek(today).toEpochDay()) / 7 + 1).coerceAtLeast(1)
        Stepper("Week $number", first > model.firstWeek(today), first.plusWeeks(1) <= today, { day = first.minusDays(1) }, { day = minOf(first.plusWeeks(2).minusDays(1), today) }, "week")
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            week.forEach { d ->
                Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(if (d == day) Track else Color.Transparent).clickable(enabled = d <= today) { day = d }
                    .semantics { contentDescription = d.format(longDate) }.padding(vertical = 7.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    PowerRing(model, d, if (host.tablet) 54.dp else 38.dp, d > today) { Text("${d.dayOfMonth}", color = if (d > today) Disabled else Ink, fontSize = narrowText(if (host.tablet) 16 else 12), fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false) }
                    Spacer(Modifier.height(4.dp))
                    Text(d.dayOfWeek.name.take(1), color = if (d == today) Ink else Muted, fontSize = narrowText(11), fontWeight = if (d == today) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
                }
            }
        }
        val (done, planned) = week.filter { it <= today }.map { model.counts(it) }.let { rows -> rows.sumOf { it.first } to rows.sumOf { it.second } }
        if (planned > 0) Small("${Math.round(100.0 * done / planned)}% of this week so far, your goal is ${model.target}%", Modifier.padding(top = 10.dp))
    }
    Spacer(Modifier.height(12.dp))
    Heading(if (day == today) "Today" else day.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")))
    Spacer(Modifier.height(8.dp))
    val cards = model.powers.map<Power, @Composable (Modifier) -> Unit> { power -> { modifier -> PowerCard(model, power, day, host, modifier) } }
    if (host.tablet) Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(14.dp)) { cards.forEach { it(Modifier.weight(1f).fillMaxHeight()) } }
    else Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { cards.forEach { it(Modifier.fillMaxWidth()) } }
    Spacer(Modifier.height(12.dp))
    val saved = model.notes[day].orEmpty()
    var note by remember(day, saved) { mutableStateOf(saved) }
    AnchorCard {
        fun save() = host.act(Act(listOf(model.note(day, note))))
        AnchorTextField(note, { note = it.take(400) }, "One line about this day", placeholder = "If you like", onDone = { save() })
        if (note != saved) { Spacer(Modifier.height(10.dp)); AnchorButton("Save", { save() }) }
    }
}

@Composable
private fun PowerCard(model: AttackModel, power: Power, day: LocalDate, host: AppHost, modifier: Modifier) {
    val color = graphColor(power.color)
    val rows = model.on(day, power.slot)
    val done = rows.count { day in it.ticks }
    Surface(modifier, shape = RoundedCornerShape(18.dp), color = CardBg, border = BorderStroke(1.5.dp, if (rows.isNotEmpty() && done == rows.size) color else Line)) {
        Column(Modifier.background(color.copy(alpha = if (rows.isNotEmpty() && done == rows.size) .16f else 0f)).padding(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(power.name, Modifier.weight(1f), color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Text(if (rows.isEmpty()) "" else if (done == rows.size) "Full" else "$done of ${rows.size}", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            }
            if (rows.isEmpty()) Small("Nothing planned for this day.", Modifier.padding(top = 4.dp))
            rows.forEach { task ->
                val ticked = day in task.ticks
                fun toggle(on: Boolean) = host.act(Act(listOf(model.tick(task, day, on, LocalDateTime.now()))))
                Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (ticked) "Take back" else "Done") { toggle(!ticked) }, verticalAlignment = Alignment.CenterVertically) {
                    RoundTick(ticked, color, task.name, Modifier.offset(x = (-10).dp), onChange = ::toggle)
                    Text(task.name, Modifier.weight(1f).offset(x = (-4).dp).padding(vertical = 6.dp), color = if (ticked) Muted else Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
    }
}
