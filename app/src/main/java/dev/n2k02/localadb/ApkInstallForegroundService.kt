package dev.n2k02.localadb

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.Manifest
import android.content.pm.PackageManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Owns an explicitly user-started ADB APK install even after the installer dialog closes.
 * The progress is intentionally indeterminate: package-manager commit provides no overall percent.
 */
class ApkInstallForegroundService : Service() {
    companion object {
        const val ACTION_INSTALL = "dev.n2k02.localadb.action.INSTALL_APK"
        const val ACTION_STAGE = "dev.n2k02.localadb.action.INSTALL_STAGE"
        const val EXTRA_STAGE = "stage"
        const val ACTION_RESULT = "dev.n2k02.localadb.action.INSTALL_RESULT"
        const val EXTRA_SESSION = "session"
        const val EXTRA_PACKAGE = "installed_package"
        const val EXTRA_NAME = "display_name"
        const val EXTRA_TARGET_VERSION = "target_version"
        const val EXTRA_BASELINE_UNKNOWN = "baseline_unknown"
        const val EXTRA_OLD_VERSION = "prior_version"
        const val EXTRA_OLD_UPDATE = "prior_update"
        const val EXTRA_SUCCESS = "success"
        const val EXTRA_MESSAGE = "message"
        const val EXTRA_INSTALLER = "installer"
        private const val CHANNEL = "apk_install_status"
        private const val ACTIVE_ID = 21030
        private const val RESULT_ID = 21031
        private val busy = AtomicBoolean(false)
        @Volatile private var activeSession: String? = null
        internal fun isActiveSession(session: String): Boolean = activeSession == session
        internal data class Completed(val success: Boolean, val message: String)
        private val results = LinkedHashMap<String, Completed>()
        @Synchronized internal fun takeResult(session: String): Completed? = results.remove(session)
        @Synchronized private fun rememberResult(session: String, value: Completed) {
            results[session] = value
            while (results.size > 32) results.remove(results.keys.first())
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val notifications by lazy { getSystemService(NotificationManager::class.java) }
    @Volatile private var activeInstallLabel: String = "APK"
    private val progress = InstallNotificationGate()
    private var ownedSession: String? = null
    private val timeline = ArrayList<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "APK installations", NotificationManager.IMPORTANCE_DEFAULT)
        )
        appLog.append("APK notification: " + notificationAvailability())
    }

    /** Explain why an OS notification can be absent even if a foreground install runs. */
    private fun notificationAvailability(): String {
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return "permission denied"
        if (!notifications.areNotificationsEnabled()) return "app notifications disabled"
        val channel = notifications.getNotificationChannel(CHANNEL)
        if (channel?.importance == NotificationManager.IMPORTANCE_NONE) return "APK channel blocked"
        return "enabled"
    }

    private fun reportStage(session: String, stage: String) = progress.stage(session) {
        if (timeline.size < 80) timeline.add(stage.take(160))
        appLog.append("APK installer stage: $stage")
        sendBroadcast(Intent(ACTION_STAGE).setPackage(packageName)
            .putExtra(EXTRA_SESSION, session).putExtra(EXTRA_STAGE, stage))
        // Updating ACTIVE_ID keeps the existing foreground notification live even
        // when the installer dialog is gone. Never invent a transfer percentage.
        runCatching {
            notifications.notify(ACTIVE_ID, notification(
                "Installing $activeInstallLabel", stage, true
            ))
        }.onFailure {
            Log.w("LocalAdbApkInstall", "Stage notification unavailable", it)
        }
    }

    private fun notification(title: String, message: String, ongoing: Boolean): Notification {
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_localadb_notification)
            .setContentTitle(title)
            .setContentText(message.take(120))
            .setStyle(Notification.BigTextStyle().bigText(message.take(400)))
            .setOnlyAlertOnce(ongoing)
            .setOngoing(ongoing)
            .setAutoCancel(!ongoing)
            .setProgress(if (ongoing) 0 else 0, 0, ongoing)
            .build()
    }

    private fun publishResult(session: String, success: Boolean, message: String) {
        rememberResult(session, Completed(success, message))
        sendBroadcast(Intent(ACTION_RESULT).setPackage(packageName)
            .putExtra(EXTRA_SESSION, session).putExtra(EXTRA_SUCCESS, success)
            .putExtra(EXTRA_MESSAGE, message))
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action != ACTION_INSTALL) {
            if (!busy.get()) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        val session = intent.getStringExtra(EXTRA_SESSION).orEmpty()
        val pkg = intent.getStringExtra(EXTRA_PACKAGE).orEmpty()
        val label = intent.getStringExtra(EXTRA_NAME).orEmpty().ifBlank { pkg }
        if (!ApkInstallPolicy.validSession(session) || pkg.isBlank()) {
            if (!busy.get()) stopSelfResult(startId)
            return START_NOT_STICKY
        }
        if (!busy.compareAndSet(false, true)) {
            if (activeSession == session) return START_NOT_STICKY
            val message = "Another APK installation is already running. Open the APK again after it finishes."
            ApkInstallProvider.cleanup(applicationContext, session)
            publishResult(session, false, message)
            return START_NOT_STICKY
        }
        activeSession = session
        ownedSession = session
        activeInstallLabel = label
        timeline.clear()
        progress.begin(session)
        // startForeground is called immediately, before any potentially blocking APK operations.
        appLog.append("APK notification: foreground start; " + notificationAvailability())
        try {
            notifications.cancel(RESULT_ID)
            startForeground(ACTIVE_ID, notification("Installing $label", "Installing via Shizuku…", true))
        } catch (failure: Exception) {
            closeProgress(session)
            activeSession = null
            ownedSession = null
            busy.set(false)
            runCatching { ApkInstallProvider.cleanup(applicationContext, session) }
            InstallHistory.begin(applicationContext, session, pkg, label, "Shizuku", intent.getStringExtra("apk_filename").orEmpty(),
                intent.getStringExtra("prior_name").orEmpty(), intent.getLongExtra(EXTRA_OLD_VERSION, -1L).takeIf { it >= 0 },
                intent.getStringExtra("target_name").orEmpty(), intent.getLongExtra(EXTRA_TARGET_VERSION, -1L).takeIf { it >= 0 })
            val message = "Installation could not start: ${failure.javaClass.simpleName}"
            InstallHistory.finish(applicationContext, session, "Failed", message)
            publishResult(session, false, message)
            stopSelf()
            return START_NOT_STICKY
        }
        val targetVersion = intent.getLongExtra(EXTRA_TARGET_VERSION, -1L).takeIf { it >= 0 }
        val baselineUnknown = intent.getBooleanExtra(EXTRA_BASELINE_UNKNOWN, false)
        val priorVersion = if (intent.hasExtra(EXTRA_OLD_VERSION))
            intent.getLongExtra(EXTRA_OLD_VERSION, -1L) else null
        val priorUpdate = if (intent.hasExtra(EXTRA_OLD_UPDATE))
            intent.getLongExtra(EXTRA_OLD_UPDATE, -1L) else null
        InstallHistory.begin(applicationContext, session, pkg, label, "Shizuku",
            intent.getStringExtra("apk_filename").orEmpty(), intent.getStringExtra("prior_name").orEmpty(),
            priorVersion, intent.getStringExtra("target_name").orEmpty(), targetVersion)
        scope.launch {
            var ok = false
            var status = "Failed"
            var message = ""
            var installer: String? = null
            try {
                installer = withContext(Dispatchers.IO) { DirectInstallAttribution.requestedInstaller(applicationContext) }
                val result = withContext(Dispatchers.IO) {
                    val file = ApkInstallProvider.file(applicationContext, session)
                    reportStage(session, "Validating APK compatibility and signature")
                    AndroidAutoPackageInstaller.validateInstallCompatibility(applicationContext, file)
                    reportStage(session, "Connecting to Shizuku shell installer")
                    AndroidAutoPackageInstaller.installDirect(applicationContext, file) { step ->
                        reportStage(session, step)
                    }
                }
                reportStage(session, "Shizuku shell installer returned: $result")
                check(result == "Success") { "Package manager: $result" }
                reportStage(session, "Verifying installed package version")
                val installed = withContext(Dispatchers.IO) {
                    val current = packageManager.getPackageInfo(pkg, 0)
                    val code = if (Build.VERSION.SDK_INT >= 28) current.longVersionCode else {
                        @Suppress("DEPRECATION")
                        current.versionCode.toLong()
                    }
                    !baselineUnknown && ApkInstallPolicy.verifiedTarget(
                        priorVersion, priorUpdate, code, current.lastUpdateTime, targetVersion
                    )
                }
                ok = installed
                status = if (installed) "Installed" else "Not verified"
                message = if (installed) "$label installed successfully"
                    else "Shizuku shell installer reported success but installation could not be verified"
            } catch (cancelled: CancellationException) {
                status = "Interrupted"
                message = "Installation interrupted; check the installed version before retrying."
                throw cancelled
            } catch (failure: Exception) {
                message = "Installation failed: ${failure.message ?: failure.javaClass.simpleName}"
                Log.w("LocalAdbApkInstall", "Background install failed", failure)
            } finally {
                // Fence late Binder callbacks before removing the foreground notification.
                closeProgress(session)
                try {
                val details = if (ok) runCatching { DirectInstallAttribution.sourceDetails(
                    installer, DirectInstallAttribution.readBack(applicationContext, pkg)
                ) }.getOrDefault("") else ""
                val completedMessage = if (details.isBlank()) message else "$message\n$details"
                appLog.append("APK installer: ${completedMessage.take(300)}")
                runCatching {
                    applicationContext.revokeUriPermission(
                        ApkInstallProvider.uri(applicationContext, session),
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                }
                runCatching { ApkInstallProvider.cleanup(applicationContext, session) }
                InstallHistory.finish(applicationContext, session, status, completedMessage, timeline.toList())
                // Explicit, package-scoped broadcast for an installer screen still in view.
                publishResult(session, ok, completedMessage)
                appLog.append("APK notification: completion; " + notificationAvailability())
                runCatching { notifications.notify(
                    RESULT_ID, notification(
                        if (ok) "APK installed" else "APK installation failed",
                        message, false
                    )
                ) }.onFailure { Log.w("LocalAdbApkInstall", "Result notification unavailable", it) }
                } finally {
                    activeSession = null
                    ownedSession = null
                    busy.set(false)
                    stopSelf()
                }
            }
        }
        return START_NOT_STICKY
    }

    private fun closeProgress(session: String) {
        progress.finish(session) {
            runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
            runCatching { notifications.cancel(ACTIVE_ID) }
        }
    }

    override fun onDestroy() {
        ownedSession?.let(::closeProgress)
        scope.cancel()
        // The active coroutine releases the busy flag after its cleanup finishes.
        super.onDestroy()
    }
}
