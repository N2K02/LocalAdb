package dev.n2k02.localadb

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.provider.Settings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import rikka.shizuku.Shizuku
import java.io.FileOutputStream
import java.util.UUID
import dev.n2k02.localadb.AndroidAutoInstallPolicy.LaunchResult
import dev.n2k02.localadb.AndroidAutoInstallPolicy.LaunchStatus

/**
 * Installs a user-selected APK through Android's system installer, with Google Play
 * installing-package attribution. No root, no direct "pm install" and no silent install.
 * A successful metadata read-back does NOT guarantee Android Auto compatibility.
 */
internal object AndroidAutoPackageInstaller {
    enum class ResultStatus { IDLE, INSTALLING, INSTALLED, FAILED, NOT_VERIFIED, CANCELLED }

    data class State(
        val packageName: String? = null,
        val version: String = "",
        val sizeBytes: Long = 0L,
        val selectionAvailable: Boolean = false,
        val busy: Boolean = false,
        val pending: Boolean = false,
        val success: Boolean = false,
        val resultStatus: ResultStatus = ResultStatus.IDLE,
        val message: String = "Select a compatible Android Auto APK to install.",
        // Structured read-back is independent of the free-form error message.
        val initiatingPackage: String? = null,
        val installingPackage: String? = null,
        val requestedInstaller: String? = null,
        val attributionStatus: String = "",
        val priorSource: String = "",
        val carReport: CarApkInspection.Report? = null,
        val packageSource: String? = null,
        val installMethod: String? = null,
        val installerComponent: String? = null,
        val details: String = "",
    )
    val state = MutableStateFlow(State())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var task: Job? = null
    private var archive: PackageInfo? = null
    private var selectedFilename = ""
    private var pausedDuringInstall = false
    private var verification: Job? = null
    private var expiry: Job? = null
    private var attempt: InstallAttempt? = null
    private data class PendingApproval(val selected: PackageInfo,
        val path: AndroidAutoInstallPolicy.Path, val automatic: Boolean)
    // One-shot in-memory continuation, tied to the selected APK.
    // No background or unrelated settings change can start an installation.
    private var awaitingInstallApproval: PendingApproval? = null

    private data class InstallAttempt(
        val path: AndroidAutoInstallPolicy.Path,
        val packageName: String,
        val version: Long,
        val previousUpdate: Long,
        val id: String,
        val verifiedInstallerPackages: Set<String>,
        val signers: Set<String>,
        val expiresAt: Long,
    )

    @Suppress("DEPRECATION")
    private fun versionCode(info: PackageInfo?): Long? = info?.let {
        if (Build.VERSION.SDK_INT >= 28) it.longVersionCode else it.versionCode.toLong()
    }

    private fun packageInfo(context: Context, name: String): PackageInfo? = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(
            name, signingFlags()
        )
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    @Suppress("DEPRECATION")
    private fun signingFlags(): Int = if (Build.VERSION.SDK_INT >= 28)
        PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo?): Set<String> =
        (if (Build.VERSION.SDK_INT >= 28) info?.signingInfo?.apkContentsSigners
            else info?.signatures).orEmpty().map { it.toCharsString() }.toSet()

    private fun previousSource(context: Context, name: String): String =
        if (packageInfo(context, name) == null) "Not installed"
        else DirectInstallAttribution.observedSource(DirectInstallAttribution.readBack(context, name))

    fun select(context: Context, uri: Uri) {
        if (state.value.pending || state.value.busy) return
        state.value = State(busy = true, message = "Reading selected APK…")
        task?.cancel()
        task = scope.launch {
            try {
                val app = context.applicationContext
                selectedFilename = withContext(Dispatchers.IO) { InstallHistory.filename(app, uri) }
                val file = AndroidAutoApkProvider.file(app)
                val length = withContext(Dispatchers.IO) {
                    check(file.parentFile?.mkdirs() == true || file.parentFile?.isDirectory == true)
                    val temp = java.io.File(file.parentFile, "selected.partial")
                    try {
                        var bytes = 0L
                        app.contentResolver.openInputStream(uri)?.use { input ->
                            FileOutputStream(temp).use { output ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val read = input.read(buffer)
                                    if (read < 0) break
                                    bytes += read
                                    check(bytes <= 512L * 1024 * 1024) { "APK exceeds the 512 MB limit" }
                                    output.write(buffer, 0, read)
                                }
                            }
                        } ?: error("Unable to open selected APK")
                        check(bytes > 0) { "Selected APK was empty" }
                        check(temp.renameTo(file) || run {
                            file.delete()
                            temp.renameTo(file)
                        }) { "Could not stage the selected APK" }
                        bytes
                    } finally {
                        temp.delete()
                    }
                }
                val parsed = withContext(Dispatchers.IO) {
                    app.packageManager.getPackageArchiveInfo(file.absolutePath, signingFlags())
                        ?: error("Invalid APK (split APK bundles are not supported)")
                }
                check(parsed.packageName.matches(Regex("[A-Za-z0-9_.]+"))) {
                    "Invalid package name"
                }
                val (prior, report) = withContext(Dispatchers.IO) {
                    previousSource(app, parsed.packageName) to
                        CarApkInspection.inspect(app, file, signers(parsed).isNotEmpty())
                }
                archive = parsed
                state.value = State(packageName = parsed.packageName, priorSource = prior, carReport = report,
                    version = parsed.versionName.orEmpty(), sizeBytes = length, selectionAvailable = true,
                    message = if (!report.sdkSupported) "APK requires a newer Android version."
                        else "APK selected. Review the compatibility information and install.",
                    details = "")
            } catch (cancelled: CancellationException) {
                // A newer selection or Quit owns the UI state now.
                throw cancelled
            } catch (failure: Exception) {
                discardSelectionFile(context)
                state.value = State(message = "Could not load APK: " +
                    (failure.message ?: failure.javaClass.simpleName))
            }
        }
    }

    private fun shellReady(): Boolean {
        val status = NativeShizukuManager.state.value
        return status.serviceReady && !status.starting && !status.stopping &&
            runCatching { Shizuku.pingBinder() && Shizuku.getUid() == Process.SHELL_UID }
                .getOrDefault(false)
    }

    fun installRecommended(activity: Activity, openInstaller: (Intent) -> Unit,
                           openApproval: (Intent) -> Unit) =
        requestInstall(activity, CarApkInspection.automaticPath(shellReady()), true,
            openInstaller, openApproval)

    fun installViaShizuku(activity: Activity, openInstaller: (Intent) -> Unit,
                          openApproval: (Intent) -> Unit) =
        requestInstall(activity, AndroidAutoInstallPolicy.Path.SHELL, false, openInstaller, openApproval)

    fun installWithSystem(activity: Activity, openInstaller: (Intent) -> Unit,
                          openApproval: (Intent) -> Unit) =
        requestInstall(activity, AndroidAutoInstallPolicy.Path.APP, false, openInstaller, openApproval)

    private fun requestInstall(activity: Activity, path: AndroidAutoInstallPolicy.Path,
                               automatic: Boolean, openInstaller: (Intent) -> Unit,
                               openApproval: (Intent) -> Unit) {
        if (state.value.busy || state.value.pending) return
        val selected = archive ?: return
        if (CarApkInspection.requiresInstallApproval(path, Build.VERSION.SDK_INT) &&
            !activity.packageManager.canRequestPackageInstalls()) {
            awaitingInstallApproval = PendingApproval(selected, path, automatic)
            state.value = state.value.copy(busy = true, success = false,
                resultStatus = ResultStatus.IDLE,
                message = "Allow installation in Android's permission screen. LocalADB will continue automatically.")
            try {
                openApproval(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:" + activity.packageName)))
            } catch (failure: Exception) {
                awaitingInstallApproval = null
                state.value = state.value.copy(busy = false, resultStatus = ResultStatus.FAILED,
                    message = "Could not open installation permission: " + failure.javaClass.simpleName)
            }
            return
        }
        launch(activity, path, openInstaller)
    }

    fun onInstallApprovalReturned(activity: Activity, openInstaller: (Intent) -> Unit) {
        val pending = awaitingInstallApproval ?: return
        awaitingInstallApproval = null
        if (archive !== pending.selected) {
            state.value = state.value.copy(busy = false)
            return
        }
        state.value = state.value.copy(busy = false)
        if (!activity.packageManager.canRequestPackageInstalls()) {
            state.value = state.value.copy(message = "Installation permission was not granted.")
            return
        }
        val path = if (pending.automatic) CarApkInspection.automaticPath(shellReady()) else pending.path
        launch(activity, path, openInstaller)
    }

    /**
     * Shared safety preflight for the Home Shizuku installer and direct APK flow.
     * Reject known incompatible updates before a privileged shell install.
     * Android's package manager remains the final signature authority.
     */
    internal fun validateInstallCompatibility(context: Context, apk: java.io.File): PackageInfo {
        check(apk.isFile && apk.length() in 1..ApkInstallPolicy.MAX_APK_BYTES) {
            "Selected APK is missing or exceeds the size limit"
        }
        @Suppress("DEPRECATION")
        val parsed = context.packageManager.getPackageArchiveInfo(
            apk.absolutePath,
            signingFlags()
        ) ?: error("Invalid APK archive")
        if (Build.VERSION.SDK_INT >= 24) {
            val minSdk = parsed.applicationInfo?.minSdkVersion ?: 0
            check(minSdk <= Build.VERSION.SDK_INT) { "APK requires Android API $minSdk." }
        }
        val old = packageInfo(context, parsed.packageName) ?: return parsed
        @Suppress("DEPRECATION")
        val oldCode = if (Build.VERSION.SDK_INT >= 28) old.longVersionCode
            else old.versionCode.toLong()
        @Suppress("DEPRECATION")
        val newCode = if (Build.VERSION.SDK_INT >= 28) parsed.longVersionCode
            else parsed.versionCode.toLong()
        check(newCode >= oldCode) {
            "A newer version is already installed. Downgrade was not requested."
        }
        check(compatibleSigner(parsed, old)) {
            "Installed app uses a different signing certificate; no changes were made."
        }
        return parsed
    }

    /**
     * Home Shizuku installer: direct, confirmation-free APK session under UID 2000.
     * Never claims Google Play attribution; the separate native path retains
     * its existing Android Auto/Play compatibility behavior.
     */
    fun installDirectFromHome(activity: Activity) {
        if (state.value.busy || state.value.pending) return
        val selected = archive ?: return
        if (!(NativeShizukuManager.state.value.serviceReady && runCatching {
                Shizuku.pingBinder() && Shizuku.getUid() == Process.SHELL_UID
            }.getOrDefault(false))) {
            discardSelectionFile(activity)
            state.value = state.value.copy(
                selectionAvailable = false, resultStatus = ResultStatus.FAILED,
                message = "Direct install requires the embedded Shizuku shell (UID 2000). " +
                    "Start Shizuku and choose the APK again.",
                details = "Direct shell service unavailable")
            return
        }
        state.value = state.value.copy(busy = true, pending = false,
            resultStatus = ResultStatus.INSTALLING, message = "Preparing direct Shizuku installation…")
        task?.cancel()
        task = scope.launch {
            val app = activity.applicationContext
            val file = AndroidAutoApkProvider.file(app)
            val historyId = UUID.randomUUID().toString()
            var finalStatus = "Interrupted / not verified"
            var finalDetail = "Installation interrupted; check the installed version."
            val steps = mutableListOf<String>()
            try {
                state.value = state.value.copy(
                    busy = true, pending = false, success = false,
                    resultStatus = ResultStatus.INSTALLING,
                    installMethod = "DIRECT_ADB", installerComponent = null,
                    initiatingPackage = null, installingPackage = null,
                    requestedInstaller = null, attributionStatus = "",
                    message = "Installing selected APK with Shizuku shell…",
                    details = "")
                val old = withContext(Dispatchers.IO) { packageInfo(app, selected.packageName) }
                InstallHistory.begin(app, historyId, selected.packageName, selected.packageName, "Home · Shizuku", selectedFilename,
                    old?.versionName.orEmpty(), versionCode(old), selected.versionName.orEmpty(), versionCode(selected))
                val requestedInstaller = withContext(Dispatchers.IO) {
                    validateInstallCompatibility(app, file)
                    DirectInstallAttribution.requestedInstaller(app)
                }
                val oldUpdate = old?.lastUpdateTime ?: 0L
                val prior = withContext(Dispatchers.IO) { previousSource(app, selected.packageName) }
                state.value = state.value.copy(priorSource = prior, packageSource = null)
                appLog.append("Home APK installer: direct session started for " + selected.packageName +
                    "; Play installer-of-record requested=" + (requestedInstaller != null))
                val result = withContext(Dispatchers.IO) { installDirect(app, file) { stage -> synchronized(steps) { if (steps.size < 80) steps.add(stage) } } }
                check(result == "Success") { "Package manager: $result" }
                val (current, source) = withContext(Dispatchers.IO) {
                    packageInfo(app, selected.packageName) to DirectInstallAttribution.readBack(app, selected.packageName)
                }
                val changed = AndroidAutoInstallPolicy.verifiedNewInstall(
                    versionCode(current), requireNotNull(versionCode(selected)),
                    current?.lastUpdateTime ?: 0L, oldUpdate, signers(selected), signers(current))
                val verdict = DirectInstallAttribution.verdict(requestedInstaller, source)
                discardSelectionFile(app)
                state.value = state.value.copy(
                    busy = false, pending = false, success = changed, selectionAvailable = false,
                    resultStatus = if (changed) ResultStatus.INSTALLED else ResultStatus.NOT_VERIFIED,
                    requestedInstaller = requestedInstaller,
                    initiatingPackage = source.initiating,
                    installingPackage = source.installing,
                    attributionStatus = verdict,
                    packageSource = DirectInstallAttribution.sourceCategory(source.packageSource),
                    message = if (changed) "Installed using Shizuku shell. $verdict"
                        else "Package manager reported success; installed version could not be verified. $verdict",
                    details = DirectInstallAttribution.sourceDetails(requestedInstaller, source)
                )
                finalStatus = if (changed) "Installed" else "Not verified"
                finalDetail = state.value.message + "\n" + state.value.details
                appLog.append("Home APK installer: direct commit succeeded; read-back=" + changed +
                    "; installing=" + source.installing + "; initiating=" + source.initiating)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                discardSelectionFile(app)
                finalStatus = "Failed"
                finalDetail = failure.message ?: failure.javaClass.simpleName
                appLog.append("Home APK installer: direct failed (" +
                    failure.javaClass.simpleName + "): " +
                    (failure.message ?: "unknown").take(220))
                state.value = state.value.copy(
                    busy = false, pending = false, success = false, selectionAvailable = false,
                    resultStatus = ResultStatus.FAILED,
                    message = "Direct installation failed: " +
                        (failure.message ?: failure.javaClass.simpleName).take(250),
                    details = "Temporary APK removed. Choose the APK again to retry.")
            } finally {
                InstallHistory.finish(app, historyId, finalStatus, finalDetail, synchronized(steps) { steps.toList() })
                if (state.value.resultStatus == ResultStatus.INSTALLING) {
                    discardSelectionFile(app)
                    state.value = state.value.copy(busy = false, pending = false, selectionAvailable = false,
                        resultStatus = ResultStatus.NOT_VERIFIED, message = finalDetail)
                }
            }
        }
    }

    private fun compatibleSigner(newApk: PackageInfo, old: PackageInfo): Boolean {
        if (Build.VERSION.SDK_INT < 28) return true
        val installed = old.signingInfo ?: return true // let platform installer decide
        val target = newApk.signingInfo ?: return true
        val existing = installed.apkContentsSigners.orEmpty().toList()
        val allowed = (if (target.hasMultipleSigners()) target.apkContentsSigners
            else target.signingCertificateHistory).orEmpty().toList()
        return allowed.containsAll(existing)
    }

    private fun launch(
        activity: Activity,
        path: AndroidAutoInstallPolicy.Path,
        openInstaller: ((Intent) -> Unit)? = null,
    ) {
        if (state.value.busy || state.value.pending || archive == null) return
        state.value = state.value.copy(busy = true, pending = false,
            resultStatus = ResultStatus.INSTALLING, message = "Preparing system installation…")
        task?.cancel()
        task = scope.launch {
            val staged = archive ?: return@launch
            val sessionId = UUID.randomUUID().toString()
            val snapshot = AndroidAutoApkProvider.sessionFile(activity, sessionId)
            try {
                state.value = state.value.copy(
                    busy = true, success = false, resultStatus = ResultStatus.INSTALLING,
                    initiatingPackage = null, installingPackage = null,
                    requestedInstaller = null, attributionStatus = "", packageSource = null,
                    installMethod = path.name, installerComponent = null,
                    message = "Checking APK and installed version…", details = "",
                )
                if (path == AndroidAutoInstallPolicy.Path.SHELL) {
                    check(NativeShizukuManager.state.value.serviceReady &&
                        Shizuku.pingBinder() && Shizuku.getUid() == Process.SHELL_UID) {
                        "Start embedded Shizuku, then retry."
                    }
                }
                // Recheck immediately before dispatch; permissions can change while staging.
                check(!CarApkInspection.requiresInstallApproval(path, Build.VERSION.SDK_INT) ||
                    activity.packageManager.canRequestPackageInstalls()) {
                    "Android installation permission changed. Tap Install again."
                }
                val file = AndroidAutoApkProvider.file(activity)
                val app = activity.applicationContext
                val (previous, prior) = withContext(Dispatchers.IO) {
                    AndroidAutoApkProvider.cleanupExpired(activity, activeSession = attempt?.id)
                    file.copyTo(snapshot)
                    // Validate the actual immutable session file that will be served.
                    val actual = validateInstallCompatibility(activity, snapshot)
                    check(actual.packageName == staged.packageName &&
                        versionCode(actual) == versionCode(staged) &&
                        AndroidAutoInstallPolicy.sameSigners(signers(staged), signers(actual))) {
                        "Selected APK identity changed. Choose the file again."
                    }
                    packageInfo(app, staged.packageName) to previousSource(app, staged.packageName)
                }
                val uri = AndroidAutoApkProvider.uri(activity, sessionId)
                val intent = Intent(Intent.ACTION_INSTALL_PACKAGE).apply {
                    setDataAndType(uri, AndroidAutoInstallPolicy.APK_MIME_TYPE)
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    putExtra(Intent.EXTRA_RETURN_RESULT, path == AndroidAutoInstallPolicy.Path.APP)
                }
                val handlers = findSystemInstallers(activity, intent)
                check(handlers.isNotEmpty()) { "No verified Android package installer found" }
                InstallHistory.begin(app, sessionId, staged.packageName, staged.packageName, "Home · ${path.name}", selectedFilename,
                    previous?.versionName.orEmpty(), versionCode(previous), staged.versionName.orEmpty(), versionCode(staged))
                val session = InstallAttempt(path, staged.packageName, requireNotNull(versionCode(staged)),
                    previous?.lastUpdateTime ?: 0, sessionId, handlers.map { it.packageName }.toSet(),
                    signers(staged), SystemClock.elapsedRealtime() + AndroidAutoApkProvider.SESSION_LIFETIME_MS)
                attempt = session
                pausedDuringInstall = false
                state.value = state.value.copy(pending = true, priorSource = prior,
                    requestedInstaller = if (path == AndroidAutoInstallPolicy.Path.SHELL)
                        AndroidAutoInstallPolicy.VENDING else null)
                if (path == AndroidAutoInstallPolicy.Path.SHELL) {
                    activity.grantUriPermission("com.android.shell", uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                val result = launchVerifiedInstaller(activity, intent, handlers, path, openInstaller)
                check(result.status != LaunchStatus.REJECTED) { result.detail }
                if (attempt !== session) return@launch
                val message = when (result.status) {
                    LaunchStatus.UNKNOWN -> "LocalADB could not confirm that the installer opened."
                    LaunchStatus.REUSED -> "Android reused an installer window. Confirm the APK in that window."
                    else -> "Confirm the Android package installer prompt…"
                }
                state.value = state.value.copy(busy = false, message = message, details = result.detail)
                // Both launch paths are bounded, including a lost ActivityResult callback.
                expiry = scope.launch {
                    delay((session.expiresAt - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    if (attempt === session) verifyAfterLaunch(app, session, null, expired = true)
                }
                if (path == AndroidAutoInstallPolicy.Path.SHELL) {
                    if (!pausedDuringInstall && verification?.isActive != true) {
                        verifyAfterLaunch(activity, session, resultCode = null, initialDelay = 10_000)
                    }
                }
            } catch (cancelled: CancellationException) {
                InstallHistory.finish(activity, sessionId, "Interrupted / not verified", "Installer dispatch interrupted; check installed version.")
                if (attempt?.id != sessionId) snapshot.delete()
                throw cancelled
            } catch (failure: Exception) {
                val reason = failure.message ?: failure.javaClass.simpleName
                InstallHistory.finish(activity, sessionId, "Failed", reason)
                clearAttempt(activity)
                snapshot.delete()
                discardSelectionFile(activity)
                appLog.append("AA install ${path.name} launch failed: ${reason.take(250)}")
                state.value = state.value.copy(busy = false, pending = false, selectionAvailable = false,
                    resultStatus = ResultStatus.FAILED,
                    message = "Could not open Android installer. ${reason.take(180)}",
                    details = reason.takeIf { it.length > 180 }.orEmpty())
            }
        }
    }

    private suspend fun launchVerifiedInstaller(
        activity: Activity,
        intent: Intent,
        handlers: List<ComponentName>,
        path: AndroidAutoInstallPolicy.Path,
        openInstaller: ((Intent) -> Unit)?,
    ): LaunchResult {
        val rejected = mutableListOf<String>()
        for (target in handlers) {
            val name = target.flattenToShortString()
            intent.component = target
            state.value = state.value.copy(installerComponent = name, message = "Opening Android package installer…")
            val result = try {
                activity.grantUriPermission(target.packageName, requireNotNull(intent.data),
                    Intent.FLAG_GRANT_READ_URI_PERMISSION)
                if (path == AndroidAutoInstallPolicy.Path.SHELL) {
                    withContext(Dispatchers.IO) {
                        AssistedInstallerBinder.launch(intent,
                            handlers.map { it.flattenToString() }.toSet(),
                            activity.packageName + ".android-auto-apk")
                            ?: startWithLocalHelper(activity, intent)
                    }
                } else {
                    requireNotNull(openInstaller)(intent)
                    LaunchResult(LaunchStatus.OPENED, "System installer started")
                }
            } catch (failure: ActivityNotFoundException) {
                LaunchResult(LaunchStatus.REJECTED, failure.message ?: "Installer activity unavailable")
            } catch (failure: SecurityException) {
                LaunchResult(LaunchStatus.REJECTED, failure.message ?: "Installer access denied")
            }
            val detail = "$name: ${result.detail}"
            appLog.append("AA install ${path.name}: ${result.status}: ${detail.take(300)}")
            if (result.status != LaunchStatus.REJECTED) return result.copy(detail = detail)
            // Do not try another installer component after a shell launch request.
            // Even a reported rejection can race with a confirmation activity,
            // producing a second prompt after the first one is dismissed.
            if (path == AndroidAutoInstallPolicy.Path.SHELL) return result.copy(detail = detail)
            rejected += detail
        }
        return LaunchResult(LaunchStatus.REJECTED, rejected.joinToString("\n"))
    }

    private fun findSystemInstallers(context: Context, intent: Intent): List<ComponentName> {
        @Suppress("DEPRECATION")
        return context.packageManager.queryIntentActivities(intent, PackageManager.MATCH_SYSTEM_ONLY)
            .mapNotNull { result ->
                val info = result.activityInfo ?: return@mapNotNull null
                if (!info.exported || !info.enabled || info.packageName == context.packageName) null
                else ComponentName(info.packageName, info.name)
            }
            .distinct()
            .sortedBy { when (it.packageName) {
                "com.google.android.packageinstaller" -> 0
                "com.android.packageinstaller" -> 1
                else -> 2
            } }
    }

    /** Installs one private, validated APK over a read-only descriptor using
     * the existing Shizuku UID 2000 helper. Keeps the work off the UI thread.
     */
    /** AIDL UserService installer based on the upstream Shizuku demo.
     * The service uses Android package install sessions under shell UID.
     */
    private val directInstallMutex = Mutex()

    internal suspend fun installDirect(context: Context, file: java.io.File, onStage: (String) -> Unit = {}): String {
        check(directInstallMutex.tryLock()) { "Another Shizuku direct installation is already running" }
        try {
            return installDirectLocked(context, file, onStage)
        } finally {
            directInstallMutex.unlock()
        }
    }

    private suspend fun installDirectLocked(context: Context, file: java.io.File, onStage: (String) -> Unit): String {
        check(file.isFile && file.length() in 1..ApkInstallPolicy.MAX_APK_BYTES) {
            "Selected APK is missing or too large"
        }
        check(Shizuku.pingBinder() && Shizuku.getUid() == Process.SHELL_UID) {
            "Shizuku shell authorization unavailable"
        }
        // Derive the stop target from the private APK, never from an incoming intent or label.
        val parsed = validateInstallCompatibility(context, file)
        val existing = packageInfo(context, parsed.packageName)?.applicationInfo
        val exclusiveUid = existing?.let { info ->
            context.packageManager.getPackagesForUid(info.uid)?.singleOrNull() == parsed.packageName
        } ?: false
        val stopBeforeCommit = DirectInstallRestartPolicy.shouldStop(
            Build.VERSION.SDK_INT, Process.myUid(), parsed.packageName, context.packageName,
            existing != null, existing?.let {
                it.flags and (android.content.pm.ApplicationInfo.FLAG_SYSTEM or
                    android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            } ?: false, exclusiveUid
        )
        val requestedInstaller = DirectInstallAttribution.requestedInstaller(context)
        val args = Shizuku.UserServiceArgs(ComponentName(context, DirectApkInstallService::class.java))
            .tag("direct-apk-aidl-v3")
            .version(7)
            .processNameSuffix("apk_aidl_v3")
            .daemon(false)
        val attached = CompletableDeferred<IBinder>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service != null && service.pingBinder()) attached.complete(service)
                else attached.completeExceptionally(IllegalStateException("Direct installer service unavailable"))
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                attached.completeExceptionally(IllegalStateException("Direct installer disconnected"))
            }
        }
        try {
            Shizuku.bindUserService(args, conn)
            val binder = withTimeoutOrNull(15_000) { attached.await() }
                ?: error("Timed out connecting to the Shizuku installer. Retry the installation.")
            val installer = IDirectApkInstallService.Stub.asInterface(binder)
                ?: error("Direct installer AIDL service unavailable")
            check(installer.serviceUid == Process.SHELL_UID) {
                "Direct installer is not running as shell"
            }
            val callback = object : IInstallProgressCallback.Stub() {
                override fun onStage(stage: String?) {
                    if (!stage.isNullOrBlank()) onStage(stage.take(160))
                }
            }
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
                installer.installApk(fd, file.length(), requestedInstaller.orEmpty(),
                    parsed.packageName, stopBeforeCommit, callback)
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { Shizuku.unbindUserService(args, conn, true) }
            }
        }
    }

    internal suspend fun startWithLocalHelper(activity: Activity, intent: Intent): LaunchResult {
        val args = Shizuku.UserServiceArgs(ComponentName(activity, LocalHelperService::class.java))
            .tag("localhelper-android-auto-installer")
            .version(4)
            .processNameSuffix("android_auto_installer")
            .daemon(false)
        val attached = CompletableDeferred<IBinder>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
                if (service != null && service.pingBinder()) attached.complete(service)
                else attached.completeExceptionally(IllegalStateException("Helper Binder unavailable"))
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                attached.completeExceptionally(IllegalStateException("Helper disconnected"))
            }
        }
        try {
            Shizuku.bindUserService(args, conn)
            val binder = withTimeoutOrNull(15_000) { attached.await() }
                ?: error("Timed out connecting to the Shizuku installer. Retry the installation.")
            val request = Parcel.obtain()
            val response = Parcel.obtain()
            try {
                request.writeInterfaceToken(LocalHelperService.DESCRIPTOR)
                intent.writeToParcel(request, 0)
                request.writeStrongBinder(activity.window.attributes.token)
                return try {
                    if (!binder.transact(LocalHelperService.INSTALL_ANDROID_AUTO, request, response, 0)) {
                        return LaunchResult(LaunchStatus.REJECTED, "Helper rejected the installer transaction")
                    }
                    response.readException()
                    val status = LaunchStatus.valueOf(requireNotNull(response.readString()))
                    LaunchResult(status, response.readString().orEmpty())
                } catch (failure: android.os.RemoteException) {
                    LaunchResult(LaunchStatus.UNKNOWN,
                        "Shizuku disconnected; installer may already be open. Check the installation before retrying.")
                }
            } finally {
                response.recycle()
                request.recycle()
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { Shizuku.unbindUserService(args, conn, true) }
            }
        }
    }

    fun onPause() {
        if (attempt?.path != AndroidAutoInstallPolicy.Path.SHELL) return
        pausedDuringInstall = true
        verification?.cancel()
        verification = null
    }

    fun onResume(context: Context) {
        val session = attempt ?: return
        if (session.path != AndroidAutoInstallPolicy.Path.SHELL || !pausedDuringInstall) return
        pausedDuringInstall = false
        if (!state.value.busy) verifyAfterLaunch(context, session, resultCode = null)
    }

    fun onInstallerResult(context: Context, resultCode: Int) {
        val session = attempt ?: return
        if (session.path == AndroidAutoInstallPolicy.Path.APP) {
            verifyAfterLaunch(context, session, resultCode)
        }
    }

    fun checkPendingInstall(context: Context) {
        val session = attempt ?: return
        if (!state.value.busy) {
            verifyAfterLaunch(context, session, resultCode = null)
        }
    }

    fun cancelPendingInstall(context: Context) {
        val session = attempt ?: return
        if (state.value.busy) return
        InstallHistory.finish(context, session.id, "Cancelled / not verified", "LocalADB stopped waiting for the installer; check installed version.")
        clearAttempt(context)
        state.value = state.value.copy(pending = false, selectionAvailable = false, resultStatus = ResultStatus.CANCELLED,
            message = "LocalADB stopped waiting and released the staged APK.")
    }

    private fun verifyAfterLaunch(
        context: Context, session: InstallAttempt, resultCode: Int?, initialDelay: Long = 0,
        expired: Boolean = false,
    ) {
        verification?.cancel()
        val app = context.applicationContext
        verification = scope.launch {
            delay(initialDelay)
            val delays = if (expired) listOf(0L) else listOf(0L, 800L, 1200L, 2000L, 3500L)
            while (attempt === session) {
            for ((index, wait) in delays.withIndex()) {
                delay(wait)
                if (attempt !== session) return@launch
                val now = withContext(Dispatchers.IO) { packageInfo(app, session.packageName) }
                if (attempt !== session) return@launch
                val installed = AndroidAutoInstallPolicy.verifiedNewInstall(
                    versionCode(now), session.version, now?.lastUpdateTime ?: 0, session.previousUpdate,
                    session.signers, signers(now),
                )
                val lastCheck = index == delays.lastIndex
                if (installed) {
                    val source = withContext(Dispatchers.IO) {
                        DirectInstallAttribution.readBack(app, session.packageName)
                    }
                    if (attempt !== session) return@launch
                    val sourceComplete = source.available && source.installing != null &&
                        (Build.VERSION.SDK_INT < 30 || source.initiating != null)
                    if (sourceComplete || lastCheck) {
                        finishAttempt(app, session, source, sourceComplete)
                        return@launch
                    }
                } else if (lastCheck) {
                    val deadlineReached = expired || SystemClock.elapsedRealtime() >= session.expiresAt
                    if (resultCode == null && !deadlineReached) {
                        state.value = state.value.copy(message = "Still awaiting Android installer confirmation.")
                        // The next bounded readback runs automatically, without launching again.
                        break
                    }
                    val (status, message) = when (resultCode) {
                        Activity.RESULT_CANCELED -> ResultStatus.CANCELLED to "Android returned a cancelled result."
                        Activity.RESULT_FIRST_USER -> ResultStatus.FAILED to "Android reported that the installation failed."
                        else -> ResultStatus.NOT_VERIFIED to if (deadlineReached) "Installer session expired. Temporary APK removed; choose the APK again."
                            else "No new installation of the selected APK could be verified."
                    }
                    InstallHistory.finish(app, session.id, if (status == ResultStatus.CANCELLED) "Cancelled" else if (status == ResultStatus.FAILED) "Failed" else "Not verified", message)
                    releaseAttempt(app, session)
                    state.value = state.value.copy(busy = false, pending = false, selectionAvailable = false,
                        resultStatus = status, message = message)
                    return@launch
                }
            }
            delay(8_000)
            }
        }
    }

    private fun finishAttempt(
        context: Context, session: InstallAttempt, source: DirectInstallAttribution.Source, complete: Boolean,
    ) {
        val matches = AndroidAutoInstallPolicy.accepts(
            source.initiating, source.installing, Build.VERSION.SDK_INT, session.verifiedInstallerPackages,
        )
        val message = AndroidAutoInstallPolicy.compatibilityMessage(complete, matches)
        val detail = listOfNotNull(state.value.details.takeIf { it.isNotBlank() },
            source.failure).joinToString("\n")
        val attribution = when {
            !complete -> "Install source not fully verified"
            matches -> "Recorded source matches known Android Auto metadata checks; visibility not verified"
            else -> "Recorded source does not match known Android Auto metadata checks"
        }
        InstallHistory.finish(context, session.id, "Installed", listOf(message, detail, attribution).joinToString("\n"))
        releaseAttempt(context, session)
        state.value = state.value.copy(
            busy = false, pending = false, success = true, selectionAvailable = false, resultStatus = ResultStatus.INSTALLED,
            initiatingPackage = source.initiating, installingPackage = source.installing,
            message = message, details = detail, attributionStatus = attribution,
            packageSource = DirectInstallAttribution.sourceCategory(source.packageSource),
        )
        appLog.append("AA install ${session.path.name}: initiator=${source.initiating}, installer=${source.installing}, source=${DirectInstallAttribution.sourceCategory(source.packageSource)}, host=${state.value.carReport?.hostVersion ?: "unknown"}")
    }

    private fun clearAttempt(context: Context) {
        verification?.cancel()
        verification = null
        attempt?.let {
            InstallHistory.finish(context, it.id, "Interrupted / not verified", "LocalADB stopped monitoring this installation; check installed version.")
            releaseAttempt(context, it)
        }
    }

    private fun releaseAttempt(context: Context, session: InstallAttempt) {
        expiry?.cancel()
        expiry = null
        attempt = null
        pausedDuringInstall = false
        val uri = AndroidAutoApkProvider.uri(context, session.id)
        runCatching {
            context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }.onFailure { appLog.append("AA APK grant cleanup failed") }
        AndroidAutoApkProvider.sessionFile(context, session.id).delete()
        discardSelectionFile(context)
    }

    private fun discardSelectionFile(context: Context) {
        archive = null
        selectedFilename = ""
        awaitingInstallApproval = null
        if (!runCatching { ApkInstallPolicy.deleteTemporaryFile(AndroidAutoApkProvider.file(context)) }.getOrDefault(false)) {
            appLog.append("APK selection cleanup failed")
        }
    }

    // Called on Main, serialized with the Home selection/installation state. Do not
    // remove an unrelated current selection, even when clearing all history.
    internal fun cleanupUnusedSelection(context: Context): Boolean {
        if (state.value.busy || state.value.pending || state.value.selectionAvailable ||
            archive != null || task?.isActive == true || attempt != null || awaitingInstallApproval != null) return true
        val selected = AndroidAutoApkProvider.file(context)
        return listOf(selected, java.io.File(selected.parentFile, "selected.partial"))
            .map { ApkInstallPolicy.deleteTemporaryFile(it) }.all { it }
    }

    /** Discard a selected APK without stopping the Shizuku service.
     * Only the idle selection can be cleared; a running install must finish.
     */
    fun cancelSelection(context: Context) {
        if (state.value.busy || state.value.pending) return
        if (archive == null && state.value.packageName == null) return
        shutdown(context)
        state.value = State(message = "Selection cancelled. Choose an APK to continue.")
    }

    suspend fun cancelForQuit() = withContext(Dispatchers.Main.immediate) {
        task?.cancel()
    }

    suspend fun shutdownAndJoin(context: Context) = withContext(Dispatchers.Main.immediate) {
        val pendingTask = task
        withTimeoutOrNull(5_000L) { pendingTask?.cancelAndJoin() }
        shutdown(context)
    }

    fun shutdown(context: Context) {
        task?.cancel()
        task = null
        awaitingInstallApproval = null
        clearAttempt(context)
        archive = null
        selectedFilename = ""
        state.value = State()
        runCatching { AndroidAutoApkProvider.file(context).delete() }
    }
}
