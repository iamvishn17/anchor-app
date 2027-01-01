package com.anchor.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The round tick of Tasks, Attack Mode and the Grid. */
@Composable
internal fun RoundTick(done: Boolean, color: Color, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, onChange: (Boolean) -> Unit) {
    Box(modifier.size(44.dp).clip(CircleShape).toggleable(done, enabled, Role.Checkbox, onChange).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(24.dp).clip(CircleShape).background(if (done) color else Color.Transparent).border(2.dp, if (enabled || done) color else Disabled, CircleShape), contentAlignment = Alignment.Center) {
            if (done) Icon(Icons.Rounded.Check, null, tint = OnColor, modifier = Modifier.size(16.dp)) }
    }
}

/** A ring that fills from the top. */
@Composable
internal fun RingOf(share: Float, size: Dp, color: Color = Accent, width: Dp = 7.dp, content: @Composable BoxScope.() -> Unit = {}) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val w = width.toPx()
            val box = Size(this.size.width - w, this.size.height - w)
            drawArc(Track, 0f, 360f, false, Offset(w / 2, w / 2), box, style = Stroke(w))
            if (share > 0f) drawArc(color, -90f, 360f * share.coerceIn(0f, 1f), false, Offset(w / 2, w / 2), box, style = Stroke(w, cap = StrokeCap.Round))
        }
        content()
    }
}

@Composable
internal fun FillBar(share: Float, color: Color, modifier: Modifier = Modifier, height: Dp = 7.dp) {
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(Track)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(share.coerceIn(0f, 1f)).clip(RoundedCornerShape(50)).background(color)) }
}

/** A heading with arrows to the earlier and the later one. */
@Composable
internal fun Stepper(title: String, before: Boolean, after: Boolean, onBefore: () -> Unit, onAfter: () -> Unit, what: String, modifier: Modifier = Modifier) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBefore, enabled = before) { Icon(Icons.Rounded.ChevronLeft, "Earlier $what", tint = if (before) Ink else Disabled) }
        Text(title, Modifier.weight(1f), color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        IconButton(onClick = onAfter, enabled = after) { Icon(Icons.Rounded.ChevronRight, "Later $what", tint = if (after) Ink else Disabled) }
    }
}

/** A small button with a word, for choices that may wrap to a second line. */
@Composable
internal fun Pill(text: String, on: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(modifier.heightIn(min = 40.dp).clip(RoundedCornerShape(50)).background(if (on) Ink else Track).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 15.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
        Text(text, color = if (on) OnInk else Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

@Composable
internal fun Heading(text: String, modifier: Modifier = Modifier) = Text(text, modifier, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)

@Composable
internal fun Small(text: String, modifier: Modifier = Modifier, color: Color = Muted) = Text(text, modifier, color = color, fontSize = 13.sp, lineHeight = 18.sp)
