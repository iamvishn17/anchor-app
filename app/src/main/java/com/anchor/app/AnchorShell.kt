package com.anchor.app

import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material.icons.rounded.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.anchor.app.auth.AnchorAuth
import com.anchor.app.data.local.AnchorDatabase
import com.anchor.app.data.local.OutboxEntity
import com.anchor.app.data.local.clearAccountData
import com.anchor.app.data.sync.AnchorSyncEngine
import com.anchor.app.data.sync.AnchorSyncScheduler
import com.anchor.app.market.AccountApp
import com.anchor.app.market.AccountApps
import com.anchor.app.market.Market
import com.anchor.app.balance.BalanceScreen
import com.anchor.app.balance.BalanceTile
import com.anchor.app.hub.Hub
import com.anchor.app.ui.components.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class Section(val label: String) { APPS("Apps"), DASHBOARD("Dashboard"), SERVICES("Services") }
internal enum class SyncState { Connected, Syncing, Offline, Refused }

private const val BALANCE = "__balance__"
private const val SETTINGS = "__settings__"
private const val MARKET = "__market__"

@Composable
internal fun AnchorApp(taskDb: TaskDatabase, auth: AnchorAuth, onSignOut: () -> Unit, install: suspend (Uri) -> String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycleOwner = LocalLifecycleOwner.current
    val back = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
    val dao = remember { AnchorDatabase.get(context).dao() }
    val waiting by dao.observePendingCount().collectAsState(initial = 0)
    val refused by dao.observeFailedOperations().collectAsState(initial = emptyList())
    val lastSync by dao.observeLastSuccess().collectAsState(initial = null)
    val profileName by remember { taskDb.observeProfileName() }.collectAsState(initial = "")
    val email = remember { auth.username().orEmpty() }
    val displayName = profileName.ifBlank { email.substringBefore('@').ifBlank { "ANCHOR" } }

    var section by rememberSaveable { mutableStateOf(Section.DASHBOARD) }
    var openPage by rememberSaveable { mutableStateOf<String?>(null) }
    var untrusted by remember { mutableStateOf(auth.untrusted) }
    var showDrawer by remember { mutableStateOf(false) }
    var showSync by remember { mutableStateOf(false) }
    var unsentAtSignOut by remember { mutableStateOf<Int?>(null) }
    var signingOut by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    var undo by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    var apps by remember { mutableStateOf(loadApps(context)) }
    var openRequest by rememberSaveable { mutableStateOf<String?>(null) }
    var taskVersion by remember { mutableIntStateOf(0) }
    val accountApps by remember { AccountApps.observe(dao) }.collectAsState(initial = emptyList())
    val catalog = remember(apps) { apps.associate { it.id to AppCatalog.find(context, it) } }
    LaunchedEffect(apps) { withContext(Dispatchers.IO) { AppCatalog.refreshAll(context.applicationContext, dao) } }
    val hub = remember(apps) { Hub(context.applicationContext, dao, apps, scope) }
    val market = remember { Market(context.applicationContext, auth) }
    var installing by remember { mutableStateOf<String?>(null) }
    var offered by remember { mutableStateOf<AccountApp?>(null) }
    fun changed() { taskVersion++; AnchorSyncScheduler.runNow(context) }

    var syncing by remember { mutableStateOf(false) }
    var online by remember { mutableStateOf(isNetworkAvailable(context)) }
    DisposableEffect(context) {
        val manager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: android.net.Network) { online = true }
            override fun onLost(network: android.net.Network) { online = isNetworkAvailable(context) }
        }
        manager.registerDefaultNetworkCallback(callback)
        onDispose { runCatching { manager.unregisterNetworkCallback(callback) } }
    }
    val syncState = when {
        !online -> SyncState.Offline
        syncing -> SyncState.Syncing
        refused.isNotEmpty() -> SyncState.Refused
        else -> SyncState.Connected
    }
    fun sync(tell: Boolean = false, before: suspend () -> Unit = {}) {
        scope.launch {
            withContext(Dispatchers.IO) { before() }
            if (syncing) return@launch
            syncing = true
            try {
                withContext(Dispatchers.IO) { AnchorSyncEngine(context, auth, dao).sync() }
                taskVersion++
                apps = loadApps(context)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                if (tell) notice = if (isNetworkAvailable(context)) "Sync did not work. Your changes are safe on this phone."
                    else "You are offline. Your changes are safe on this phone."
            } finally { syncing = false }
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) sync() }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { delay(60_000); sync() }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            try {
                install(uri)
                apps = loadApps(context)
                apps.lastOrNull()?.let { market.installedFromFile(it.id); withContext(Dispatchers.IO) { taskDb.registerInstalledApp(it, auth) } }
                notice = if (online) "Installed." else "Installed. It will be added to your account when you are online."
                AnchorSyncScheduler.runNow(context)
                section = Section.APPS
            } catch (e: Exception) { error = e.message ?: "This package could not be installed." }
        }
    }

    fun open(page: String, request: String? = null) { openRequest = request; openPage = page }
    val host = AppHost(dao, hub, taskVersion, false, scope, ::changed, ::open) { text, back -> notice = text; undo = back?.let { text to it } }
    /** A download goes on when the person opens another page. */
    fun fetch(name: String, id: String, register: Boolean, work: suspend () -> Unit) {
        if (installing != null) { notice = "One app at a time, please."; return }
        installing = id
        scope.launch {
            try {
                work()
                apps = loadApps(context)
                if (register) apps.firstOrNull { it.id == id }?.let { withContext(Dispatchers.IO) { taskDb.registerInstalledApp(it, auth) } }
                notice = "$name is installed."
                changed()
            } catch (e: kotlinx.coroutines.CancellationException) { throw e
            } catch (e: Exception) { error = if (isNetworkAvailable(context)) e.message ?: "The app could not be installed." else "You are offline. Connect to the internet and try again."
            } finally { installing = null }
        }
    }

    BackHandler(enabled = openPage != null || section != Section.DASHBOARD) {
        if (openPage != null) { openPage = null; openRequest = null } else section = Section.DASHBOARD
    }

    val pageTitle = when (val page = openPage) {
        null -> null
        BALANCE -> "Balance"
        SETTINGS -> "Settings"
        MARKET -> "App Market"
        else -> apps.firstOrNull { it.id == page }?.name ?: "App"
    }
    BoxWithConstraints(Modifier.fillMaxSize().background(CanvasBg)) {
        val tablet = maxWidth >= 600.dp
        Column(Modifier.fillMaxSize()) {
            TopBar(tablet, section, pageTitle, syncState,
                onBack = { if (back != null) back.onBackPressed() else openPage = null },
                onSelect = { section = it; openPage = null },
                onSync = { showSync = true }, onAccount = { showDrawer = true })
            AnimatedContent(
                targetState = section to openPage, modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    val earlier = pageOrder(targetState) < pageOrder(initialState)
                    val side = if (earlier) -1 else 1
                    (slideInHorizontally { side * it / 4 } + fadeIn()).togetherWith(slideOutHorizontally { -side * it / 4 } + fadeOut())
                }, label = "page"
            ) { (activeSection, page) ->
                when {
                    page == BALANCE -> BalanceScreen(hub.balance.collectAsState().value, tablet)
                    page == MARKET -> MarketScreen(market, apps, online, installing, tablet, onOpen = { open(it) },
                        onInstall = { app -> fetch(app.name, app.id, true) { market.install(app) } }, notice = { notice = it })
                    page == SETTINGS -> SettingsScreen(taskDb, auth, profileName, email, tablet,
                        onSaved = { notice = "Saved."; AnchorSyncScheduler.runNow(context) })
                    page != null -> {
                        val app = apps.firstOrNull { it.id == page }
                        when {
                            app == null -> UnsupportedAppScreen(null, "This app is no longer installed.", tablet)
                            catalog[app.id] != null -> catalog[app.id]!!.Screen(host.on(tablet), openRequest)
                            !app.androidSupport -> UnsupportedAppScreen(app, "This app runs on Windows.", tablet)
                            else -> UnsupportedAppScreen(app, "This app needs a newer version of ANCHOR.", tablet)
                        }
                    }
                    activeSection == Section.APPS -> AppsScreen(apps, catalog, accountApps, installing, tablet,
                        onMarket = { open(MARKET) }, onOffer = { offered = it },
                        onInstall = { picker.launch(arrayOf("*/*")) }, onOpen = { open(it.id) },
                        onRemove = { app ->
                            scope.launch {
                                withContext(Dispatchers.IO) { removeApp(context, app.id); taskDb.unregisterApp(app.id) }
                                apps = loadApps(context)
                                AnchorSyncScheduler.runNow(context)
                                notice = "${app.name} was uninstalled."
                            }
                        })
                    else -> PageFrame(tablet) {
                        val gap = if (tablet) 18 else 12
                        WidgetArea(if (activeSection == Section.DASHBOARD) "dashboard" else "services", taskDb, apps, catalog, host.on(tablet),
                            columns = if (tablet) 4 else 2, gap = gap,
                            top = { if (activeSection == Section.DASHBOARD) BalanceTile(hub.balance.collectAsState().value, tablet) { open(BALANCE) } })
                    }
                }
            }
        }
        if (!tablet && openPage == null) SectionTabs(section, { section = it },
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 12.dp).widthIn(max = 420.dp))

        AnimatedVisibility(showDrawer, enter = fadeIn(), exit = fadeOut()) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = if (AnchorTheme.dark) .6f else .38f))
                .clickable(remember { MutableInteractionSource() }, indication = null) { showDrawer = false })
        }
        AnimatedVisibility(showDrawer, Modifier.align(Alignment.CenterEnd),
            enter = slideInHorizontally { it }, exit = slideOutHorizontally { it }) {
            AccountDrawer(displayName, email, untrusted, onUntrusted = { on -> untrusted = on; auth.untrusted = on },
                onSettings = { showDrawer = false; open(SETTINGS) },
                onSignOut = { showDrawer = false; scope.launch { unsentAtSignOut = withContext(Dispatchers.IO) { dao.pendingCount() } } })
        }
        BackHandler(enabled = showDrawer) { showDrawer = false }

        notice?.let { message ->
            val back = undo?.takeIf { it.first == message }?.second
            LaunchedEffect(message, back) { delay(if (back != null) 7000 else 3200); notice = null; undo = null }
            AnchorNotice(message, action = if (back != null) "Undo" else null, onAction = { notice = null; undo = null; back?.invoke() }, modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, bottom = if (tablet || openPage != null) 20.dp else 88.dp))
        }
    }

    error?.let { AnchorPanel("Not installed", { error = null }, it, buttons = { AnchorButton("OK", { error = null }) }) }
    offered?.let { app ->
        val here = apps.firstOrNull { it.id == app.id }
        AnchorPanel(if (here == null) "Install ${app.name}?" else "Update ${app.name}?", { offered = null },
            "${app.name} ${app.version} was installed on another of your devices. " + if (here == null) "Install it here too?" else "This phone has ${here.version}.", buttons = {
            AnchorButton("Not now", { offered = null }, kind = ButtonKind.Quiet)
            AnchorButton(if (here == null) "Install" else "Update", { offered = null; fetch(app.name, app.id, false) { AccountApps.install(context, auth, app) } })
        })
    }
    if (showSync) SyncPanel(syncState, waiting, lastSync, refused,
        onDismiss = { showSync = false }, onSync = { sync(tell = true) },
        onRetry = { op -> sync(tell = true) { dao.retryFailedOperation(op.opId) } },
        onUseServer = { op -> sync(tell = true) { dao.useServerVersionForFailedOperation(op.opId) } })
    unsentAtSignOut?.let { unsent ->
        val text = if (unsent > 0) "$unsent ${if (unsent == 1) "change is" else "changes are"} not uploaded yet. ANCHOR tries once more, and then removes your data from this phone. Anything that cannot be uploaded is lost."
            else "Your data is removed from this phone. It stays in your account."
        AnchorPanel("Sign out?", { if (!signingOut) unsentAtSignOut = null }, text, buttons = {
            AnchorButton("Cancel", { unsentAtSignOut = null }, kind = ButtonKind.Quiet, enabled = !signingOut)
            AnchorButton(if (signingOut) "Signing out…" else "Sign out", {
                signingOut = true
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching { AnchorSyncEngine(context, auth, dao).sync() }
                        clearAccountData(context, dao)
                        auth.revokeAndClear()
                    }
                    onSignOut()
                }
            }, kind = ButtonKind.Danger, enabled = !signingOut)
        })
    }
}

private fun pageOrder(page: Pair<Section, String?>): Int = if (page.second != null) 3 else page.first.ordinal

internal fun isNetworkAvailable(context: android.content.Context): Boolean {
    val manager = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork ?: return false) ?: return false
    return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

@Composable
internal fun AnchorLogo(size: Int) {
    Image(painterResource(R.drawable.anchor_logo), null, Modifier.size(size.dp),
        colorFilter = if (AnchorTheme.dark) androidx.compose.ui.graphics.ColorFilter.tint(graphColor(1)) else null)
}

@Composable
private fun TopBar(
    tablet: Boolean, section: Section, pageTitle: String?, sync: SyncState,
    onBack: () -> Unit, onSelect: (Section) -> Unit, onSync: () -> Unit, onAccount: () -> Unit
) {
    Row(Modifier.fillMaxWidth().background(TopBarBg).heightIn(min = if (tablet) 68.dp else 56.dp)
        .padding(start = if (pageTitle != null) 6.dp else 16.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (pageTitle != null) {
                IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowBack, "Back", tint = Ink) }
                Text(pageTitle, color = Ink, fontSize = 18.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else {
                AnchorLogo(28)
                Spacer(Modifier.width(8.dp))
                Text("ANCHOR", color = Ink, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = 2.sp, maxLines = 1)
            }
        }
        if (tablet) SectionTabs(section, onSelect, Modifier.padding(horizontal = 12.dp).width(330.dp), raised = false)
        Row(if (tablet) Modifier.weight(1f) else Modifier, horizontalArrangement = Arrangement.End) {
            val pulse = if (sync == SyncState.Syncing) rememberInfiniteTransition(label = "sync")
                .animateFloat(1f, .35f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "pulse").value else 1f
            IconButton(onClick = onSync) {
                val label = when (sync) {
                    SyncState.Connected -> "Sync: connected"; SyncState.Syncing -> "Sync: working"
                    SyncState.Offline -> "Sync: offline"; SyncState.Refused -> "Sync: needs attention"
                }
                Icon(if (sync == SyncState.Offline) Icons.Rounded.WifiOff else Icons.Rounded.Wifi, label, Modifier.alpha(pulse),
                    tint = when (sync) { SyncState.Offline -> Muted; SyncState.Refused -> Amber; else -> Green })
            }
            IconButton(onClick = onAccount) { Icon(Icons.Rounded.AccountCircle, "Account", tint = Ink) }
        }
    }
}

@Composable
private fun SectionTabs(section: Section, onSelect: (Section) -> Unit, modifier: Modifier = Modifier, raised: Boolean = true) {
    Surface(modifier, shape = RoundedCornerShape(50), color = CardBg, shadowElevation = if (raised) 10.dp else 0.dp) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(5.dp)) {
            val width = maxWidth / Section.entries.size
            val x by animateDpAsState(width * section.ordinal, tween(260), label = "tab")
            Box(Modifier.offset(x = x).width(width).height(46.dp).clip(RoundedCornerShape(50)).background(Ink))
            Row(Modifier.fillMaxWidth()) {
                Section.entries.forEach { item ->
                    val active = item == section
                    Box(Modifier.weight(1f).height(46.dp).clip(RoundedCornerShape(50)).selectable(active, role = Role.Tab) { onSelect(item) },
                        contentAlignment = Alignment.Center) {
                        Text(item.label, color = if (active) OnInk else Muted, fontSize = narrowText(13), maxLines = 1, overflow = TextOverflow.Ellipsis,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium)
                    }
                }
            }
        }
    }
}

@Composable
private fun AccountDrawer(name: String, email: String, untrusted: Boolean, onUntrusted: (Boolean) -> Unit, onSettings: () -> Unit, onSignOut: () -> Unit) {
    Surface(Modifier.fillMaxHeight().widthIn(max = 300.dp).fillMaxWidth(.82f)
        .clickable(remember { MutableInteractionSource() }, indication = null) {},
        shape = RoundedCornerShape(topStart = 20.dp, bottomStart = 20.dp), color = Raised) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(vertical = 22.dp)) {
            Column(Modifier.padding(horizontal = 20.dp)) {
                Box(Modifier.size(56.dp).clip(CircleShape).background(AccentTint), contentAlignment = Alignment.Center) {
                    Text(name.take(1).uppercase(), color = Accent, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                }
                Spacer(Modifier.height(12.dp))
                Text(name, color = Ink, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                if (email.isNotBlank()) Text(email, color = Muted, fontSize = 13.sp)
            }
            Spacer(Modifier.height(20.dp))
            DrawerRow("Settings", Ink, onSettings)
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Untrusted device", Modifier.weight(1f), color = Ink, fontSize = 16.sp)
                com.anchor.app.alarm.AnchorSwitch(untrusted, "Untrusted device", onUntrusted)
            }
            if (untrusted) Text("When you close ANCHOR on this device you are signed out. The next time it asks for your password. Alarms still ring.", Modifier.padding(horizontal = 20.dp), color = Muted, fontSize = 13.sp, lineHeight = 18.sp)
            DrawerRow("Sign out", ErrorText, onSignOut)
        }
    }
}

@Composable
private fun DrawerRow(label: String, color: Color, onClick: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.CenterStart) { Text(label, color = color, fontSize = 16.sp) }
}

private fun syncTime(at: Long): String {
    val time = Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault())
    val clock = time.format(DateTimeFormatter.ofPattern("HH:mm"))
    return if (time.toLocalDate() == LocalDate.now()) "today at $clock" else "${time.format(DateTimeFormatter.ofPattern("d MMM"))} at $clock"
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SyncPanel(
    state: SyncState, waiting: Int, lastSync: Long?, refused: List<OutboxEntity>,
    onDismiss: () -> Unit, onSync: () -> Unit, onRetry: (OutboxEntity) -> Unit, onUseServer: (OutboxEntity) -> Unit
) {
    AnchorPanel("Sync", onDismiss, buttons = {
        AnchorButton("Close", onDismiss, kind = ButtonKind.Quiet)
        AnchorButton(if (state == SyncState.Syncing) "Syncing…" else "Sync now", onSync, enabled = state != SyncState.Syncing && state != SyncState.Offline)
    }) {
        @Composable fun line(label: String, value: String) {
            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp)) {
                Text(label, Modifier.weight(1f), color = Muted, fontSize = 14.sp)
                Text(value, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            }
        }
        line("Status", when (state) {
            SyncState.Offline -> "Offline"; SyncState.Syncing -> "Syncing"
            SyncState.Refused -> "Needs attention"; SyncState.Connected -> "Connected"
        })
        line("Last sync", lastSync?.let { syncTime(it) } ?: "Not yet")
        line("Waiting to upload", waiting.toString())
        if (refused.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            Text("Refused by the server", color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            refused.forEach { op ->
                Column(Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(Track).padding(12.dp)) {
                    Text("${op.appId} · ${op.recordType}", color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(op.lastError ?: "No reason was given.", color = Muted, fontSize = 13.sp)
                    Spacer(Modifier.height(8.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AnchorButton("Try again", { onRetry(op) }, kind = ButtonKind.Secondary)
                        AnchorButton("Use the server's version", { onUseServer(op) }, kind = ButtonKind.Secondary)
                    }
                }
            }
        }
    }
}

@Composable
internal fun PageFrame(tablet: Boolean, content: @Composable ColumnScope.() -> Unit) {
    Box(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 1080.dp).fillMaxWidth().padding(horizontal = if (tablet) 28.dp else 16.dp)
            .padding(top = if (tablet) 22.dp else 16.dp, bottom = if (tablet) 28.dp else 96.dp), content = content)
    }
}
