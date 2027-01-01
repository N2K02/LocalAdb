package dev.n2k02.localadb

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.animateContentSize
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.FileOpen
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun AndroidAutoInstallerCard() {
    val context = LocalContext.current
    val activity = context as? MainActivity
    val state by AndroidAutoPackageInstaller.state.collectAsStateWithLifecycle()
    val server by NativeShizukuManager.state.collectAsStateWithLifecycle()
    var showDetails by rememberSaveable { mutableStateOf(false) }
    var showMethods by rememberSaveable { mutableStateOf(false) }
    var hostVersion by remember { mutableStateOf<String?>(null) }
    var hostChecked by remember { mutableStateOf(false) }
    LaunchedEffect(context.applicationContext) {
        hostVersion = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            CarApkInspection.hostVersion(context.applicationContext)
        }
        hostChecked = true
    }
    val actions = DashboardPresentation.installerActions(
        selected = state.packageName != null, busy = state.busy, pending = state.pending,
        activityAvailable = activity != null, shizukuReady = server.serviceReady && !server.starting && !server.stopping,
    )
    val primaryAction = DashboardPresentation.installerPrimaryAction(
        selected = state.packageName != null, busy = state.busy, pending = state.pending,
        installed = state.success,
    )
    val sdkSupported = state.carReport?.sdkSupported != false
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            showDetails = false
            showMethods = false
            AndroidAutoPackageInstaller.select(context, uri)
        }
    }

    ModernPanel(Modifier.fillMaxWidth(), DashboardTone.NEUTRAL, compact = true) {
        Column(modifier = Modifier.animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ModernSectionHeader(
                title = "APK installer",
                subtitle = "Automatic installation",
                icon = Icons.Rounded.Android,
                tone = DashboardTone.INFO,
                status = when {
                    state.pending || state.busy -> null
                    server.starting -> "Shizuku starting"
                    server.stopping -> "Shizuku stopping"
                    server.serviceReady -> "Shizuku ready"
                    else -> "Shizuku offline"
                },
                statusTone = when {
                    state.pending || state.busy || server.starting || server.stopping -> DashboardTone.WARN
                    server.serviceReady -> DashboardTone.GOOD
                    else -> DashboardTone.WARN
                },
                compact = true
            )
            if (state.packageName != null) {
                Text(
                    state.packageName + (if (state.version.isNotBlank()) " · v" + state.version else ""),
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
            if (hostChecked && (state.packageName != null || showDetails)) {
                Text("Android Auto: " + (hostVersion ?: "Not available"),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.carReport?.let { report ->
                Text(report.summary, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!report.sdkSupported) {
                    Text("Requires a newer Android version.", color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.labelSmall)
                }
            }
            InstallerResultSummary(state)
            if (state.busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (state.pending && !state.busy) {
                TextButton(onClick = { AndroidAutoPackageInstaller.cancelPendingInstall(context) },
                    modifier = Modifier.align(Alignment.End).heightIn(min = 48.dp)) {
                    Text("Stop waiting")
                }
            }

            when (primaryAction) {
                DashboardPresentation.InstallerPrimaryAction.CHOOSE -> {
                    Button(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        enabled = actions.chooseEnabled,
                        onClick = {
                            picker.launch(arrayOf("application/vnd.android.package-archive",
                                "application/octet-stream"))
                        }
                    ) {
                        Icon(Icons.Rounded.FileOpen, contentDescription = null,
                            modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(if (state.success) "Choose another APK" else "Choose APK")
                    }
                }
                DashboardPresentation.InstallerPrimaryAction.INSTALL -> {
                    Button(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                        enabled = actions.systemEnabled && sdkSupported,
                        onClick = { activity?.installRecommendedApk() },
                    ) {
                        Icon(Icons.Rounded.InstallMobile, contentDescription = null,
                            modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Install")
                    }
                    Text(if (server.serviceReady && !server.starting && !server.stopping)
                        "Automatic · Shizuku assisted"
                        else "Automatic · Android system installer",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                DashboardPresentation.InstallerPrimaryAction.NONE -> Unit
            }
            if (actions.showMethods) {
                if (actions.chooseEnabled) {
                    Row(modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                            onClick = {
                                AndroidAutoPackageInstaller.cancelSelection(context)
                                showDetails = false
                                showMethods = false
                            }
                        ) { Text("Cancel", maxLines = 1) }
                        if (!state.success) {
                            TextButton(
                                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                                onClick = {
                                    picker.launch(arrayOf("application/vnd.android.package-archive",
                                        "application/octet-stream"))
                                }
                            ) { Text("Change APK") }
                        }
                    }
                    Surface(
                        modifier = Modifier.fillMaxWidth()
                            .clickable { showMethods = !showMethods },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text("Advanced options", modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.labelLarge)
                            Icon(if (showMethods) Icons.Rounded.KeyboardArrowUp
                                else Icons.Rounded.KeyboardArrowDown,
                                contentDescription = if (showMethods) "Hide installation options"
                                    else "Show installation options",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    if (showMethods) {
                        FilledTonalButton(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = actions.shizukuEnabled && sdkSupported,
                            onClick = { activity?.installAssistedApk() }
                        ) { Text("Shizuku assisted") }
                        FilledTonalButton(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = actions.shizukuEnabled && sdkSupported,
                            onClick = { activity?.let(AndroidAutoPackageInstaller::installDirectFromHome) }
                        ) { Text("Shizuku direct", maxLines = 1) }
                        TextButton(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            enabled = actions.systemEnabled && sdkSupported,
                            onClick = { activity?.installApkWithSystem() },
                        ) { Text("Android system installer") }
                        Text("Manual methods are for troubleshooting. Installation does not guarantee Android Auto visibility.",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (hostVersion != null && (showDetails || state.success)) {
                TextButton(onClick = {
                    activity?.let { CarApkInspection.openSettings(it) }
                }, enabled = activity != null && !state.busy && !state.pending,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("Android Auto settings")
                }
            }
            val hasDetails = state.packageName != null || state.installMethod != null ||
                state.initiatingPackage != null || state.installingPackage != null ||
                state.details.isNotBlank()
            if (hasDetails) {
                Surface(
                    modifier = Modifier.fillMaxWidth()
                        .clickable { showDetails = !showDetails },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHighest,
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("Installer details",
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelLarge)
                        Icon(
                            if (showDetails) Icons.Rounded.KeyboardArrowUp
                            else Icons.Rounded.KeyboardArrowDown,
                            contentDescription = if (showDetails) "Hide installer details"
                                else "Show installer details",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                if (showDetails) AndroidAutoInstallerDetails(state)
            }
            if (!server.serviceReady && showMethods) {
                Text("Start Shizuku for assisted or direct installation. The Android system installer does not require it.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * Shows one distinct result chip, separate from Shizuku's connectivity badge.
 * The description stays readable but no longer looks like an unstructured log.
 */
@Composable
private fun InstallerResultSummary(state: AndroidAutoPackageInstaller.State) {
    val result = state.resultStatus
    if (result == AndroidAutoPackageInstaller.ResultStatus.IDLE) {
        Text(
            state.message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    val (label, icon, background, foreground) = when (result) {
        AndroidAutoPackageInstaller.ResultStatus.INSTALLING ->
            ResultBadgeStyle("Installing", Icons.Rounded.HourglassTop,
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer)
        AndroidAutoPackageInstaller.ResultStatus.INSTALLED ->
            ResultBadgeStyle("Installed", Icons.Rounded.CheckCircle,
                MaterialTheme.colorScheme.primaryContainer,
                MaterialTheme.colorScheme.onPrimaryContainer)
        AndroidAutoPackageInstaller.ResultStatus.FAILED ->
            ResultBadgeStyle("Installation failed", Icons.Rounded.ErrorOutline,
                MaterialTheme.colorScheme.errorContainer,
                MaterialTheme.colorScheme.onErrorContainer)
        AndroidAutoPackageInstaller.ResultStatus.CANCELLED ->
            ResultBadgeStyle("Cancelled", Icons.Rounded.Info,
                MaterialTheme.colorScheme.surfaceContainerHighest,
                MaterialTheme.colorScheme.onSurface)
        AndroidAutoPackageInstaller.ResultStatus.NOT_VERIFIED ->
            ResultBadgeStyle("Needs verification", Icons.Rounded.Info,
                MaterialTheme.colorScheme.tertiaryContainer,
                MaterialTheme.colorScheme.onTertiaryContainer)
        AndroidAutoPackageInstaller.ResultStatus.IDLE -> error("Handled above")
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Surface(color = background, shape = MaterialTheme.shapes.extraLarge) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(icon, contentDescription = null, tint = foreground,
                    modifier = Modifier.size(17.dp))
                Text(label, style = MaterialTheme.typography.labelMedium,
                    color = foreground)
            }
        }
        Text(state.message, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private data class ResultBadgeStyle(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val background: androidx.compose.ui.graphics.Color,
    val foreground: androidx.compose.ui.graphics.Color,
)

@Composable
private fun AndroidAutoInstallerDetails(state: AndroidAutoPackageInstaller.State) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            state.packageName?.let { InstallerDetailRow("Package", it) }
            if (state.version.isNotBlank()) InstallerDetailRow("Version", "v" + state.version)
            state.carReport?.let { report ->
                InstallerDetailRow("Car support", report.summary)
                InstallerDetailRow("Android Auto", report.hostVersion ?: "Not available")
                report.minSdk?.let { InstallerDetailRow("Min API", it.toString()) }
                report.targetSdk?.let { InstallerDetailRow("Target API", it.toString()) }
                InstallerDetailRow("Signing", if (report.signed) "Certificate present" else "Not verified")
                Text("Declared capabilities are not proof of approval. Check Customize launcher while parked.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            state.installMethod?.let {
                InstallerDetailRow("Method",
                    when (it) {
                        "DIRECT_ADB" -> "Shizuku · direct shell"
                        "SHELL" -> "Shizuku · system installer"
                        else -> "System installer"
                    })
            }
            if (state.attributionStatus.isNotBlank()) {
                Text(state.attributionStatus, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (state.priorSource.isNotBlank()) {
                Text("Before installation", style = MaterialTheme.typography.labelLarge)
                SelectionContainer {
                    Text(state.priorSource, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            state.installerComponent?.let { InstallerDetailRow("Installer activity", it) }
            if (state.installMethod != null) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                Text("Installation readback", style = MaterialTheme.typography.labelLarge)
                InstallerDetailRow("Initiator", state.initiatingPackage ?: "Not recorded")
                InstallerDetailRow("Installer", state.installingPackage ?: "Not recorded")
                state.packageSource?.let { InstallerDetailRow("Package source", it) }
                state.requestedInstaller?.let { InstallerDetailRow("Requested installer", it) }
            }
            if (state.details.isNotBlank()) {
                SelectionContainer {
                    Text(state.details, style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            // Neutral note is visually separate from the read-back metadata.
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Row(
                    modifier = Modifier.padding(9.dp),
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Icon(Icons.Rounded.Info, contentDescription = null,
                        modifier = Modifier.size(17.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(
                        if (state.installMethod == "DIRECT_ADB")
                            "Direct Shizuku installs do not claim Google Play attribution. The chosen installer of record may differ from the actual initiator."
                        else "Google Play attribution does not guarantee this app will appear in Android Auto.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

@Composable
private fun InstallerDetailRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(label, modifier = Modifier.width(68.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer(modifier = Modifier.weight(1f)) {
            Text(value,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface)
        }
    }
}
