package com.anchor.app.ui.components

import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color

/** Light, dark, or the same as the phone. The choice stays on this device. */
internal enum class Look(val label: String) { LIGHT("Light"), DARK("Dark"), PHONE("Same as the phone") }

internal object AnchorTheme {
    /** Everything that reads a colour below is drawn again when this changes. */
    var dark by mutableStateOf(false)
        private set
    var look by mutableStateOf(Look.LIGHT)
        private set
    private var loaded = false

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("anchor_look", Context.MODE_PRIVATE)

    fun choose(context: Context, value: Look) { look = value; prefs(context).edit().putString("look", value.name).apply() }

    /** Call this first in every window. */
    @Composable
    fun Apply(context: Context) {
        if (!loaded) { loaded = true; look = Look.entries.firstOrNull { it.name == prefs(context).getString("look", null) } ?: Look.LIGHT }
        val wanted = when (look) { Look.LIGHT -> false; Look.DARK -> true; Look.PHONE -> isSystemInDarkTheme() }
        if (dark != wanted) dark = wanted
    }
}

private fun pick(light: Long, night: Long) = Color(if (AnchorTheme.dark) night else light)

/** The colours of the Windows app, for both themes. */
internal val CanvasBg get() = pick(0xFFF4F4F5, 0xFF121314)
internal val TopBarBg get() = CanvasBg
internal val CardBg get() = pick(0xFFFFFFFF, 0xFF1C1D20)
/** Menus and panels, and what lies on top of a card. */
internal val Raised get() = pick(0xFFFFFFFF, 0xFF26282B)
internal val Ink get() = pick(0xFF16191D, 0xFFF1F2F4)
internal val Muted get() = pick(0xFF646A73, 0xFFA2A6AD)
/** The chosen one of several tabs. */
internal val Chosen get() = pick(0xFFFFFFFF, 0xFF404349)
/** Off, or not yet. */
internal val Disabled get() = pick(0xFFB1B5BC, 0xFF5C6068)
internal val Line get() = pick(0xFFE5E6E9, 0xFF2E3034)
internal val Track get() = pick(0xFFEEEFF1, 0xFF2A2C30)
internal val BarEmpty get() = pick(0xFFD9DBDF, 0xFF404349)
internal val BarFilled get() = pick(0xFFC2C5CB, 0xFF575B62)
internal val Accent get() = pick(0xFFE8602C, 0xFFF2713F)
/** Orange that is readable as text. */
internal val AccentText get() = pick(0xFFB8430F, 0xFFF2713F)
internal val AccentLight get() = pick(0xFFFBC9B3, 0xFF6E3820)
internal val AccentTint get() = pick(0xFFFDEEE7, 0xFF3B241A)
/** Text on [Ink], which is white in the dark theme. */
internal val OnInk get() = pick(0xFFFFFFFF, 0xFF16191D)
/** Marks on orange, red and the graph colours. */
internal val OnColor get() = pick(0xFFFFFFFF, 0xFF16191D)
internal val Green get() = pick(0xFF1D7A3E, 0xFF63CF8C)
internal val Amber get() = pick(0xFFC98500, 0xFFC08A1E)
internal val Red get() = pick(0xFFD93D42, 0xFFFF6B6B)
internal val ErrorText get() = pick(0xFFB3261E, 0xFFFF8A80)
/** Around the paper in Doc Writer. The paper itself is always white. */
internal val Desk get() = pick(0xFFE4E6E9, 0xFF121314)

private val LIGHT_GRAPH = listOf(0xFF12934A, 0xFF1F6BEB, 0xFFE8602C, 0xFF0B8F9C, 0xFFC98500, 0xFF7C5CF0, 0xFF6B7F12, 0xFFC0399F).map { Color(it) }
private val DARK_GRAPH = listOf(0xFF2FA866, 0xFF4C8DFF, 0xFFE26B3C, 0xFF1FA3B0, 0xFFC08A1E, 0xFF9A82F5, 0xFFA3B33A, 0xFFD45CB6).map { Color(it) }
private val LIGHT_WORDS = listOf(0xFF0E7A3C, 0xFF1A5FD3, 0xFFB8430F, 0xFF08737E, 0xFF8A5B00, 0xFF6A48E0, 0xFF5A6B0F, 0xFFA82C8A).map { Color(it) }
/** Categories and apps in graphs, positions 0 to 7. */
internal fun graphColor(position: Int) = (if (AnchorTheme.dark) DARK_GRAPH else LIGHT_GRAPH)[Math.floorMod(position, 8)]
/** The same colour, strong enough for words. */
internal fun graphText(position: Int) = (if (AnchorTheme.dark) DARK_GRAPH else LIGHT_WORDS)[Math.floorMod(position, 8)]
