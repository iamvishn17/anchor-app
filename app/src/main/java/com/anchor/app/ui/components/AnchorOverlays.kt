package com.anchor.app.ui.components

import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

/** ANCHOR's only window for questions, messages and pickers. Back or a tap outside closes it. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnchorPanel(
    title: String, onDismiss: () -> Unit, text: String? = null,
    buttons: @Composable () -> Unit = {},
    content: (@Composable ColumnScope.() -> Unit)? = null
) {
    Dialog(onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setDimAmount(0f)
            window?.setLayout(android.view.WindowManager.LayoutParams.MATCH_PARENT, android.view.WindowManager.LayoutParams.MATCH_PARENT)
            if (window != null && android.os.Build.VERSION.SDK_INT >= 30) window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                fitInsetsTypes = 0      // the dark layer also covers the status bar
            }
        }
        // Taps are read directly: a clickable here would merge the whole panel into one item for screen readers.
        val dismiss by rememberUpdatedState(onDismiss)
        Box(
            Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (AnchorTheme.dark) .6f else .38f))
                .pointerInput(Unit) { detectTapGestures { dismiss() } }
                .safeDrawingPadding().padding(20.dp),
            contentAlignment = Alignment.Center
        ) {
            Surface(
                Modifier.widthIn(max = 440.dp).fillMaxWidth().pointerInput(Unit) { detectTapGestures { } },
                shape = RoundedCornerShape(20.dp), color = Raised
            ) {
                Column(Modifier.padding(22.dp)) {
                    Text(title, color = Ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(8.dp))
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        if (text != null) Text(text, color = Muted, fontSize = 14.sp, lineHeight = 20.sp)
                        if (content != null) {
                            if (text != null) Spacer(Modifier.height(14.dp))
                            content()
                        }
                    }
                    Spacer(Modifier.height(18.dp))
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) { buttons() }
                }
            }
        }
    }
}

internal data class AnchorMenuItem(val label: String, val danger: Boolean = false, val onClick: () -> Unit)

@Composable
internal fun AnchorMenu(
    expanded: Boolean, onDismiss: () -> Unit, items: List<AnchorMenuItem>,
    /** False keeps the keyboard open while the menu shows. */
    takesFocus: Boolean = true
) {
    if (!expanded) return
    Popup(popupPositionProvider = remember { InsideScreen }, onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = takesFocus)) {
        Surface(Modifier.padding(8.dp).width(230.dp), shape = RoundedCornerShape(14.dp), color = Raised,
            border = BorderStroke(1.dp, Line), shadowElevation = 8.dp) {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()).padding(vertical = 6.dp)) {
                items.forEach { item ->
                    Box(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .clickable(role = Role.Button) { onDismiss(); item.onClick() }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart
                    ) { Text(item.label, color = if (item.danger) ErrorText else Ink, fontSize = 15.sp) }
                }
            }
        }
    }
}

/** Below what was pressed, or above it when there is no room. Never outside the window. */
private object InsideScreen : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect, windowSize: IntSize, layoutDirection: LayoutDirection, popupContentSize: IntSize
    ): IntOffset {
        val below = anchorBounds.top + (anchorBounds.height * .6f).toInt()
        val y = if (below + popupContentSize.height <= windowSize.height) below
            else anchorBounds.bottom - popupContentSize.height
        return IntOffset(
            anchorBounds.left.coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0)),
            y.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
        )
    }
}
