package com.anchor.app.grid

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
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
import java.time.temporal.ChronoUnit

/** The 9x9 Grid: its own pages for the day and the whole grid. Everything else is drawn by the app kit. */
internal class GridApp(private val kit: KitApp) : NativeApp {
    override val id = Grid.APP
    override val widgets get() = kit.widgets
    @Composable override fun Widget(id: String, host: AppHost) = kit.Widget(id, host)

    @Composable
    override fun Screen(host: AppHost, request: String?) {
        var page by rememberSaveable { mutableStateOf("today") }
        PageFrame(host.tablet) {
            AnchorSegments(listOf("today" to "Today", "grid" to "Grid") + kit.pages.filter { it.first != "today" }, page, { page = it })
            Spacer(Modifier.height(12.dp))
            when (page) { "today" -> GridToday(host); "grid" -> WholeGrid(host); else -> kit.Page(page, host) }
        }
    }
}

@Composable
private fun chosenGoal(model: GridModel): MutableState<String?> = rememberSaveable(model.shown?.id) { mutableStateOf(model.shown?.id) }

@Composable
private fun Head(model: GridModel, goal: GridGoal, today: LocalDate, onGoal: (String) -> Unit, content: @Composable ColumnScope.() -> Unit = {}) {
    var menu by remember { mutableStateOf(false) }
    AnchorCard {
        Box {
            Column(Modifier.fillMaxWidth().then(if (model.goals.size > 1) Modifier.clickable(role = Role.Button, onClickLabel = "Choose a grid") { menu = true } else Modifier)) {
                Text(goal.name.ifEmpty { "Your grid" } + if (model.goals.size > 1) " ▾" else "", color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold)
                Small(when { goal.finished != null -> "Reached on ${goal.finished.format(shortDate)}"; goal.due == null -> "No end date"
                    else -> ChronoUnit.DAYS.between(today, goal.due).let { if (it > 1) "$it days left" else if (it == 1L) "1 day left" else if (it == 0L) "The last day" else "The date has passed" } })
            }
            AnchorMenu(menu, { menu = false }, model.goals.map { g -> AnchorMenuItem(g.name.ifEmpty { "Your grid" }) { onGoal(g.id) } })
        }
        content()
    }
}

@Composable
private fun Nothing() = AnchorCard { Heading("No grid yet"); Small("Make your grid in Anchor on your PC. Its boxes show up here.", Modifier.padding(top = 4.dp)) }

@Composable
private fun GridToday(host: AppHost) {
    val model = host.hub.grid.collectAsState().value ?: return
    var chosen by chosenGoal(model)
    val goal = model.goals.firstOrNull { it.id == chosen } ?: model.shown ?: return Nothing()
    val today = LocalDate.now()
    var day by rememberSaveable(stateSaver = localDateSaver) { mutableStateOf(today) }
    val boxes = remember(model, goal) { model.of(goal.id) }
    Head(model, goal, today, { chosen = it }) {
        Spacer(Modifier.height(6.dp))
        Stepper(if (day == today) "Today" else day.format(DateTimeFormatter.ofPattern("EEEE, d MMMM")), true, day < today, { day = day.minusDays(1) }, { day = day.plusDays(1) }, "day")
        val (done, planned) = model.counts(boxes, day)
        FillBar(if (planned > 0) done.toFloat() / planned else 0f, Accent, Modifier.padding(top = 4.dp))
        Small(if (planned > 0) "$done of $planned done" else "Nothing planned for this day", Modifier.padding(top = 6.dp))
    }
    Spacer(Modifier.height(12.dp))
    val areas = model.on(goal.id, day)
    if (areas.isEmpty()) AnchorCard { Small("No boxes for this day.") }
    val cards = areas.map<Triple<GridArea, List<GridBox>, List<GridBox>>, @Composable () -> Unit> { (area, routines, steps) -> { AreaCard(model, area, routines, steps, day, today, host) } }
    val columns = if (host.tablet) 3 else 1
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        repeat(columns) { c -> Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(12.dp)) { cards.filterIndexed { i, _ -> i % columns == c }.forEach { it() } } }
    }
}

@Composable
private fun AreaCard(model: GridModel, area: GridArea, routines: List<GridBox>, steps: List<GridBox>, day: LocalDate, today: LocalDate, host: AppHost) {
    AnchorCard {
        Row(Modifier.fillMaxWidth()) {
            Text(area.name.ifEmpty { "Area ${area.slot + 1}" }, Modifier.weight(1f), color = graphText(area.slot), fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (routines.isNotEmpty()) Text("${routines.count { it.doneOn(day) }} of ${routines.size}", color = Muted, fontSize = 13.sp)
        }
        routines.forEach { BoxRow(model, it, area, day, today, host) }
        if (steps.isNotEmpty()) { Small("One time", Modifier.padding(top = 8.dp)); steps.forEach { BoxRow(model, it, area, day, today, host) } }
    }
}

@Composable
private fun BoxRow(model: GridModel, box: GridBox, area: GridArea, day: LocalDate, today: LocalDate, host: AppHost) {
    val done = box.doneOn(day)
    fun toggle(on: Boolean) = host.act(Act(listOf(model.tick(box, day, on, LocalDateTime.now()))))
    Row(Modifier.fillMaxWidth().clickable(onClickLabel = if (done) "Take back" else "Done") { toggle(!done) }, verticalAlignment = Alignment.CenterVertically) {
        RoundTick(done, graphColor(area.slot), box.name.ifEmpty { "Box" }, Modifier.offset(x = (-10).dp), onChange = ::toggle)
        Text(box.name.ifEmpty { "Box" }, Modifier.weight(1f).offset(x = (-4).dp).padding(vertical = 6.dp), color = if (done) Muted else Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
        if (box.once) box.due?.let { Small(it.format(DateTimeFormatter.ofPattern("d MMM")), color = if (!done && it < today) ErrorText else Muted) }
        else {
            val streak = remember(box, today) { box.streak(today) }
            if (streak > 1) { Icon(Icons.Rounded.LocalFireDepartment, "In a row", tint = graphColor(area.slot), modifier = Modifier.size(15.dp)); Text(" $streak", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold) }
        }
    }
}

/** All 81 places. A place lights up when it was done today. */
@Composable
private fun WholeGrid(host: AppHost) {
    val model = host.hub.grid.collectAsState().value ?: return
    var chosen by chosenGoal(model)
    val goal = model.goals.firstOrNull { it.id == chosen } ?: model.shown ?: return Nothing()
    val today = LocalDate.now()
    val areas = model.areas.getValue(goal.id)
    var open by rememberSaveable { mutableIntStateOf(areas.indexOfFirst { it.all().isNotEmpty() }.coerceAtLeast(0)) }
    @Composable fun picture() = AnchorCard {
        Column(Modifier.fillMaxWidth().aspectRatio(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (row in 0..2) Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (column in 0..2) {
                    val place = row * 3 + column
                    if (place == 4) Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(Ink).padding(6.dp), contentAlignment = Alignment.Center) {
                        Text(goal.name.ifEmpty { "Goal" }, color = OnInk, fontSize = narrowText(12), fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis) }
                    else {
                        val slot = if (place > 4) place - 1 else place
                        val area = areas[slot]
                        Column(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(12.dp)).background(if (slot == open) Track else Color.Transparent).clickable { open = slot }
                            .semantics { contentDescription = area.name.ifEmpty { "Area ${slot + 1}" } }.padding(4.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            for (r in 0..2) Row(Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                for (c in 0..2) {
                                    val p = r * 3 + c
                                    val box = if (p == 4) null else area.boxes[if (p > 4) p - 1 else p]
                                    val color = graphColor(slot)
                                    Box(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(5.dp)).background(when {
                                        p == 4 -> if (area.name.isNotEmpty() || area.all().isNotEmpty()) color else BarEmpty
                                        box == null -> if (slot == open) BarEmpty else Track
                                        box.doneOn(today) || (box.once && box.doneDay != null) -> color
                                        else -> color.copy(alpha = .28f) }))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    @Composable fun detail() {
        val area = areas[open]
        AnchorCard {
            Text(area.name.ifEmpty { "Area ${open + 1}" }, color = graphText(open), fontSize = 17.sp, fontWeight = FontWeight.Bold)
            if (area.category.isNotEmpty()) Small("Counts for ${area.category}")
            if (area.all().isEmpty()) Small("No boxes here yet.", Modifier.padding(top = 6.dp))
            area.all().forEach { box ->
                Row(Modifier.fillMaxWidth().padding(vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(10.dp).clip(RoundedCornerShape(3.dp)).background(graphColor(open).copy(alpha = if (box.doneOn(today) || box.doneDay != null) 1f else .35f)))
                    Spacer(Modifier.width(10.dp))
                    Text(box.name.ifEmpty { "Box" }, Modifier.weight(1f), color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Small(if (box.once) box.doneDay?.let { "done ${it.format(DateTimeFormatter.ofPattern("d MMM"))}" } ?: "one time" else if (box.weekdays.isEmpty()) "every day" else box.weekdays.sorted().joinToString(" ") { listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")[it] })
                }
            }
        }
    }
    Head(model, goal, today, { chosen = it })
    Spacer(Modifier.height(12.dp))
    if (host.tablet) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) { Column(Modifier.weight(1.1f)) { picture() }; Column(Modifier.weight(1f)) { detail() } }
    else { picture(); Spacer(Modifier.height(12.dp)); detail() }
}
