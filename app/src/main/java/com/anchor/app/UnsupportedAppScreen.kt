package com.anchor.app

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.ui.components.*

@Composable
internal fun UnsupportedAppScreen(app: InstalledApp?, message: String, tablet: Boolean) {
    PageFrame(tablet) {
        Column(Modifier.fillMaxWidth().padding(vertical = 60.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (app != null) {
                AppIcon(app, 84)
                Spacer(Modifier.height(14.dp))
                Text(app.name, color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Spacer(Modifier.height(4.dp))
            }
            Text(message, color = Muted, fontSize = 15.sp, textAlign = TextAlign.Center)
            if (app != null) Text("Version ${app.version}", color = Muted, fontSize = 12.sp)
        }
    }
}
