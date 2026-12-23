package com.anchor.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.runtime.AncDefinitionLoader
import com.anchor.app.ui.components.*
import java.io.File

@Composable
internal fun AppIcon(app: InstalledApp, size: Int) {
    val context = LocalContext.current
    val bitmap = remember(app.id, app.version, app.iconPath) {
        val file = File(context.filesDir, "extensions/${app.id}/${app.version}/${app.iconPath}")
        if (app.iconPath.isNotBlank() && file.isFile) runCatching {
            android.graphics.BitmapFactory.decodeFile(file.absolutePath)?.asImageBitmap()
        }.getOrNull() else null
    }
    val shape = RoundedCornerShape((size * .25f).dp)
    if (bitmap != null) Image(bitmap, null, Modifier.size(size.dp).clip(shape))
    else Box(Modifier.size(size.dp).clip(shape).background(AccentTint), contentAlignment = Alignment.Center) {
        Text(app.name.take(1).uppercase(), color = Accent, fontSize = (size * .42f).sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun AppsScreen(
    apps: List<InstalledApp>, tablet: Boolean, onInstall: () -> Unit,
    onOpen: (InstalledApp) -> Unit, onRemove: (InstalledApp) -> Unit
) {
    val context = LocalContext.current
    var removing by remember { mutableStateOf<InstalledApp?>(null) }
    PageFrame(tablet) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Apps", Modifier.weight(1f), color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
            AnchorButton("Install a file", onInstall, kind = ButtonKind.Secondary)
        }
        Spacer(Modifier.height(16.dp))
        if (apps.isEmpty()) Text("No apps yet. Install a .anc file to add one.", Modifier.fillMaxWidth().padding(vertical = 60.dp),
            color = Muted, fontSize = 15.sp, textAlign = TextAlign.Center)
        val columns = if (tablet) 6 else 3
        apps.chunked(columns).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { app ->
                    var menu by remember(app.id) { mutableStateOf(false) }
                    Box(Modifier.weight(1f)) {
                        Column(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
                                .combinedClickable(onClick = { onOpen(app) }, onLongClickLabel = "More", onLongClick = { menu = true })
                                .padding(horizontal = 4.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            AppIcon(app, 72)
                            Spacer(Modifier.height(8.dp))
                            Text(app.name, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                            val note = remember(app) {
                                when {
                                    NativeAppRegistry.isNativeApp(app.id) -> null
                                    !app.androidSupport -> "Runs on Windows"
                                    !AncDefinitionLoader.canOpen(context, app.id, app.version) -> "Needs a newer ANCHOR"
                                    else -> null
                                }
                            }
                            if (note != null) Text(note, color = Muted, fontSize = 11.sp, textAlign = TextAlign.Center)
                        }
                        AnchorMenu(menu, { menu = false }, listOf(
                            AnchorMenuItem("Open") { onOpen(app) },
                            AnchorMenuItem("Uninstall", danger = true) { removing = app }
                        ))
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
    removing?.let { app ->
        AnchorPanel("Uninstall ${app.name}?", { removing = null }, "It is removed from all your devices. Its data stays in your account.", buttons = {
            AnchorButton("Cancel", { removing = null }, kind = ButtonKind.Quiet)
            AnchorButton("Uninstall", { removing = null; onRemove(app) }, kind = ButtonKind.Danger)
        })
    }
}
