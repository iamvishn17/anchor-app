package com.anchor.app

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File

@Composable
internal fun UnsupportedAppScreen(app: InstalledApp, tablet: Boolean, onBack: () -> Unit) {
    val context = LocalContext.current
    val iconFile = remember(app.id, app.version, app.iconPath) {
        File(context.filesDir, "extensions/${app.id}/${app.version}/${app.iconPath}")
    }
    val iconBitmap = remember(iconFile.absolutePath) {
        if (iconFile.isFile) runCatching {
            android.graphics.BitmapFactory.decodeFile(iconFile.absolutePath)?.asImageBitmap()
        }.getOrNull() else null
    }
    PageFrame(tablet) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back") }
            Text("Application", fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.height(18.dp))
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            color = CardBg
        ) {
            Column(
                Modifier.fillMaxWidth().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (iconBitmap != null) {
                    Image(iconBitmap, contentDescription = app.name, modifier = Modifier.size(76.dp))
                } else {
                    Icon(Icons.Rounded.Apps, contentDescription = null, modifier = Modifier.size(76.dp), tint = Muted)
                }
                Text(app.name, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Text("This app needs a newer version of ANCHOR.", color = Muted, fontSize = 14.sp)
                Text("Installed package version: ${app.version}", color = Muted, fontSize = 11.sp)
            }
        }
    }
}
