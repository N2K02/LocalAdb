package dev.n2k02.localadb

import android.content.ClipData
import android.content.Intent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.app.NotificationManager
import android.Manifest
import android.annotation.SuppressLint
import android.os.Build
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.InstallMobile
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Terminal
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.OutlinedButton
import androidx.compose.foundation.Image
import androidx.compose.foundation.BorderStroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import androidx.compose.material3.Surface
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogWindowProvider
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import dev.n2k02.theme.N2K02Theme

/** User-initiated APK entry point. Uses the same theme and Material 3 as LocalADB. */
class ApkInstallActivity : ComponentActivity() {
    private lateinit var model: ApkInstallViewModel
    private val closing = mutableStateOf(false)
    private var pickerPending by mutableStateOf(false)
    private val apkPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        pickerPending = false
        if (uri != null && !closing.value) model.selectAgain(uri)
    }

    private fun chooseApkAgain() {
        if (pickerPending || closing.value) return
        pickerPending = true
        try {
            // Some Downloads providers label APKs as generic binary or ZIP. The
            // actual staged archive is validated; MIME alone is not trusted.
            apkPicker.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream", "application/zip"))
        } catch (_: Exception) {
            pickerPending = false
            model.pickerUnavailable()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("apk_picker_pending", pickerPending)
        super.onSaveInstanceState(outState)
    }

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { model.installWithAdb() }

    private val installResultReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getStringExtra(ApkInstallForegroundService.EXTRA_SESSION) != model.session) return
            if (intent.action == ApkInstallForegroundService.ACTION_STAGE) {
                model.appendInstallStage(intent.getStringExtra(ApkInstallForegroundService.EXTRA_STAGE).orEmpty())
                return
            }
            model.restoreDirectInstallResult()
        }
    }

    // Android 12 and below use the legacy overload; Android 13+ specifies NOT_EXPORTED.
    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onStart() {
        super.onStart()
        val filter = IntentFilter().apply {
            addAction(ApkInstallForegroundService.ACTION_RESULT)
            addAction(ApkInstallForegroundService.ACTION_STAGE)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(installResultReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(installResultReceiver, filter, NativeShizukuManager.MANAGER_PERMISSION, null)
        }
        model.restoreDirectInstallResult()
    }

    override fun onStop() {
        unregisterReceiver(installResultReceiver)
        super.onStop()
    }

    private fun notificationProblem(): String? {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return "Android notification permission is off. Installation can continue, but alerts may be hidden."
        val manager = getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return "LocalADB notifications are disabled in Android settings."
        if (manager.getNotificationChannel("apk_install_status")?.importance ==
            NotificationManager.IMPORTANCE_NONE
        ) return "The APK installations notification channel is disabled."
        return null
    }

    private fun openAppNotificationSettings() {
        startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
    }

    private fun beginAdbInstall() {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            model.installWithAdb()
        }
    }

    private val standardInstaller = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        model.complete(result.resultCode == RESULT_OK, result.resultCode == RESULT_CANCELED)
    }

    private val unknownSources = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (packageManager.canRequestPackageInstalls()) openStandardInstaller()
        else model.resetReady("Unknown-app installation permission was not granted")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        model = ViewModelProvider(this)[ApkInstallViewModel::class.java]
        pickerPending = savedInstanceState?.getBoolean("apk_picker_pending") == true
        val uri = when (intent?.action) {
            Intent.ACTION_VIEW -> intent.data
            Intent.ACTION_SEND -> {
                val shared = runCatching {
                    if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
                    else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri
                    }
                }.getOrNull()
                shared ?: intent.clipData?.takeIf { it.itemCount == 1 }?.getItemAt(0)?.uri
            }
            else -> null
        }
        // On process recreation while Files is open, do not race the original
        // inaccessible URI against the new user-selected result.
        model.start(if (pickerPending) null else uri)
        setContent {
            N2K02Theme {
                val state by model.state.collectAsState()
                InstallerDialog(state)
            }
        }
    }

    @Composable
    private fun InstallerDialog(state: ApkInstallUiState) {
        val working = state.phase == ApkInstallUiState.Phase.STAGING
        val ready = state.phase == ApkInstallUiState.Phase.READY
        val close = { closeInstaller() }
        val shizuku by NativeShizukuManager.state.collectAsState()
        var showMore by rememberSaveable(state.phase.name) { mutableStateOf(false) }
        // Remove both the dialog dim layer and any dim inherited from its window.
        Dialog(
            onDismissRequest = {
                if (showMore) {
                    showMore = false
                    appLog.append("APK popup: Back collapsed details")
                    Log.i("LocalAdbApkInstall", "Popup Back collapsed details")
                } else if (!working && !closing.value) {
                    appLog.append("APK popup: Back dismissed installer")
                    Log.i("LocalAdbApkInstall", "Popup Back dismissed installer")
                    close()
                }
            },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                dismissOnBackPress = true,
                dismissOnClickOutside = false
            )
        ) {
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            SideEffect {
                window?.setDimAmount(0f)
                window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            }
            Surface(
                modifier = Modifier
                    .widthIn(max = 460.dp)
                    .fillMaxWidth(0.92f)
                    .wrapContentHeight(),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                shape = MaterialTheme.shapes.extraLarge,
                border = BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.75f)),
                tonalElevation = 6.dp
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 16.dp)
                        .heightIn(max = 680.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Surface(color = MaterialTheme.colorScheme.primaryContainer,
                            shape = MaterialTheme.shapes.large) {
                            Icon(Icons.Rounded.InstallMobile, contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(10.dp).size(24.dp))
                        }
                        Text("APK Installer", modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold)
                        Row(verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Image(painterResource(R.drawable.ic_localadb), contentDescription = null,
                                modifier = Modifier.size(18.dp))
                            Text("LocalADB", style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    // Keep actions visible while long app names, details or logs scroll.
                    Column(modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                        .verticalScroll(rememberScrollState()),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (working) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp))
                                Text("Processing APK", style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                        if (state.packageName.isNotBlank() && state.phase != ApkInstallUiState.Phase.RESULT) {
                            val apkIcon = remember(state.packageName, model.session) {
                                runCatching {
                                    val archive = ApkInstallProvider.file(this@ApkInstallActivity, model.session)
                                    val parsed = packageManager.getPackageArchiveInfo(archive.absolutePath, 0)
                                    parsed?.applicationInfo?.let { info ->
                                        info.sourceDir = archive.absolutePath
                                        info.publicSourceDir = archive.absolutePath
                                        packageManager.getApplicationIcon(info).toBitmap(64, 64).asImageBitmap()
                                    }
                                }.getOrNull()
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Surface(shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                                    if (apkIcon != null) {
                                        Image(bitmap = apkIcon, contentDescription = "Application icon",
                                            modifier = Modifier.size(56.dp))
                                    } else {
                                        Icon(Icons.Rounded.InstallMobile,
                                            contentDescription = "Application icon unavailable",
                                            modifier = Modifier.padding(12.dp).size(32.dp))
                                    }
                                }
                                Column(modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                    Text(state.name.ifBlank { state.packageName },
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(state.packageName, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Text(when {
                                        state.installedVersionUnknown -> "Current version unavailable"
                                        state.installedVersionCode == null -> "New installation"
                                        state.targetVersionCode == null -> "Version comparison unavailable"
                                        state.targetVersionCode > state.installedVersionCode -> "Update"
                                        state.targetVersionCode < state.installedVersionCode -> "Downgrade"
                                        else -> "Reinstall / same version code"
                                    }, style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Surface(modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("Installed: ", style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(when {
                                            state.installedVersionUnknown -> "Unavailable"
                                            state.installedVersionCode == null -> "Not installed"
                                            !state.installedVersion.isNullOrBlank() -> state.installedVersion
                                            else -> "Code ${state.installedVersionCode}"
                                        }, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Text("→", color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("APK: ", style = MaterialTheme.typography.labelMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        Text(state.version.ifBlank {
                                            state.targetVersionCode?.let { "Code $it" } ?: "Unknown"
                                        }, style = MaterialTheme.typography.bodyMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            }
                        }
                        if (ready) {
                            Row(modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Icon(if (shizuku.serviceReady) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                    contentDescription = null, modifier = Modifier.size(20.dp),
                                    tint = if (shizuku.serviceReady) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.error)
                                Text(if (shizuku.serviceReady) "Shizuku ready" else "Shizuku not ready",
                                    modifier = Modifier.weight(1f),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = if (shizuku.serviceReady) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.error)
                                Text("${"%.1f".format(state.size / 1048576.0)} MB",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (state.installedVersionCode != null) {
                                Text("App data is retained on compatible updates.",
                                    modifier = Modifier.fillMaxWidth(),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        if (state.phase == ApkInstallUiState.Phase.RESULT) {
                            val success = state.outcome == ApkInstallUiState.Outcome.SUCCESS
                            val resultTitle = when (state.outcome) {
                                ApkInstallUiState.Outcome.SUCCESS -> "Successfully installed"
                                ApkInstallUiState.Outcome.CANCELLED -> "Installation cancelled"
                                ApkInstallUiState.Outcome.UNVERIFIED -> "Installation not verified"
                                else -> "Installation failed"
                            }
                            Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Surface(shape = MaterialTheme.shapes.extraLarge,
                                    color = if (success) MaterialTheme.colorScheme.primaryContainer
                                        else MaterialTheme.colorScheme.errorContainer) {
                                    Icon(if (success) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                        contentDescription = null,
                                        modifier = Modifier.padding(14.dp).size(36.dp),
                                        tint = if (success) MaterialTheme.colorScheme.onPrimaryContainer
                                            else MaterialTheme.colorScheme.onErrorContainer)
                                }
                                Text(resultTitle, style = MaterialTheme.typography.titleLarge,
                                    textAlign = TextAlign.Center, fontWeight = FontWeight.SemiBold)
                                Text(state.name.ifBlank { state.packageName },
                                    style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                                if (success) {
                                    Text(if (state.version.isBlank()) "Installation verified"
                                        else "Verified · ${state.version}",
                                        color = MaterialTheme.colorScheme.primary,
                                        style = MaterialTheme.typography.bodyMedium)
                                    Text("Done closes the installer without opening the app.",
                                        style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.Center,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else if (state.message.isNotBlank()) {
                                    Text(state.message, style = MaterialTheme.typography.bodyMedium,
                                        textAlign = TextAlign.Center)
                                }
                            }
                        }
                        if (state.phase == ApkInstallUiState.Phase.INSTALLING) {
                            notificationProblem()?.let { problem ->
                                Text(problem, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error)
                                TextButton(onClick = ::openAppNotificationSettings) {
                                    Text("Notification settings")
                                }
                            }
                        }
                        if (state.phase == ApkInstallUiState.Phase.PERMISSION) {
                            Text("Allow LocalADB to install apps from this source in Android settings.",
                                style = MaterialTheme.typography.bodyMedium)
                        }
                        if (state.phase == ApkInstallUiState.Phase.INSTALLING) {
                            val transferPercent = ApkInstallPopupPolicy.transferPercent(state.activitySteps)
                            val finalizing = ApkInstallPopupPolicy.isFinalizing(state.activitySteps.lastOrNull())
                            val stageLabel = ApkInstallPopupPolicy.stageLabel(state.activitySteps.lastOrNull())
                            Column(modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Row(modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (finalizing) "Finalizing package installation" else stageLabel,
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleMedium)
                                    if (transferPercent != null && !finalizing) {
                                        Text("$transferPercent%", color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                if (transferPercent != null && !finalizing) {
                                    LinearProgressIndicator(
                                        progress = { transferPercent.coerceIn(0, 100) / 100f },
                                        modifier = Modifier.fillMaxWidth())
                                    Text("APK transfer · package commit is separate",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                } else {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                }
                                if (finalizing) {
                                    Text(stageLabel, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                        if (ready || state.phase == ApkInstallUiState.Phase.INSTALLING ||
                            state.phase == ApkInstallUiState.Phase.RESULT) {
                            TextButton(onClick = {
                                showMore = !showMore
                                appLog.append("APK popup: details " + if (showMore) "expanded" else "collapsed")
                            }, modifier = Modifier.fillMaxWidth()) {
                                Icon(if (showMore) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = null, modifier = Modifier.size(18.dp))
                                Text(if (showMore) "Show less" else if (ready) "APK details · Show more" else "Installation details · Show more")
                            }
                        }
                        if (ready && showMore) {
                            Surface(modifier = Modifier.fillMaxWidth(),
                                shape = MaterialTheme.shapes.large,
                                color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                                Column(modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text("Package: ${state.packageName}", style = MaterialTheme.typography.bodySmall)
                                    state.installedVersionCode?.let { Text("Installed version code: $it",
                                        style = MaterialTheme.typography.bodySmall) }
                                    state.targetVersionCode?.let { Text("APK version code: $it",
                                        style = MaterialTheme.typography.bodySmall) }
                                }
                            }
                        }
                        if ((state.phase == ApkInstallUiState.Phase.INSTALLING && showMore) ||
                            (state.phase == ApkInstallUiState.Phase.RESULT && showMore)) {
                            Surface(modifier = Modifier.fillMaxWidth(),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                shape = MaterialTheme.shapes.large) {
                                Column(modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Live activity", style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold)
                                    val logScrollState = rememberScrollState()
                                    LaunchedEffect(state.activitySteps.lastOrNull()) {
                                        logScrollState.animateScrollTo(logScrollState.maxValue)
                                    }
                                    Column(modifier = Modifier.fillMaxWidth()
                                        .heightIn(max = 240.dp).verticalScroll(logScrollState),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        state.activitySteps.forEach { step ->
                                            val detail = step.substringAfter("  ", step)
                                            val timestamp = step.substringBefore("  ", "")
                                            val failed = detail.contains("failed", ignoreCase = true) ||
                                                detail.contains("cancelled", ignoreCase = true) ||
                                                detail.contains("not verified", ignoreCase = true)
                                            val succeeded = !failed && (detail.endsWith("completed") ||
                                                detail.contains("verified", ignoreCase = true) ||
                                                detail.contains("returned: Success"))
                                            Row(modifier = Modifier.fillMaxWidth(),
                                                verticalAlignment = Alignment.Top,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                Icon(when {
                                                    failed -> Icons.Rounded.ErrorOutline
                                                    succeeded -> Icons.Rounded.CheckCircle
                                                    detail.contains("starting") || detail.contains("transferring") ->
                                                        Icons.Rounded.HourglassTop
                                                    else -> Icons.Rounded.Terminal
                                                }, contentDescription = null,
                                                    tint = when {
                                                        failed -> MaterialTheme.colorScheme.error
                                                        succeeded -> MaterialTheme.colorScheme.primary
                                                        else -> MaterialTheme.colorScheme.onSurfaceVariant
                                                    }, modifier = Modifier.size(18.dp))
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(detail, style = MaterialTheme.typography.bodySmall)
                                                    if (timestamp.isNotBlank()) {
                                                        Text(timestamp, style = MaterialTheme.typography.labelSmall,
                                                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (state.message.isNotBlank() &&
                            (state.phase == ApkInstallUiState.Phase.ERROR ||
                             state.phase == ApkInstallUiState.Phase.READY)) {
                            if (state.isError || state.phase == ApkInstallUiState.Phase.ERROR) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = MaterialTheme.shapes.large,
                                    color = MaterialTheme.colorScheme.errorContainer
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.Top,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(Icons.Rounded.ErrorOutline,
                                            contentDescription = "Installation error",
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(20.dp))
                                        Text(state.message,
                                            modifier = Modifier.weight(1f),
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            } else {
                                Text(state.message,
                                    modifier = Modifier.fillMaxWidth(),
                                    style = MaterialTheme.typography.bodyMedium)
                            }
                        }
                    }
                    if (!working) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                    // Footer is outside the scrolling content.
                    when (state.phase) {
                        ApkInstallUiState.Phase.READY -> {
                            Button(onClick = ::beginAdbInstall, enabled = !closing.value && shizuku.serviceReady,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                shape = MaterialTheme.shapes.extraLarge) {
                                Text("Install with Shizuku")
                            }
                            Row(modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                OutlinedButton(onClick = ::openStandardInstaller,
                                    enabled = !closing.value, modifier = Modifier.weight(1f)) {
                                    Text("Native install")
                                }
                                TextButton(onClick = close, enabled = !closing.value,
                                    modifier = Modifier.weight(1f)) { Text("Cancel") }
                            }
                        }
                        ApkInstallUiState.Phase.PERMISSION -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End
                            ) {
                                TextButton(onClick = {
                                    model.resetReady("Start Shizuku or use Native install.")
                                }) { Text("Back") }
                                Button(onClick = ::requestUnknownSources) { Text("Settings") }
                            }
                        }
                        ApkInstallUiState.Phase.ERROR -> {
                            FilledTonalButton(onClick = ::chooseApkAgain, enabled = !closing.value && !pickerPending,
                                modifier = Modifier.fillMaxWidth()) {
                                Text("Choose APK from Files")
                            }
                            TextButton(onClick = close, enabled = !closing.value, modifier = Modifier.fillMaxWidth()) {
                                Text("Close")
                            }
                        }
                        ApkInstallUiState.Phase.RESULT -> {
                            // Dismissal is the primary action. No result observer launches an app.
                            Button(onClick = close, enabled = !closing.value,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                shape = MaterialTheme.shapes.extraLarge) {
                                if (closing.value) {
                                    CircularProgressIndicator(modifier = Modifier.size(16.dp),
                                        strokeWidth = 2.dp)
                                    Text("Closing…", modifier = Modifier.padding(start = 8.dp))
                                } else Text(if (state.outcome == ApkInstallUiState.Outcome.SUCCESS)
                                    "Done" else "Close")
                            }
                            if (ApkInstallPopupPolicy.canOpenInstalledApp(
                                    state.outcome == ApkInstallUiState.Outcome.SUCCESS,
                                    state.packageName, packageName)) {
                                val launch = remember(state.packageName) {
                                    packageManager.getLaunchIntentForPackage(state.packageName)
                                }
                                if (launch != null) {
                                    TextButton(onClick = {
                                        if (!closing.value) {
                                            try {
                                                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                                startActivity(launch)
                                                closeInstaller()
                                            } catch (failure: Exception) {
                                                appLog.append("APK installer: launch failed: " +
                                                    failure.javaClass.simpleName)
                                            }
                                        }
                                    }, enabled = !closing.value, modifier = Modifier.fillMaxWidth()) {
                                        Text("Open app")
                                    }
                                }
                            }
                        }
                        ApkInstallUiState.Phase.INSTALLING ->
                            FilledTonalButton(
                                onClick = close,
                                enabled = !closing.value,
                                modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp),
                                shape = MaterialTheme.shapes.extraLarge
                            ) {
                                Icon(Icons.Rounded.Close, contentDescription = null,
                                    modifier = Modifier.size(18.dp))
                                Text(
                                    if (closing.value) "Closing…" else "Close · continue in background",
                                    modifier = Modifier.padding(start = 8.dp),
                                    style = MaterialTheme.typography.labelLarge
                                )
                            }
                        else -> Unit
                    }
                }
            }
        }
    }

    /** Dismiss only the standalone installer; never navigate to LocalADB's main activity. */
    private fun closeInstaller() {
        if (closing.value) return
        closing.value = true
        appLog.append("APK popup: closing requested")
        Log.i("LocalAdbApkInstall", "Popup close requested")
        lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) { model.abandon() }
            } catch (failure: Exception) {
                appLog.append("APK installer close: cleanup failed: ${failure.javaClass.simpleName}")
            } finally {
                appLog.append("APK popup: close finished")
                Log.i("LocalAdbApkInstall", "Popup close finishing")
                if (isTaskRoot) finishAndRemoveTask() else finish()
            }
        }
    }

    private fun requestUnknownSources() {
        try {
            unknownSources.launch(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:$packageName")))
        } catch (failure: Exception) {
            reportFailure("Cannot open installation permissions: ${failure.message}")
        }
    }

    private fun installerIntent(): Intent {
        val uri = model.stagedUri()
        return Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            clipData = ClipData.newUri(contentResolver, "APK", uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }
    }

    private fun openStandardInstaller() {
        if (model.state.value.phase !in listOf(
                ApkInstallUiState.Phase.READY, ApkInstallUiState.Phase.PERMISSION)) return
        if (!packageManager.canRequestPackageInstalls()) {
            model.permissionRequired()
            requestUnknownSources()
            return
        }
        try {
            val intent = installerIntent()
            if (intent.resolveActivity(packageManager) == null)
                error("No Android package installer is available")
            model.installing(native = true)
            standardInstaller.launch(intent)
            appLog.append("APK installer: native confirmation launched")
        } catch (failure: Exception) {
            reportFailure("System installer unavailable: ${failure.message}")
        }
    }

    private fun reportFailure(message: String) {
        Log.w("LocalAdbApkInstall", message)
        appLog.append("APK installer: ${message.take(180)}")
        model.resetReady(message, error = true)
    }
}
