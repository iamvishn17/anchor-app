package com.anchor.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.market.Market
import com.anchor.app.market.MarketApp
import com.anchor.app.market.compareVersions
import com.anchor.app.ui.components.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun MarketIcon(name: String, png: String, size: Int) {
    val bitmap = remember(png) { if (png.isBlank()) null else runCatching {
        android.util.Base64.decode(png, android.util.Base64.DEFAULT).let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }?.asImageBitmap() }.getOrNull() }
    val shape = RoundedCornerShape((size * .25f).dp)
    if (bitmap != null) Image(bitmap, null, Modifier.size(size.dp).clip(shape))
    else Box(Modifier.size(size.dp).clip(shape).background(AccentTint), contentAlignment = Alignment.Center) {
        Text(name.take(1).uppercase(), color = Accent, fontSize = (size * .42f).sp, fontWeight = FontWeight.Bold) }
}

private enum class MarketState(val label: String) { WINDOWS("Runs on Windows"), GET("Get"), UPDATE("Update"), OPEN("Open") }

private fun state(app: MarketApp, here: InstalledApp?) = when {
    !app.forAndroid -> MarketState.WINDOWS
    here == null -> MarketState.GET
    compareVersions(app.version, here.version) > 0 -> MarketState.UPDATE
    else -> MarketState.OPEN
}

@Composable
internal fun MarketScreen(
    market: Market, apps: List<InstalledApp>, online: Boolean, installing: String?, tablet: Boolean,
    onOpen: (String) -> Unit, onInstall: (MarketApp) -> Unit, notice: (String) -> Unit
) {
    var list by remember { mutableStateOf<List<MarketApp>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var loading by remember { mutableStateOf(false) }
    var search by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("All") }
    var details by remember { mutableStateOf<MarketApp?>(null) }
    var asking by remember { mutableStateOf<MarketApp?>(null) }
    val scope = rememberCoroutineScope()
    suspend fun load() {
        if (list == null) list = withContext(Dispatchers.IO) { market.cached() }.ifEmpty { null }
        if (!online) { problem = "You are offline. Connect to the internet to see the App Market."; return }
        loading = true
        try { list = withContext(Dispatchers.IO) { market.refresh() }; problem = null }
        catch (e: CancellationException) { throw e }
        catch (e: Exception) { problem = e.message ?: "The App Market could not be loaded." }
        finally { loading = false }
    }
    LaunchedEffect(online) { load() }

    PageFrame(tablet) {
        Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            AnchorTextField(search, { search = it }, "Search", Modifier.weight(1f), placeholder = "App or publisher")
            AnchorButton(if (loading) "Loading…" else "Refresh", { scope.launch { load() } }, kind = ButtonKind.Secondary, enabled = !loading)
        }
        Spacer(Modifier.height(10.dp))
        AnchorSegments(listOf("All", "Updates", "Installed", "New").map { it to it }, filter, { filter = it })
        problem?.let { Spacer(Modifier.height(12.dp)); Text(it, color = if (online) ErrorText else Muted, fontSize = 14.sp) }
        Spacer(Modifier.height(14.dp))
        val all = list
        if (all == null) { if (problem == null) Text("Loading the App Market…", color = Muted, fontSize = 14.sp); return@PageFrame }
        val shown = all.filter { search.isBlank() || it.name.contains(search.trim(), true) || it.publisher.contains(search.trim(), true) || it.description.contains(search.trim(), true) }
            .filter { app -> val here = apps.firstOrNull { it.id == app.id }; when (filter) { "Updates" -> state(app, here) == MarketState.UPDATE; "Installed" -> here != null; "New" -> here == null && app.forAndroid; else -> true } }
        if (shown.isEmpty()) Text(if (search.isBlank() && filter == "All") "No apps yet. Every app that is installed from a file appears here." else if (filter == "Updates") "Everything is up to date." else "No app found.",
            Modifier.padding(vertical = 40.dp).align(Alignment.CenterHorizontally), color = Muted, fontSize = 15.sp)
        shown.chunked(if (tablet) 2 else 1).forEach { row ->
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                row.forEach { app ->
                    val now = state(app, apps.firstOrNull { it.id == app.id })
                    AnchorCard(Modifier.weight(1f).fillMaxHeight().clip(RoundedCornerShape(18.dp)).clickable { details = app }) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            MarketIcon(app.name, app.icon, 52)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(app.name, color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(listOf(app.version, app.publisher).filter { it.isNotBlank() }.joinToString(" · "), color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (now != MarketState.WINDOWS) { Spacer(Modifier.width(8.dp)); AnchorButton(if (installing == app.id) "Working…" else now.label,
                                { if (now == MarketState.OPEN) onOpen(app.id) else asking = app }, enabled = installing != app.id, kind = if (now == MarketState.OPEN) ButtonKind.Secondary else ButtonKind.Primary) }
                        }
                        if (app.description.isNotBlank()) { Spacer(Modifier.height(10.dp)); Text(app.description, color = Muted, fontSize = 13.sp, lineHeight = 18.sp, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                        if (now == MarketState.WINDOWS) { Spacer(Modifier.height(8.dp)); Text(now.label, color = Muted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                    }
                }
                if (tablet && row.size == 1) Spacer(Modifier.weight(1f))
            }
        }
    }

    asking?.let { app ->
        val here = apps.firstOrNull { it.id == app.id }
        AnchorPanel(if (here == null) "Get ${app.name}?" else "Update ${app.name}?", { asking = null },
            if (here == null) "Version ${app.version} by ${app.publisher.ifBlank { "an unknown publisher" }}. Your other devices are offered it too."
            else "From ${here.version} to ${app.version}. Your data in the app stays.", buttons = {
            AnchorButton("Cancel", { asking = null }, kind = ButtonKind.Quiet)
            AnchorButton(if (here == null) "Get" else "Update", { asking = null; onInstall(app) })
        })
    }
    details?.let { app ->
        var sure by remember(app) { mutableStateOf(false) }
        AnchorPanel(app.name, { details = null }, app.description.ifBlank { null }, buttons = {
            if (app.mine) AnchorButton(if (sure) "Really remove?" else "Remove from market", {
                if (!sure) sure = true else scope.launch {
                    try { withContext(Dispatchers.IO) { market.remove(app) }; details = null; notice("${app.name} is no longer in the market."); load() }
                    catch (e: CancellationException) { throw e } catch (e: Exception) { details = null; problem = e.message }
                }
            }, kind = if (sure) ButtonKind.Danger else ButtonKind.Quiet)
            AnchorButton("Close", { details = null })
        }) {
            @Composable fun line(label: String, value: String) { if (value.isNotBlank()) Row(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                Text(label, Modifier.width(92.dp), color = Muted, fontSize = 14.sp); Text(value, Modifier.weight(1f), color = Ink, fontSize = 14.sp) } }
            line("Version", app.version); line("Publisher", app.publisher)
            line("Runs on", app.platforms.joinToString(", ") { it.replaceFirstChar(Char::uppercase) })
            line("Size", if (app.size >= 1_048_576) "%.1f MB".format(java.util.Locale.US, app.size / 1_048_576.0) else "${(app.size / 1024).coerceAtLeast(1)} KB")
            line("Added", app.uploadedAt.take(10)); line("Older", app.versions.filter { it != app.version }.joinToString(", "))
            market.problem(app.id)?.let { Spacer(Modifier.height(8.dp)); Text(it, color = ErrorText, fontSize = 13.sp) }
        }
    }
}
