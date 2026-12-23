package com.anchor.app.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter

private val monthFormat = DateTimeFormatter.ofPattern("MMMM yyyy")
internal val longDate: DateTimeFormatter = DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy")
internal val shortDate: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, d MMM yyyy")

/** The days of a month in rows of seven, starting on Monday. Null is an empty cell. */
internal fun monthRows(month: YearMonth): List<List<LocalDate?>> {
    val before = month.atDay(1).dayOfWeek.value - 1
    val cells = List<LocalDate?>(before) { null } + (1..month.lengthOfMonth()).map { month.atDay(it) }
    return cells.chunked(7).map { row -> row + List<LocalDate?>(7 - row.size) { null } }
}

/** [week] marks the chosen day and the six after it. */
@Composable
internal fun AnchorCalendar(selected: LocalDate?, onSelect: (LocalDate) -> Unit, week: Boolean = false) {
    var month by remember { mutableStateOf(YearMonth.from(selected ?: LocalDate.now())) }
    val today = LocalDate.now()
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { month = month.minusMonths(1) }) { Icon(Icons.Rounded.ChevronLeft, "Previous month", tint = Ink) }
            Text(month.format(monthFormat), Modifier.weight(1f), color = Ink, fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            IconButton(onClick = { month = month.plusMonths(1) }) { Icon(Icons.Rounded.ChevronRight, "Next month", tint = Ink) }
        }
        Row(Modifier.fillMaxWidth()) {
            listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su").forEach {
                Text(it, Modifier.weight(1f), color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
        Spacer(Modifier.height(4.dp))
        monthRows(month).forEach { row ->
            Row(Modifier.fillMaxWidth()) {
                row.forEach { day ->
                    Box(Modifier.weight(1f).height(44.dp), contentAlignment = Alignment.Center) {
                        if (day != null) {
                            val chosen = day == selected
                            val inWeek = week && selected != null && day > selected && day <= selected.plusDays(6)
                            Box(
                                Modifier.size(40.dp).clip(CircleShape)
                                    .background(if (chosen) Ink else if (inWeek) AccentTint else Color.Transparent)
                                    .then(if (day == today) Modifier.border(1.5.dp, Accent, CircleShape) else Modifier)
                                    .selectable(chosen) { onSelect(day) }
                                    .semantics { contentDescription = day.format(longDate) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(day.dayOfMonth.toString(), color = if (chosen) Color.White else Ink, fontSize = 14.sp,
                                    maxLines = 1, softWrap = false)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun AnchorDatePanel(
    title: String, initial: LocalDate?, onDismiss: () -> Unit, onPick: (LocalDate?) -> Unit,
    text: String? = null, week: Boolean = false, clearLabel: String? = null, pickLabel: String = "Choose"
) {
    var day by remember { mutableStateOf(initial) }
    AnchorPanel(title, onDismiss, text, buttons = {
        if (clearLabel != null) AnchorButton(clearLabel, { onPick(null) }, kind = ButtonKind.Quiet)
        AnchorButton("Cancel", onDismiss, kind = ButtonKind.Quiet)
        AnchorButton(pickLabel, { onPick(day) }, enabled = day != null)
    }) { AnchorCalendar(day, { day = it }, week) }
}
