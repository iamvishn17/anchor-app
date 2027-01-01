package com.anchor.app.balance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.PageFrame
import com.anchor.app.hub.BalanceState
import com.anchor.app.localDateSaver
import com.anchor.app.rules.*
import com.anchor.app.ui.components.*
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.sqrt

private val LONG = DateTimeFormatter.ofPattern("EEEE, d MMMM")
private val MONTH = DateTimeFormatter.ofPattern("MMMM yyyy")
private val SHORT = DateTimeFormatter.ofPattern("d MMM")
private fun percent(value: Double?) = value?.let { "${Math.round(it * 100)}%" } ?: "–"

/** One piece for every category. It fills from the middle, so a round wheel is a balanced day. */
@Composable
private fun Wheel(day: BalanceDay, size: Dp) {
    Box(Modifier.size(size).semantics { contentDescription = "${Balance.show(day.score)} out of 10" }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val slices = day.slices
            if (slices.isEmpty()) { drawCircle(Track); return@Canvas }
            val sweep = 360f / slices.size
            val gap = if (slices.size > 1) 3f else 0f
            val inner = .4f                                                  // the hole takes 40 % of the width
            slices.forEachIndexed { i, slice ->
                val start = -90f - sweep / 2 + i * sweep + gap / 2
                drawArc(Track, start, sweep - gap, true)
                if (slice.fill > 0) {
                    val reach = sqrt(inner * inner + (1 - inner * inner) * slice.fill.toFloat())       // equal fill, equal area
                    val w = this.size.width * reach
                    drawArc(graphColor(slice.category.color), start, sweep - gap, true, Offset((this.size.width - w) / 2, (this.size.height - w) / 2), Size(w, w))
                }
            }
            drawCircle(CardBg, this.size.width * inner / 2)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(Balance.show(day.score), color = Ink, fontSize = (size.value * .17f).sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
            if (size >= 130.dp) Text("out of 10", color = Muted, fontSize = narrowText(10), maxLines = 1, softWrap = false)
        }
    }
}

/** Columns from 0 to 10, made of what every category gave. */
@Composable
private fun DayColumns(balance: Balance, days: List<LocalDate>, chosen: LocalDate?, height: Dp, onSelect: ((LocalDate) -> Unit)? = null) {
    val many = days.size > 7
    val gap = if (many) 2.dp else 7.dp
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().height(height), horizontalArrangement = Arrangement.spacedBy(gap)) {
            days.forEach { date ->
                val day = balance.day(date)
                Box(Modifier.weight(1f).fillMaxHeight().then(if (onSelect != null && date <= balance.today) Modifier.clickable(onClickLabel = date.format(LONG)) { onSelect(date) } else Modifier)
                    .semantics { contentDescription = "${date.format(LONG)}: ${Balance.show(day.score)}" }, contentAlignment = Alignment.BottomCenter) {
                    val score = day.score
                    if (score == null || score < .15) Box(Modifier.fillMaxWidth(.84f).height(3.dp).clip(RoundedCornerShape(2.dp)).background(if (date > balance.today) Track else BarEmpty))
                    else Column(Modifier.fillMaxWidth(.84f).fillMaxHeight((score / 10).toFloat().coerceIn(.02f, 1f)).clip(RoundedCornerShape(5.dp)), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                        day.slices.filter { it.fill > .005 }.reversed().forEach { Box(Modifier.fillMaxWidth().weight(it.fill.toFloat()).background(graphColor(it.category.color).copy(alpha = if (chosen == null || chosen == date) 1f else .5f))) }
                    }
                }
            }
        }
        Spacer(Modifier.height(5.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            days.forEach { date -> Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Text(if (!many) date.dayOfWeek.name.take(1) else if (date.dayOfMonth % 5 == 0) "${date.dayOfMonth}" else "", Modifier.wrapContentWidth(unbounded = true), color = if (date == chosen || (chosen == null && date == balance.today)) Ink else Muted,
                    fontSize = narrowText(11), fontWeight = if (date == balance.today) FontWeight.Bold else FontWeight.Normal, maxLines = 1, softWrap = false) } }
        }
    }
}

/** The wide tile on top of the Dashboard. */
@Composable
internal fun BalanceTile(state: BalanceState?, tablet: Boolean, onOpen: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).then(if (state?.on == true) Modifier.clickable(onClick = onOpen) else Modifier), shape = RoundedCornerShape(18.dp), color = CardBg, border = BorderStroke(1.dp, Line)) {
        val balance = state?.balance
        if (state == null) { Spacer(Modifier.height(if (tablet) 210.dp else 64.dp)); return@Surface }
        if (balance == null) { Small("Turn on Balance in Anchor on your PC.", Modifier.padding(18.dp)); return@Surface }
        val day = balance.day(balance.today)
        val week = (6L downTo 0L).map { balance.today.minusDays(it) }
        @Composable fun words() {
            Text("Balance", color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Text(Balance.words(day.score), color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        @Composable fun bars() = day.slices.forEach { slice ->
            Row(Modifier.fillMaxWidth().padding(top = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(slice.category.name, Modifier.weight(1f), color = Ink, fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.width(6.dp))
                FillBar(slice.fill.toFloat(), graphColor(slice.category.color), Modifier.weight(1.1f), 6.dp)
            }
        }
        Column(Modifier.padding(16.dp)) {
            if (day.slices.isEmpty()) { words(); Small("No app fills a category yet. Choose them in Anchor on your PC."); return@Column }
            if (tablet) Row(verticalAlignment = Alignment.CenterVertically) {
                Wheel(day, 170.dp); Spacer(Modifier.width(24.dp))
                Column(Modifier.weight(1f)) { words(); bars() }; Spacer(Modifier.width(28.dp))
                Column(Modifier.weight(1f)) { Small("Last 7 days"); Spacer(Modifier.height(10.dp)); DayColumns(balance, week, null, 120.dp) }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) { Wheel(day, 128.dp); Spacer(Modifier.width(16.dp)); Column(Modifier.weight(1f)) { words(); bars() } }
                Spacer(Modifier.height(16.dp))
                DayColumns(balance, week, null, 64.dp)
            }
        }
    }
}

@Composable
internal fun BalanceScreen(state: BalanceState?, tablet: Boolean) {
    val balance = state?.balance
    if (state == null) return
    PageFrame(tablet) {
        if (balance == null) { AnchorCard { Heading("Balance is off"); Small("Turn on Balance in Anchor on your PC. Your days then get a score here too, out of 10.", Modifier.padding(top = 4.dp)) }; return@PageFrame }
        var span by rememberSaveable { mutableStateOf("day") }
        var day by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(balance.today) }
        AnchorSegments(listOf("day" to "Day", "week" to "Week", "month" to "Month"), span, { span = it })
        Spacer(Modifier.height(12.dp))
        val today = balance.today
        val first = when (span) { "week" -> monday(day); "month" -> day.withDayOfMonth(1); else -> day }
        val days = when (span) { "week" -> first.daysTo(first.plusDays(6)); "month" -> first.daysTo(first.plusMonths(1).minusDays(1)); else -> (6L downTo 0L).map { maxOf(day.plusDays(3).coerceAtMost(today), day).minusDays(it) } }
        fun move(step: Long) { day = (when (span) { "week" -> day.plusWeeks(step); "month" -> first.plusMonths(step).let { if (step < 0) it.withDayOfMonth(it.lengthOfMonth()) else it }; else -> day.plusDays(step) }).coerceAtMost(today) }
        val later = when (span) { "week" -> first.plusWeeks(1) <= today; "month" -> first.plusMonths(1) <= today; else -> day < today }
        val title = when (span) { "week" -> "${first.format(SHORT)} to ${first.plusDays(6).format(SHORT)}"; "month" -> first.format(MONTH); else -> if (day == today) "Today" else day.format(LONG) }
        @Composable fun head() = AnchorCard {
            Stepper(title, true, later, { move(-1) }, { move(1) }, span)
            Spacer(Modifier.height(8.dp))
            if (span == "day") {
                val one = balance.day(day)
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Wheel(one, 190.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(Balance.words(one.score), color = Ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    if (day == today) Small(balance.hint())
                }
                Spacer(Modifier.height(16.dp))
                DayColumns(balance, days, day, 80.dp) { day = it }
            } else {
                val rated = days.filter { balance.day(it).score != null }
                Row(Modifier.fillMaxWidth()) {
                    Figure("Average", Balance.show(balance.average(days)), Modifier.weight(1f))
                    Figure("Recorded days", "${rated.size}", Modifier.weight(1f))
                    Figure("7 or more", "${rated.count { Math.round(balance.day(it).score!! * 10) >= 70 }}", Modifier.weight(1f))
                }
                Spacer(Modifier.height(14.dp))
                DayColumns(balance, days, null, 170.dp) { day = it; span = "day" }
            }
        }
        @Composable fun detail() = AnchorCard {
            if (span == "day") {
                val one = balance.day(day)
                Heading("What filled it")
                if (one.slices.isEmpty()) Small("No app fills a category on this day.", Modifier.padding(top = 6.dp))
                one.slices.forEach { slice ->
                    CategoryRow(slice.category, slice.fill)
                    slice.given.forEach { given ->
                        balance.parts[given.part]?.let { part ->
                            Row(Modifier.fillMaxWidth().padding(start = 20.dp, top = 3.dp)) {
                                Small(state.nameOf(part), Modifier.weight(1f))
                                Small(given.value?.let { percent(it) } ?: "nothing yet")
                            }
                        }
                    }
                }
            } else {
                Heading("Categories, on average")
                val list = balance.categories(days)
                if (list.isEmpty()) Small("Nothing recorded in this time.", Modifier.padding(top = 6.dp))
                list.forEach { CategoryRow(it, balance.fill(it.id, days)) }
            }
            Small("10 out of 10 is a balanced day, not the day with the most work.", Modifier.padding(top = 16.dp))
        }
        if (tablet) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) { Column(Modifier.weight(1.3f)) { head() }; Column(Modifier.weight(1f)) { detail() } }
        else { head(); Spacer(Modifier.height(12.dp)); detail() }
    }
}

@Composable
private fun CategoryRow(category: Category, fill: Double?) {
    Row(Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(10.dp).clip(CircleShape).background(graphColor(category.color)))
        Spacer(Modifier.width(10.dp))
        Text(category.name, Modifier.weight(1f), color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        Text(percent(fill), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
    FillBar((fill ?: 0.0).toFloat(), graphColor(category.color))
}

@Composable
private fun Figure(label: String, value: String, modifier: Modifier) = Column(modifier) {
    Text(value, color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
    Text(label, color = Muted, fontSize = 12.sp)
}
