package com.anchor.app.auth

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.clearAccountData
import com.anchor.app.data.local.shouldClearAccountData
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val AuthAccent = Color(0xFFEF6B3A)

@Composable
fun AnchorAuthGate(auth: AnchorAuth, sessionMessage: String? = null, onAuthenticated: () -> Unit) {
    var page by remember { mutableStateOf(if (!auth.isConfigured()) "server" else "welcome") }
    var server by remember { mutableStateOf(auth.serverUrl()) }
    var publishableKey by remember { mutableStateOf(auth.apiKey()) }
    var email by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var confirmation by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember(sessionMessage) { mutableStateOf(sessionMessage) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val authInk = MaterialTheme.colorScheme.onBackground
    val authMuted = MaterialTheme.colorScheme.onSurfaceVariant
    val authBg = MaterialTheme.colorScheme.background

    BoxWithConstraints(Modifier.fillMaxSize().background(authBg).padding(22.dp), contentAlignment = Alignment.Center) {
        val wide = maxWidth >= 600.dp
        Surface(
            modifier = Modifier.fillMaxWidth().widthIn(max = if (wide) 480.dp else 520.dp),
            shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 5.dp
        ) {
            Column(Modifier.padding(if (wide) 34.dp else 24.dp), verticalArrangement = Arrangement.spacedBy(15.dp)) {
                Text("ANCHOR", fontSize = 18.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.5.sp, color = authInk)
                when (page) {
                    "server" -> {
                        Text("Connect Supabase", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = authInk)
                        Text("Enter your Supabase project URL and publishable key. These settings are stored securely on this device.", color = authMuted, fontSize = 13.sp)
                        OutlinedTextField(server, { server = it; error = null }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Supabase project URL") }, placeholder = { Text("https://your-project.supabase.co") })
                        OutlinedTextField(publishableKey, { publishableKey = it; error = null }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Publishable key") })
                        Text("Never enter a service_role or secret key.", color = authMuted, fontSize = 11.sp)
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        Button(onClick = {
                            try { auth.saveSupabaseConfig(server, publishableKey); error = null; page = "welcome" }
                            catch (e: Exception) { error = e.message }
                        }, modifier = Modifier.fillMaxWidth(), enabled = !busy, shape = RoundedCornerShape(14.dp)) { Text("Continue") }
                    }
                    "welcome" -> {
                        Spacer(Modifier.height(8.dp))
                        Text("Your life, in one place.", fontSize = 27.sp, fontWeight = FontWeight.Bold, color = authInk)
                        Text("Sign in to sync your ANCHOR apps, tasks and personal data across your devices.", color = authMuted, fontSize = 14.sp)
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = { page = "create"; error = null }, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(15.dp)) { Text("Create account") }
                        OutlinedButton(onClick = { page = "login"; error = null }, modifier = Modifier.fillMaxWidth().height(52.dp), shape = RoundedCornerShape(15.dp)) { Text("Log in to existing account") }
                        TextButton(onClick = { page = "server" }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Change server address", color = authMuted) }
                    }
                    else -> {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { page = "welcome"; error = null }) { Icon(Icons.Rounded.ArrowBack, "Back") }
                            Text(if (page == "create") "Create your account" else "Welcome back", fontSize = 23.sp, fontWeight = FontWeight.Bold, color = authInk)
                        }
                        Text("Use the email address linked to your ANCHOR account.", color = authMuted, fontSize = 13.sp)
                        OutlinedTextField(email, { email = it; error = null }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Email address") }, leadingIcon = { Icon(Icons.Rounded.Person, null) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email))
                        OutlinedTextField(password, { password = it; error = null }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Password") }, leadingIcon = { Icon(Icons.Rounded.Lock, null) }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        if (page == "create") {
                            OutlinedTextField(confirmation, { confirmation = it; error = null }, modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("Confirm password") }, visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                        }
                        Text("Password must contain at least 10 characters.", color = authMuted, fontSize = 11.sp)
                        error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        Button(
                            onClick = {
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
                            },
                            modifier = Modifier.fillMaxWidth().height(52.dp), enabled = !busy, shape = RoundedCornerShape(15.dp)
                        ) { if (busy) CircularProgressIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onPrimary, strokeWidth = 2.dp) else Text(if (page == "create") "Create account" else "Log in") }
                    }
                }
            }
        }
    }
}
