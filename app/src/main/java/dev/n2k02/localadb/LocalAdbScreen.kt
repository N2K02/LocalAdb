package dev.n2k02.localadb

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import kotlin.math.roundToInt
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.text.selection.SelectionContainer
import rikka.shizuku.Shizuku
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.n2k02.updater.N2K02UpdateBadgedIcon
import dev.n2k02.updater.N2K02UpdateBadge
import dev.n2k02.updater.N2K02UpdateScreen
import dev.n2k02.updater.hasPendingUpdate

private fun iconFor(page: Page): ImageVector = when (page) {
    Page.HOME -> Icons.Rounded.Home
    Page.APPS -> Icons.Rounded.Apps
    Page.ADB -> Icons.Rounded.Terminal
    Page.COMMAND_LIBRARY -> Icons.Rounded.MenuBook
    Page.SETTINGS -> Icons.Rounded.Settings
    Page.ADB_CONNECTION -> Icons.Rounded.Wifi
    Page.STARTUP -> Icons.Rounded.RestartAlt
    Page.INSTALL_HISTORY -> Icons.Rounded.History
    Page.UPDATES -> Icons.Rounded.SystemUpdate
}

private fun titleFor(page: Page): String = when (page) {
    Page.HOME -> "Home"
    Page.APPS -> "Apps"
    Page.ADB -> "ADB console"
    Page.COMMAND_LIBRARY -> "Commands"
    Page.SETTINGS -> "Settings"
    Page.ADB_CONNECTION -> "ADB connection"
    Page.STARTUP -> "Start on boot"
    Page.INSTALL_HISTORY -> "Installation history"
    Page.UPDATES -> "Updates"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalAdbScreen(onQuit: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(Page.HOME) }
    // Hoist the unsent draft so opening the Commands submenu never loses text.
    var adbDraft by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(""))
    }
    // Main tabs remember actual visit order, rather than always returning Home.
    var visitedTabs by rememberSaveable { mutableStateOf(listOf(Page.HOME.name)) }
    val mainTabs = remember { listOf(Page.HOME, Page.APPS, Page.ADB, Page.SETTINGS) }
    val pageState = rememberSaveableStateHolder()

    fun selectMainTab(tab: Page) {
        val target = Navigation.selectTab(page, tab)
        visitedTabs = TabVisitHistory.select(visitedTabs, target.name)
        page = target
    }

    fun goBack() {
        when (page) {
            Page.COMMAND_LIBRARY, Page.ADB_CONNECTION, Page.STARTUP, Page.INSTALL_HISTORY, Page.UPDATES -> {
                val parent = Navigation.back(page)
                if (parent != Page.valueOf(visitedTabs.last())) {
                    visitedTabs = TabVisitHistory.select(visitedTabs, parent.name)
                }
                page = parent
            }
            else -> {
                val (remaining, previous) = TabVisitHistory.pop(visitedTabs)
                if (previous != null) {
                    visitedTabs = remaining
                    page = Page.valueOf(previous)
                } else {
                    page = Page.HOME
                }
            }
        }
    }
    BackHandler(enabled = page != Page.HOME || visitedTabs.size > 1) { goBack() }
    val updates by LiveUpdater.controller.status.collectAsStateWithLifecycle()

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(iconFor(page), contentDescription = null,
                            modifier = Modifier.size(24.dp))
                        Text(titleFor(page), style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                },
                navigationIcon = {
                    if (page !in mainTabs) IconButton(onClick = { goBack() }) {
                        Icon(Icons.Rounded.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    Row(
                        modifier = Modifier.padding(end = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Constrain the 108dp launcher vector; otherwise it hides page titles.
                        Icon(painterResource(R.drawable.ic_localadb),
                            contentDescription = "LocalAdb",
                            modifier = Modifier.size(25.dp), tint = Color.Unspecified)
                        Text("LocalAdb", style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface),
            )
        },
        bottomBar = {
            NavigationBar(
                modifier = Modifier.clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)),
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 0.dp,
            ) {
                NavigationBarItem(
                    selected = page == Page.HOME,
                    onClick = { selectMainTab(Page.HOME) },
                    icon = { Icon(Icons.Rounded.Home, contentDescription = null) },
                    label = { Text("Home") })
                NavigationBarItem(
                    selected = page == Page.APPS,
                    onClick = { selectMainTab(Page.APPS) },
                    icon = { Icon(Icons.Rounded.Apps, contentDescription = null) },
                    label = { Text("Apps") })
                NavigationBarItem(
                    selected = page == Page.ADB || page == Page.COMMAND_LIBRARY,
                    onClick = { selectMainTab(Page.ADB) },
                    icon = { Icon(Icons.Rounded.Terminal, contentDescription = "ADB shell") },
                    label = { Text("ADB") })
                NavigationBarItem(
                    selected = page in listOf(Page.SETTINGS, Page.ADB_CONNECTION, Page.STARTUP, Page.INSTALL_HISTORY, Page.UPDATES),
                    onClick = { selectMainTab(Page.SETTINGS) },
                    icon = {
                        N2K02UpdateBadgedIcon(updates) {
                            Icon(Icons.Rounded.Settings, contentDescription = "Settings")
                        }
                    },
                    label = { Text("Settings") })
                NavigationBarItem(
                    selected = false,
                    onClick = onQuit,
                    icon = { Icon(Icons.Rounded.PowerSettingsNew, contentDescription = "Quit LocalAdb") },
                    label = { Text("Quit") })
            }
        }
    ) { inset ->
        // A passive gesture waits for a real horizontal swipe and leaves ordinary
        // scrolling and input alone. ADB's nested output tabs take precedence.
        val currentIndex = mainTabs.indexOf(page)
        val pageModifier = if (currentIndex >= 0) {
            Modifier.padding(inset).swipeTabNavigation(
                onSwipeLeft = { if (currentIndex < mainTabs.lastIndex)
                    selectMainTab(mainTabs[currentIndex + 1]) },
                onSwipeRight = { if (currentIndex > 0)
                    selectMainTab(mainTabs[currentIndex - 1]) },
                canSwipeLeft = currentIndex < mainTabs.lastIndex,
                canSwipeRight = currentIndex > 0,
            )
        } else Modifier.padding(inset)
        // Retain only saveable UI state, never hidden active compositions.
        pageState.SaveableStateProvider(page.name) {
        when (page) {
            Page.HOME -> HomePage(pageModifier)
            Page.ADB -> AdbConsolePage(
                modifier = pageModifier,
                input = adbDraft,
                onInputChange = { adbDraft = it },
                onOpenConnection = { page = Page.ADB_CONNECTION },
                onOpenCommands = { page = Page.COMMAND_LIBRARY },
            )
            Page.COMMAND_LIBRARY -> CommandLibraryPage(
                modifier = Modifier.padding(inset),
                onUse = { selected ->
                    adbDraft = TextFieldValue(selected,
                        selection = TextRange(selected.length))
                    page = Page.ADB
                },
            )
            Page.SETTINGS -> SettingsPage(pageModifier, updates.hasPendingUpdate()) {
                page = it
            }
            Page.ADB_CONNECTION -> AdbConnectionPage(Modifier.padding(inset))
            Page.STARTUP -> StartupPage(Modifier.padding(inset))
            Page.APPS -> AppsPage(pageModifier)
            Page.INSTALL_HISTORY -> InstallHistoryPage(Modifier.padding(inset))
            Page.UPDATES -> UpdatesPage(Modifier.padding(inset))
        }
        }
    }
}

@Composable
private fun HomePage(modifier: Modifier) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var automationEnabled by remember { mutableStateOf(ShizukuIntentAccess.isEnabled(context)) }
    var intentInstructionsExpanded by rememberSaveable { mutableStateOf(false) }
    var automationToken by remember { mutableStateOf(
        if (ShizukuIntentAccess.isEnabled(context)) ShizukuIntentAccess.token(context) else ""
    ) }
    val connection by AdbEngine.status.collectAsStateWithLifecycle()
    val shizuku by NativeShizukuManager.state.collectAsStateWithLifecycle()
    val helperTest by LocalHelperDiagnostics.state.collectAsStateWithLifecycle()
    val bootstrapPermissions by AdbPermissionBootstrap.state.collectAsStateWithLifecycle()
    var downloadAccess by remember { mutableStateOf(ApkDownloadAccess.granted()) }
    val permissions = DashboardPresentation.withDownloadAccess(bootstrapPermissions, ApkDownloadAccess.supported(), downloadAccess)
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) downloadAccess = ApkDownloadAccess.granted()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    val storageLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) { downloadAccess = ApkDownloadAccess.granted() }
    var storageSettingsError by remember { mutableStateOf(false) }
    var showDiagnostics by rememberSaveable { mutableStateOf(false) }
    var shizukuExpanded by rememberSaveable { mutableStateOf(true) }
    var shizukuDetailsExpanded by rememberSaveable { mutableStateOf(false) }
    var appCounts by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    // Count real eligible installed apps, not invented screenshot values.
    // Let the first frame render before optional package discovery.
    var binderRevision by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) {
        fun changed() {
            NativeShizukuManager.invalidateReport()
            binderRevision++
        }
        val dead = Shizuku.OnBinderDeadListener { changed() }
        val received = Shizuku.OnBinderReceivedListener { changed() }
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addBinderReceivedListener(received)
        onDispose {
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeBinderReceivedListener(received)
        }
    }
    LaunchedEffect(binderRevision) {
        if (binderRevision != 0) withContext(Dispatchers.IO) {
            NativeShizukuManager.refresh(context.applicationContext)
        }
    }
    val shellReport by produceState<String?>(null, shizuku.serviceReady, binderRevision) {
        value = null
        if (shizuku.serviceReady) {
            value = withContext(Dispatchers.IO) {
                NativeShizukuManager.shellReport(context.applicationContext)
            } ?: "Permission snapshot unavailable"
        }
    }
    LaunchedEffect(shizuku.serviceReady) {
        if (!shizuku.serviceReady) LocalHelperDiagnostics.cancel()
        appCounts = null
        try {
            withFrameNanos { }
            appCounts = AppAccessRepository.dashboardCounts(context.applicationContext)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Counts stay unavailable; never claim zero clients after a scan error.
        }
    }

    Column(
        modifier = modifier.fillMaxSize().verticalScroll(remember { androidx.compose.foundation.ScrollState(0) })
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ModernPanel(Modifier.fillMaxWidth(), DashboardTone.INFO, compact = true) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ModernSectionHeader(
                    title = "ADB connection", icon = Icons.Rounded.Wifi,
                    tone = DashboardTone.INFO,
                    subtitle = if (connection.connected) "Authorized ADB shell · UID 2000"
                    else "Waiting for an authorized ADB shell",
                    status = if (connection.connected) "Ready" else when (connection.phase) {
                        Phase.SEARCHING -> "Searching"
                        Phase.PAIRING -> "Pairing"
                        Phase.CONNECTING -> "Connecting"
                        Phase.NEEDS_HELP -> "Setup needed"
                        Phase.STOPPED -> "Stopped"
                        else -> "Offline"
                    },
                    statusTone = when {
                        connection.connected -> DashboardTone.GOOD
                        connection.phase in listOf(Phase.SEARCHING, Phase.PAIRING, Phase.CONNECTING) -> DashboardTone.INFO
                        connection.phase == Phase.NEEDS_HELP -> DashboardTone.WARN
                        else -> DashboardTone.NEUTRAL
                    },
                    compact = true,
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HomeMetric("Shell", if (connection.connected) "2000" else "—",
                        Icons.Rounded.Terminal, Modifier.weight(1f),
                        if (connection.connected) DashboardTone.GOOD else DashboardTone.WARN)
                    HomeMetric("Pairing", when {
                        connection.connected -> "Paired"
                        connection.pairingPort != null -> "Found"
                        else -> "Waiting"
                    }, Icons.Rounded.Link, Modifier.weight(1f),
                        if (connection.connected) DashboardTone.GOOD else DashboardTone.WARN)
                    HomeMetric("Transport", when {
                        connection.tcpConnected -> "TCP"
                        connection.connected -> "TLS"
                        else -> "—"
                    }, Icons.Rounded.SettingsEthernet, Modifier.weight(1f))
                    HomeMetric("Discovery", if (connection.scanning) "Scan" else "Idle",
                        Icons.Rounded.Radar, Modifier.weight(1f), DashboardTone.NEUTRAL)
                }
                if (!connection.connected) {
                    Text(connection.message, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }

        AdbHomeSetupCard()
        ModernPanel(Modifier.fillMaxWidth(), DashboardTone.INFO, compact = true) {
            Column(
                modifier = Modifier.animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ModernSectionHeader(
                    title = "Shizuku server", icon = Icons.Rounded.Security,
                    tone = if (shizuku.serviceReady) DashboardTone.GOOD else DashboardTone.INFO,
                    subtitle = if (shizuku.serviceReady && !shizuku.manuallyStopped && !shizuku.stopping) "Embedded Shizuku server · UID 2000"
                        else shizuku.message,
                    status = when {
                        shizuku.stopping -> "Stopping"
                        shizuku.starting -> "Starting"
                        shizuku.manuallyStopped && (shizuku.serviceReady || shizuku.launchRetryBlocked) -> "Stop unverified"
                        shizuku.serviceReady -> "Ready"
                        shizuku.manuallyStopped -> "Stopped"
                        else -> "Offline"
                    },
                    statusTone = when {
                        shizuku.starting || shizuku.stopping -> DashboardTone.WARN
                        shizuku.manuallyStopped && (shizuku.serviceReady || shizuku.launchRetryBlocked) -> DashboardTone.WARN
                        shizuku.serviceReady -> DashboardTone.GOOD
                        shizuku.manuallyStopped -> DashboardTone.NEUTRAL
                        else -> DashboardTone.ERROR
                    },
                    compact = true,
                    trailingAction = {
                        TextButton(onClick = { shizukuExpanded = !shizukuExpanded },
                            contentPadding = PaddingValues(horizontal = 4.dp)) {
                            Text(if (shizukuExpanded) "Collapse" else "Expand",
                                style = MaterialTheme.typography.labelMedium)
                            Icon(if (shizukuExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                contentDescription = if (shizukuExpanded) "Collapse Shizuku server" else "Expand Shizuku server",
                                modifier = Modifier.size(16.dp))
                        }
                    },
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    HomeMetric("Binder", if (shizuku.serviceReady) "Active" else "Offline",
                        Icons.Rounded.Dns, Modifier.weight(1f),
                        if (shizuku.serviceReady) DashboardTone.GOOD else DashboardTone.WARN)
                    HomeMetric("Shell", if (shizuku.serviceReady) "2000" else "—",
                        Icons.Rounded.VerifiedUser, Modifier.weight(1f),
                        if (shizuku.serviceReady) DashboardTone.GOOD else DashboardTone.NEUTRAL)
                    HomeMetric("Eligible apps", appCounts?.first?.toString() ?: "—",
                        Icons.Rounded.Apps, Modifier.weight(1f))
                    HomeMetric("ADB grants", appCounts?.second?.toString() ?: "—",
                        Icons.Rounded.Key, Modifier.weight(1f))
                }
                if (shizukuExpanded) {
                // Three compact controls share one row; their full actions remain available.
                Row(Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer),
                        onClick = { NativeShizukuManager.stop(context) },
                        enabled = !shizuku.stopping &&
                            (!shizuku.manuallyStopped || shizuku.serviceReady || shizuku.launchRetryBlocked || shizuku.starting)
                    ) {
                        Icon(Icons.Rounded.Stop, contentDescription = null,
                            modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Stop", maxLines = 1)
                    }
                    FilledTonalButton(
                        modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        onClick = { NativeShizukuManager.restart(context) },
                        enabled = !shizuku.starting && !shizuku.stopping
                    ) {
                        Icon(Icons.Rounded.RestartAlt, contentDescription = null,
                            modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("Restart", maxLines = 1)
                    }
                    OutlinedButton(
                        modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 6.dp),
                        onClick = { LocalHelperDiagnostics.start(context) },
                        enabled = shizuku.serviceReady && !shizuku.starting &&
                            !shizuku.stopping && !helperTest.running
                    ) {
                        Icon(Icons.Rounded.Science, contentDescription = null,
                            modifier = Modifier.size(15.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(if (helperTest.running) "Testing…" else "Test helper",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (helperTest.running || helperTest.message != "LocalHelper not tested") {
                    Text(helperTest.message, style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (!shizuku.serviceReady || shizuku.manuallyStopped) Text(
                    if (shizuku.manuallyStopped) "Shizuku auto-start paused until Restart."
                    else "Shizuku starts automatically after ADB verifies shell UID 2000.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                TextButton(onClick = { shizukuDetailsExpanded = !shizukuDetailsExpanded }) {
                    Text(if (shizukuDetailsExpanded) "Hide advanced details" else "Advanced details")
                    Icon(if (shizukuDetailsExpanded) Icons.Rounded.ExpandLess
                        else Icons.Rounded.ExpandMore, contentDescription = null)
                }
                if (shizukuDetailsExpanded) {
                Text("Server engine: bundled Shizuku-Next",
                    style = MaterialTheme.typography.bodySmall)
                if (shizuku.serviceReady) {
                    Text("Shell permissions at connection · operations untested",
                        style = MaterialTheme.typography.labelMedium)
                    Text(shellReport ?: "Checking permissions…", style = MaterialTheme.typography.bodySmall)
                }
                Text(shizuku.lifecycleBackend, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(if (shizuku.supervisedStart) "Rust launch supervisor verified"
                    else "Launch supervisor not yet observed", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(shizuku.startDurationMs?.let { "Last verified start: ${it} ms" }
                    ?: "Start duration unavailable", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (shizuku.integrityRetryBlocked) Text(
                    "Automatic retry paused after confirmed payload checksum mismatch. Restart to retry.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else if (shizuku.launchRetryBlocked) Text(
                    if (shizuku.manuallyStopped) "Shutdown not verified. Tap Stop to retry; automatic start is paused."
                    else "Previous launch not verified. Restart to recheck the old server first.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                else if (shizuku.recoveryFailures > 0) Text(
                    "Recent failed starts: " + shizuku.recoveryFailures + " · Adaptive retry",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                HorizontalDivider()
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Shizuku start / stop intents", style = MaterialTheme.typography.titleSmall)
                        Text("Allow automation apps to control the Shizuku server using a secret token.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(checked = automationEnabled, onCheckedChange = { enabled ->
                        ShizukuIntentAccess.setEnabled(context, enabled)
                        automationEnabled = enabled
                        automationToken = if (enabled) ShizukuIntentAccess.token(context) else ""
                    })
                }
                if (automationEnabled) {
                    val token = automationToken
                    Text("Token (keep private)", style = MaterialTheme.typography.labelMedium)
                    SelectionContainer {
                        Text(token, fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(token))
                        }) { Text("Copy token") }
                        OutlinedButton(onClick = {
                            automationToken = ShizukuIntentAccess.rotateToken(context)
                        }) { Text("Regenerate") }
                    }
                    TextButton(onClick = {
                        intentInstructionsExpanded = !intentInstructionsExpanded
                    }) {
                        Icon(
                            if (intentInstructionsExpanded) Icons.Rounded.ExpandLess
                            else Icons.Rounded.ExpandMore,
                            contentDescription = null
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(if (intentInstructionsExpanded) "Hide instructions" else "Instructions")
                    }
                    if (intentInstructionsExpanded) {
                        Text("1. Enable Shizuku start / stop intents.\n" +
                            "2. Copy the token and keep it private.\n" +
                            "3. Run a command from ADB or configure an automation app to send " +
                            "the same broadcast action and string extra auth.\n" +
                            "4. Regenerate the token to revoke previously copied commands.",
                            style = MaterialTheme.typography.bodySmall)
                        val startCommand = "adb shell am broadcast -a " +
                            ShizukuIntentAccess.ACTION_START + " -p " +
                            context.packageName + " --es auth " + token
                        val stopCommand = "adb shell am broadcast -a " +
                            ShizukuIntentAccess.ACTION_STOP + " -p " +
                            context.packageName + " --es auth " + token
                        Text("Start Shizuku", style = MaterialTheme.typography.labelLarge)
                        SelectionContainer {
                            Text(startCommand, style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace)
                        }
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(startCommand))
                        }) { Text("Copy start command") }
                        Text("Stop Shizuku", style = MaterialTheme.typography.labelLarge)
                        SelectionContainer {
                            Text(stopCommand, style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace)
                        }
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(stopCommand))
                        }) { Text("Copy stop command") }
                        Text("These commands contain the secret token. Avoid sharing them " +
                            "or including them in public logs.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (shizuku.diagnostics.isNotBlank()) {
                    TextButton(onClick = { showDiagnostics = !showDiagnostics }) {
                        Text(if (showDiagnostics) "Hide Shizuku diagnostics"
                        else "Show Shizuku diagnostics")
                    }
                    if (showDiagnostics) {
                        SelectionContainer {
                            Text(shizuku.diagnostics,
                                style = MaterialTheme.typography.bodySmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.error)
                        }
                    }
                }
                }
                }
            }
        }

        ModernPanel(Modifier.fillMaxWidth(), DashboardTone.GOOD, compact = true) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ModernSectionHeader(
                    title = "Android permissions",
                    subtitle = DashboardPresentation.permissionSummary(
                        permissions.finished, permissions.granted, permissions.unavailable),
                    icon = Icons.Rounded.Lock,
                    tone = DashboardTone.INFO,
                    status = if (permissions.finished)
                        permissions.granted.size.toString() + " granted" else "Checking",
                    statusTone = if (permissions.finished && permissions.granted.isNotEmpty())
                        DashboardTone.GOOD else DashboardTone.WARN,
                    compact = true,
                )
                if (!permissions.finished) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else {
                    val all = permissions.granted.sorted().map { it to true } +
                        permissions.unavailable.sorted().map { it to false }
                    if (all.isEmpty()) {
                        Text("No automatic Android permissions are requested.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        // Horizontal scrolling preserves long permission names on narrow devices.
                        Row(
                            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            all.forEach { (permission, granted) ->
                                ModernStatusChip(
                                    DashboardPresentation.permissionName(permission),
                                    if (granted) DashboardTone.GOOD else DashboardTone.WARN,
                                    compact = true,
                                    icon = if (granted) Icons.Rounded.CheckCircle
                                    else Icons.Rounded.ErrorOutline
                                )
                            }
                        }
                    }
                    val coverage = DashboardPresentation.permissionCoverage(
                        permissions.finished, permissions.granted.size,
                        permissions.unavailable.size
                    )
                    if (coverage != null && coverage < 1f) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            LinearProgressIndicator(
                                progress = { coverage },
                                modifier = Modifier.weight(1f),
                                color = DashboardTone.GOOD.uiAccent,
                            )
                            Text("${(coverage * 100).roundToInt()}% (${permissions.granted.size}/${all.size})",
                                style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
                if (ApkDownloadAccess.supported()) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Folder, contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary)
                        Column(Modifier.weight(1f)) {
                            Text("All files access", style = MaterialTheme.typography.titleSmall)
                            Text(if (downloadAccess) "Granted · downloaded APKs" else "Optional · automatic APK import",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        ModernStatusChip(if (downloadAccess) "Granted" else "Not granted",
                            if (downloadAccess) DashboardTone.GOOD else DashboardTone.WARN, compact = true)
                    }
                    FilledTonalButton(onClick = {
                        storageSettingsError = runCatching { storageLauncher.launch(ApkDownloadAccess.settingsIntent(context)) }.isFailure
                    }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (downloadAccess) "Manage file access" else "Allow all files access")
                    }
                    if (storageSettingsError) Text("Open Android Settings → Special app access → All files access.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        AndroidAutoInstallerCard()

    }
}

@Composable
private fun SettingsPage(modifier: Modifier, hasUpdate: Boolean, onNavigate: (Page) -> Unit) {
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text("General", style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
        Surface(shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column {
        ListItem(
            headlineContent = { Text("ADB connection") },
            supportingContent = { Text("Pairing, verified shell, automatic recovery and TCP/5555") },
            leadingContent = { Icon(Icons.Rounded.Wifi, contentDescription = null) },
            trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable { onNavigate(Page.ADB_CONNECTION) })
        HorizontalDivider(Modifier.padding(horizontal = 16.dp),
            color = MaterialTheme.colorScheme.outlineVariant)
        ListItem(
            headlineContent = { Text("Start on boot") },
            supportingContent = { Text(StartupText.row(
                AdbSettings.get(LocalContext.current, AdbSettings.Option.START_ON_BOOT))) },
            leadingContent = { Icon(Icons.Rounded.RestartAlt, contentDescription = null) },
            trailingContent = { Icon(Icons.Rounded.ChevronRight, contentDescription = null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable { onNavigate(Page.STARTUP) })
            }
        }
        Text("App", style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp))
        Surface(shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column {
        ListItem(headlineContent = { Text("Installation history") },
            supportingContent = { Text("APK versions, results and details · Last 3 days") },
            leadingContent = { Icon(Icons.Rounded.History, null) },
            trailingContent = { Icon(Icons.Rounded.ChevronRight, null) },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable { onNavigate(Page.INSTALL_HISTORY) })
        HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        ListItem(
            headlineContent = { Text("Updates") },
            supportingContent = { Text(if (hasUpdate) "An update is available" else "Version and release channels") },
            leadingContent = { Icon(Icons.Rounded.SystemUpdate, contentDescription = null) },
            trailingContent = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (hasUpdate) N2K02UpdateBadge(LiveUpdater.controller.status.collectAsStateWithLifecycle().value)
                    Icon(Icons.Rounded.ChevronRight, contentDescription = null)
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = Modifier.clickable { onNavigate(Page.UPDATES) })
        }
        }
    }
}

@Composable
private fun UpdatesPage(modifier: Modifier) {
    val experimentalEnabled by LiveUpdater.experimentalEnabled.collectAsStateWithLifecycle()
    N2K02UpdateScreen(
        controller = LiveUpdater.controller,
        installGuard = LiveUpdater.installGuard,
        modifier = modifier.padding(16.dp),
        experimentalEnabled = experimentalEnabled,
        onExperimentalEnabledChange = LiveUpdater::setExperimentalEnabled,
    )
}
