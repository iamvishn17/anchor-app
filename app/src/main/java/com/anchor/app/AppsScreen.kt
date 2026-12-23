package com.anchor.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Storefront
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.market.AccountApp
import com.anchor.app.market.AccountApps
import com.anchor.app.market.Market
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.ui.components.*
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun AppIcon(app: InstalledApp, size: Int) {
    val context = LocalContext.current
    val bitmap = remember(app.id, app.version, app.iconPath) {
        val file = File(context.filesDir, "extensions/${app.id}/${app.version}/${app.iconPath}")
        if (app.iconPath.isNotBlank() && file.isFile) runCatching {
            android.graphics.BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        }.getOrNull() else null
    }
    if (bitmap != null) Image(bitmap, null, Modifier.size(size.dp).clip(RoundedCornerShape((size * .25f).dp)))
    else MarketIcon(app.name, "", size)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AppCell(name: String, note: String?, onClick: () -> Unit, onLong: (() -> Unit)? = null, badge: Boolean = false, faded: Boolean = false, icon: @Composable () -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp)).combinedClickable(onClick = onClick, onLongClickLabel = "More", onLongClick = onLong)
            .padding(horizontal = 4.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box {
            Box(Modifier.alpha(if (faded) .5f else 1f)) { icon() }
            if (badge) Box(Modifier.align(Alignment.TopEnd).offset(x = 4.dp, y = (-4).dp).size(18.dp).clip(RoundedCornerShape(9.dp)).background(CardBg).padding(3.dp).clip(RoundedCornerShape(6.dp)).background(Accent))
        }
        Spacer(Modifier.height(8.dp))
        Text(name, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        if (note != null) Text(note, color = if (badge) Accent else Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
    }
}

@Composable
internal fun AppsScreen(
    apps: List<InstalledApp>, catalog: Map<String, NativeApp?>, account: List<AccountApp>, installing: String?, tablet: Boolean,
    onMarket: () -> Unit, onOffer: (AccountApp) -> Unit, onInstall: () -> Unit, onOpen: (InstalledApp) -> Unit, onRemove: (InstalledApp) -> Unit
) {
    val context = LocalContext.current
    var removing by remember { mutableStateOf<InstalledApp?>(null) }
    val waiting = AccountApps.waiting(account, apps)
    val elsewhere = account.filter { app -> app.installed && !app.forAndroid && apps.none { it.id == app.id } }
    val icons by produceState(emptyMap<String, String>()) {
        value = withContext(Dispatchers.IO) { Market(context.applicationContext, AnchorAuth.get(context)).cached().associate { it.id to it.icon } } }
    val cells = buildList<@Composable () -> Unit> {
        add { AppCell("App Market", null, onMarket) {
            Box(Modifier.size(72.dp).clip(RoundedCornerShape(18.dp)).background(Ink), contentAlignment = Alignment.Center) { Icon(Icons.Rounded.Storefront, null, Modifier.size(36.dp), tint = Color.White) } } }
        apps.forEach { app -> add {
            var menu by remember(app.id) { mutableStateOf(false) }
            val update = waiting.firstOrNull { it.id == app.id }
            Box {
                AppCell(app.name, when {
                    installing == app.id -> "Installing…"
                    update != null -> "Update"
                    catalog[app.id] != null -> null
                    app.androidSupport -> "Needs a newer ANCHOR"
                    else -> "Runs on Windows"
                }, { onOpen(app) }, { menu = true }, badge = update != null) { AppIcon(app, 72) }
                AnchorMenu(menu, { menu = false }, listOfNotNull(
                    AnchorMenuItem("Open") { onOpen(app) },
                    update?.let { AnchorMenuItem("Update to ${it.version}") { onOffer(it) } },
                    AnchorMenuItem("Uninstall", danger = true) { removing = app }))
            }
        } }
        waiting.filter { app -> apps.none { it.id == app.id } }.forEach { app -> add {
            AppCell(app.name, if (installing == app.id) "Installing…" else "Tap to install", { onOffer(app) }, badge = true, faded = true) { MarketIcon(app.name, icons[app.id].orEmpty(), 72) } } }
    }
    val columns = if (tablet) 6 else 3
    @Composable fun grid(items: List<@Composable () -> Unit>) = items.chunked(columns).forEach { row ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            row.forEach { cell -> Box(Modifier.weight(1f)) { cell() } }
            repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
        }
    }
    PageFrame(tablet) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Apps", Modifier.weight(1f), color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            AnchorButton("Install a file", onInstall, kind = ButtonKind.Secondary)
        }
        Spacer(Modifier.height(16.dp))
        grid(cells)
        if (elsewhere.isNotEmpty()) {
            Spacer(Modifier.height(18.dp))
            Text("On your PC", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("These apps run on Windows. Those that keep a score count in Productivity here too.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            grid(elsewhere.map { app -> { AppCell(app.name, null, {}, faded = false) { MarketIcon(app.name, icons[app.id].orEmpty(), 72) } } })
        }
    }
    removing?.let { app ->
        AnchorPanel("Uninstall ${app.name}?", { removing = null }, "It is removed from all your devices. Its data stays in your account.", buttons = {
            AnchorButton("Cancel", { removing = null }, kind = ButtonKind.Quiet)
            AnchorButton("Uninstall", { removing = null; onRemove(app) }, kind = ButtonKind.Danger)
        })
    }
}
