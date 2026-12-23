package com.anchor.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.ui.components.*
import kotlinx.coroutines.launch

internal const val TILE_HEIGHT = 210

/** Every tile on every page: the same height, and content that scrolls inside it. */
@Composable
internal fun TileFrame(
    title: String, subtitle: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null,
    onRemove: (() -> Unit)? = null, scroll: Boolean = true, content: @Composable ColumnScope.() -> Unit
) {
    Surface(modifier.height(TILE_HEIGHT.dp), shape = RoundedCornerShape(18.dp), color = CardBg, border = BorderStroke(1.dp, Line)) {
        Column(Modifier.fillMaxSize().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(title, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(subtitle, color = Muted, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (onRemove != null) IconButton(onClick = onRemove, modifier = Modifier.offset(x = 8.dp, y = (-6).dp).size(36.dp)) {
                    Icon(Icons.Rounded.Close, "Remove $title", tint = Muted, modifier = Modifier.size(16.dp))
                }
            }
            Spacer(Modifier.height(8.dp))
            if (scroll) Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), content = content)
            else Column(Modifier.fillMaxWidth().weight(1f), content = content)
        }
    }
}

private data class PlacedWidget(val app: InstalledApp, val native: NativeApp, val spec: NativeWidgetSpec) {
    val placement: String get() = "${app.id}::${spec.id}"
}

@Composable
internal fun WidgetArea(
    surface: String, db: TaskDatabase, apps: List<InstalledApp>, catalog: Map<String, NativeApp?>, host: AppHost, columns: Int, gap: Int,
    first: List<@Composable (Modifier) -> Unit> = emptyList()
) {
    val scope = rememberCoroutineScope()
    val available = remember(apps, catalog, surface) {
        apps.flatMap { app -> catalog[app.id]?.let { native -> native.widgets.filter { it.surface == surface }.map { PlacedWidget(app, native, it) } }.orEmpty() }
    }
    val stored by remember(surface) { db.observeWidgetLayout(surface) }.collectAsState(initial = null)
    val placed = stored.orEmpty().mapNotNull { place -> available.firstOrNull { it.placement == place } }
    var gallery by remember(surface) { mutableStateOf(false) }
    fun change(item: PlacedWidget, add: Boolean) {
        scope.launch { db.changeWidgetPlacement(surface, item.app.id, item.spec.id, add); host.changed() }
    }
    val cells = buildList<@Composable (Modifier) -> Unit> {
        addAll(first)
        if (stored != null) {
            placed.forEach { item ->
                add { modifier ->
                    key(item.placement) {
                        TileFrame(item.spec.title, item.app.name, modifier, onClick = { host.open(item.app.id, null) }, onRemove = { change(item, false) }) {
                            item.native.Widget(item.spec.id, host)
                        }
                    }
                }
            }
            add { modifier -> AddWidgetTile(modifier) { gallery = true } }
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(gap.dp)) {
        cells.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap.dp)) {
                row.forEach { cell -> cell(Modifier.weight(1f)) }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    if (gallery) AnchorPanel("Widgets", { gallery = false }, buttons = { AnchorButton("Done", { gallery = false }) }) {
        if (available.isEmpty()) Text("None of your apps has a widget for this page.", color = Muted, fontSize = 14.sp)
        available.groupBy { it.app.id }.values.forEach { group ->
            Row(Modifier.padding(top = 6.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                AppIcon(group.first().app, 30)
                Spacer(Modifier.width(10.dp))
                Text(group.first().app.name, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
            group.forEach { item ->
                val added = placed.any { it.placement == item.placement }
                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(item.spec.title, color = Ink, fontSize = 14.sp)
                        if (item.spec.description.isNotBlank()) Text(item.spec.description, color = Muted, fontSize = 12.sp)
                    }
                    AnchorButton(if (added) "Remove" else "Add", { change(item, !added) }, kind = if (added) ButtonKind.Secondary else ButtonKind.Primary)
                }
            }
        }
    }
}

@Composable
private fun AddWidgetTile(modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier.height(TILE_HEIGHT.dp).clip(RoundedCornerShape(18.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .drawBehind {
                val line = 1.5.dp.toPx()
                drawRoundRect(BarFilled, Offset(line / 2, line / 2), Size(size.width - line, size.height - line),
                    CornerRadius(18.dp.toPx()), Stroke(line, pathEffect = PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx()))))
            },
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center
    ) {
        Icon(Icons.Rounded.Add, null, tint = Muted, modifier = Modifier.size(26.dp))
        Spacer(Modifier.height(4.dp))
        Text("Add widgets", color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}
