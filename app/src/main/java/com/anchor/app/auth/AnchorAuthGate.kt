package com.anchor.app.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.activity.compose.BackHandler
import com.anchor.app.AnchorLogo
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.clearAccountData
import com.anchor.app.data.local.shouldClearAccountData
import com.anchor.app.ui.components.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun AnchorAuthGate(auth: AnchorAuth, sessionMessage: String? = null, onAuthenticated: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(if (!auth.isConfigured()) "server" else "login") }
    var server by rememberSaveable { mutableStateOf(auth.serverUrl()) }
    var publishableKey by rememberSaveable { mutableStateOf(auth.apiKey()) }
    var email by rememberSaveable { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember(sessionMessage) { mutableStateOf(sessionMessage) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    fun go(next: String) { page = next; error = null }
    fun submit() {
        if (busy) return
        busy = true; error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    if (page == "create") auth.register(email, password, confirmation)
                    else auth.login(email, password)
                    val dao = AnchorDatabase.get(context).dao()
                    val previousAccount = dao.lastAccountId() ?: auth.lastAccountId()
                    val accountChanged = auth.consumeAccountChanged()
                    if (shouldClearAccountData(
                            previousAccount, auth.accountId(), accountChanged, dao.hasLocalData()
                        )) {
                        clearAccountData(context, dao)
                    }
                }
                onAuthenticated()
            } catch (e: Exception) { error = e.message ?: "Could not connect to the server." }
            finally { busy = false }
        }
    }
    BackHandler(enabled = page != "login" && auth.isConfigured()) { go("login") }

    Box(Modifier.fillMaxSize().background(CanvasBg).imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp),
        contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 440.dp).padding(vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            AnchorLogo(64)
            Spacer(Modifier.height(10.dp))
            Text("ANCHOR", color = Ink, fontSize = 20.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 3.sp)
            Spacer(Modifier.height(22.dp))
            AnchorCard {
                Text(when (page) { "server" -> "Server"; "create" -> "Create account"; else -> "Sign in" },
                    color = Ink, fontSize = 22.sp, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(14.dp))
                if (page == "server") {
                    AnchorTextField(server, { server = it; error = null }, "Server address", keyboardType = KeyboardType.Uri)
                    Spacer(Modifier.height(10.dp))
                    AnchorTextField(publishableKey, { publishableKey = it; error = null }, "Publishable key")
                    Spacer(Modifier.height(6.dp))
                    Text("Never enter a secret or service_role key here.", color = Muted, fontSize = 12.sp)
                } else {
                    AnchorTextField(email, { email = it; error = null }, "Email", keyboardType = KeyboardType.Email)
                    Spacer(Modifier.height(10.dp))
                    AnchorTextField(password, { password = it; error = null }, "Password", password = true,
                        onDone = if (page == "login") ({ submit() }) else null)
                    if (page == "create") {
                        Text("At least 10 characters.", color = Muted, fontSize = 12.sp)
                        Spacer(Modifier.height(10.dp))
                        AnchorTextField(confirmation, { confirmation = it; error = null }, "Repeat password", password = true, onDone = { submit() })
                    }
                }
                error?.let { Spacer(Modifier.height(10.dp)); Text(it, color = ErrorText, fontSize = 13.sp) }
                Spacer(Modifier.height(16.dp))
                AnchorButton(when {
                    page == "server" -> "Save"
                    busy -> "One moment…"
                    page == "create" -> "Create account"
                    else -> "Sign in"
                }, {
                    if (page != "server") submit()
                    else try { auth.saveSupabaseConfig(server, publishableKey); go("login") } catch (e: Exception) { error = e.message }
                }, Modifier.fillMaxWidth(), enabled = !busy)
            }
            Spacer(Modifier.height(10.dp))
            if (page != "login") { if (auth.isConfigured()) AnchorButton("Back to sign in", { go("login") }, kind = ButtonKind.Quiet) }
            else {
                AnchorButton("Create an account", { go("create") }, kind = ButtonKind.Quiet)
                AnchorButton("Server settings", { go("server") }, kind = ButtonKind.Quiet)
            }
        }
    }
}
