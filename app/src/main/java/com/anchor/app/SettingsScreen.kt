package com.anchor.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.ui.components.*
import kotlinx.coroutines.launch

@Composable
internal fun SettingsScreen(
    db: TaskDatabase, auth: AnchorAuth, profileName: String, email: String, tablet: Boolean, onSaved: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var name by rememberSaveable(profileName) { mutableStateOf(profileName) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    var server by rememberSaveable { mutableStateOf(auth.serverUrl()) }
    var key by rememberSaveable { mutableStateOf(auth.apiKey()) }
    var error by remember { mutableStateOf<String?>(null) }
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    fun saveName() { scope.launch { db.saveProfileName(name); onSaved() } }
    PageFrame(tablet) {
        AnchorCard {
            Text("Account", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (email.isNotBlank()) Text(email, color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(12.dp))
            AnchorTextField(name, { name = it }, "Your name", placeholder = email.substringBefore('@'), onDone = { saveName() })
            Spacer(Modifier.height(12.dp))
            AnchorButton("Save name", { saveName() }, enabled = name.trim() != profileName)
        }
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            Text("Colours", color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            Text("Only for this device.", color = Muted, fontSize = 13.sp)
            Spacer(Modifier.height(12.dp))
            AnchorSegments(Look.entries.map { it to it.label }, AnchorTheme.look, { AnchorTheme.choose(context, it) })
        }
        Spacer(Modifier.height(12.dp))
        AnchorCard {
            Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clickable { advanced = !advanced }, verticalAlignment = Alignment.CenterVertically) {
                Text("Advanced", Modifier.weight(1f), color = Ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Icon(if (advanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, if (advanced) "Close" else "Open", tint = Muted)
            }
            if (advanced) {
                Text("You only need this when your Supabase server changes.", color = Muted, fontSize = 13.sp)
                Spacer(Modifier.height(12.dp))
                AnchorTextField(server, { server = it; error = null }, "Server address", keyboardType = KeyboardType.Uri)
                Spacer(Modifier.height(10.dp))
                AnchorTextField(key, { key = it; error = null }, "Publishable key")
                Spacer(Modifier.height(6.dp))
                Text("Never enter a secret or service_role key here.", color = Muted, fontSize = 12.sp)
                error?.let { Text(it, color = ErrorText, fontSize = 13.sp) }
                Spacer(Modifier.height(12.dp))
                AnchorButton("Save server", {
                    try { auth.saveSupabaseConfig(server, key); error = null; onSaved() } catch (e: Exception) { error = e.message }
                }, kind = ButtonKind.Secondary)
            }
        }
        Spacer(Modifier.height(16.dp))
        Text("ANCHOR $version", Modifier.align(Alignment.CenterHorizontally), color = Muted, fontSize = 12.sp)
    }
}
