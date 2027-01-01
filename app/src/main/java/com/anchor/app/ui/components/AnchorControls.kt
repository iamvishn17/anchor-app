package com.anchor.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** For labels in a fixed narrow place: grows with the phone's text size, but at most by a third. */
@Composable
internal fun narrowText(size: Int): androidx.compose.ui.unit.TextUnit {
    val scale = androidx.compose.ui.platform.LocalDensity.current.fontScale
    return (size * minOf(scale, 1.33f) / scale).sp
}

internal enum class ButtonKind { Primary, Secondary, Quiet, Danger }

@Composable
internal fun AnchorButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary, enabled: Boolean = true
) {
    val fill = when (kind) {
        ButtonKind.Primary -> Ink
        ButtonKind.Secondary -> CardBg
        ButtonKind.Quiet -> Color.Transparent
        ButtonKind.Danger -> Red
    }
    val ink = when (kind) {
        ButtonKind.Primary -> OnInk
        ButtonKind.Danger -> OnColor
        else -> Ink
    }
    Surface(
        onClick = onClick, enabled = enabled, modifier = modifier.heightIn(min = 44.dp),
        shape = RoundedCornerShape(50),
        color = if (enabled || kind == ButtonKind.Quiet || kind == ButtonKind.Secondary) fill else Track,
        border = if (kind == ButtonKind.Secondary) BorderStroke(1.dp, Line) else null
    ) {
        Box(Modifier.padding(horizontal = if (kind == ButtonKind.Quiet) 14.dp else 20.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center) {
            Text(text, color = if (enabled) ink else Muted,
                fontSize = 14.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
        }
    }
}

@Composable
internal fun AnchorTextField(
    value: String, onValueChange: (String) -> Unit, label: String, modifier: Modifier = Modifier,
    placeholder: String = "", password: Boolean = false, keyboardType: KeyboardType = KeyboardType.Text,
    onDone: (() -> Unit)? = null, lines: Int = 1
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    Column(modifier) {
        Text(label, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(5.dp))
        BasicTextField(
            value = value, onValueChange = onValueChange, singleLine = lines == 1, minLines = lines, interactionSource = source,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label },
            textStyle = TextStyle(color = Ink, fontSize = 15.sp), cursorBrush = SolidColor(Accent),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(
                keyboardType = if (password) KeyboardType.Password else keyboardType,
                imeAction = if (onDone != null) ImeAction.Done else ImeAction.Default
            ),
            keyboardActions = KeyboardActions(onDone = { onDone?.invoke() }),
            decorationBox = { field ->
                Box(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp))
                        .background(Track)
                        .border(1.dp, if (focused) Accent else Line, RoundedCornerShape(12.dp))
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    if (value.isEmpty() && placeholder.isNotEmpty()) Text(placeholder, color = Muted, fontSize = 15.sp, maxLines = 1)
                    field()
                }
            }
        )
    }
}

/** A field that opens something instead of taking typed text, such as a date. */
@Composable
internal fun AnchorPickField(label: String, value: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier) {
        Text(label, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.Medium)
        Spacer(Modifier.height(5.dp))
        Box(
            Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(Track)
                .border(1.dp, Line, RoundedCornerShape(12.dp))
                .clickable(role = Role.Button, onClickLabel = label, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            contentAlignment = Alignment.CenterStart
        ) { Text(value, color = Ink, fontSize = 15.sp) }
    }
}

@Composable
internal fun AnchorCheckBox(
    checked: Boolean, onCheckedChange: (Boolean) -> Unit, description: String, modifier: Modifier = Modifier
) {
    Box(
        modifier.size(40.dp).clip(RoundedCornerShape(12.dp))
            .toggleable(checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier.size(21.dp).clip(RoundedCornerShape(7.dp)).background(if (checked) Accent else CardBg)
                .border(1.5.dp, if (checked) Accent else BarFilled, RoundedCornerShape(7.dp)),
            contentAlignment = Alignment.Center
        ) { if (checked) Icon(Icons.Rounded.Check, null, tint = OnColor, modifier = Modifier.size(15.dp)) }
    }
}

@Composable
internal fun <T> AnchorSegments(
    options: List<Pair<T, String>>, selected: T, onSelect: (T) -> Unit, modifier: Modifier = Modifier
) {
    Row(modifier.fillMaxWidth().height(IntrinsicSize.Min).clip(RoundedCornerShape(24.dp)).background(Track).padding(4.dp)) {
        options.forEach { (value, label) ->
            val active = value == selected
            Box(
                Modifier.weight(1f).fillMaxHeight().heightIn(min = 40.dp).clip(RoundedCornerShape(20.dp))
                    .background(if (active) Raised else Color.Transparent)
                    .selectable(active, role = Role.Tab) { onSelect(value) }
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(label, color = if (active) Ink else Muted, fontSize = 13.sp, textAlign = TextAlign.Center,
                    fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
            }
        }
    }
}

/** One short message at the bottom of the screen, with one thing to press when it can be taken back. */
@Composable
internal fun AnchorNotice(message: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Surface(modifier.widthIn(max = 440.dp), shape = RoundedCornerShape(24.dp), color = Ink, shadowElevation = 8.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(message, color = OnInk, fontSize = 13.sp, textAlign = TextAlign.Center, maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(start = 20.dp, end = if (action == null) 20.dp else 4.dp, top = 13.dp, bottom = 13.dp))
            if (action != null) Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(50)).clickable(role = Role.Button, onClick = onAction).padding(horizontal = 16.dp), contentAlignment = Alignment.Center) {
                Text(action, color = pickNotice(), fontSize = 14.sp, fontWeight = FontWeight.Bold) }
        }
    }
}

/** Orange on a dark notice, and the darker orange on the white one of the dark theme. */
private fun pickNotice() = if (AnchorTheme.dark) Color(0xFFB8430F) else Color(0xFFFF9466)

@Composable
internal fun AnchorCard(modifier: Modifier = Modifier, content: @Composable ColumnScope.() -> Unit) {
    Surface(modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp), color = CardBg, border = BorderStroke(1.dp, Line)) {
        Column(Modifier.padding(16.dp), content = content)
    }
}
