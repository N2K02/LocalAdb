package dev.n2k02.localadb

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import rikka.shizuku.Shizuku
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class ApkInstallUiState(
    val loading: Boolean = true,
    val name: String = "",
    val packageName: String = "",
    val version: String = "",
    val size: Long = 0,
    val message: String = "",
    val isError: Boolean = false,
    val sourceDetails: String = "",
    val activitySteps: List<String> = emptyList(),
    val outcome: Outcome = Outcome.NONE,
    val phase: Phase = Phase.STAGING,
    val installedVersion: String? = null,
    val installedVersionCode: Long? = null,
    val targetVersionCode: Long? = null,
    val installedVersionUnknown: Boolean = false,
) {
    enum class Phase { STAGING, READY, PERMISSION, INSTALLING, RESULT, ERROR }
    enum class Outcome { NONE, SUCCESS, FAILED, CANCELLED, UNVERIFIED }
}

/** Retained across configuration changes; each invocation stages its own immutable APK. */
internal class ApkInstallViewModel(application: Application) : AndroidViewModel(application) {
    val state = MutableStateFlow(ApkInstallUiState())
    val session: String = UUID.randomUUID().toString()
    init { ApkInstallProvider.registerPopup(session) }
    private val app = getApplication<Application>()
    private var started = false
    private var priorVersion: Long? = null
    private var priorUpdate: Long? = null
    private var pendingCleanup = false
    private var apkFilename = ""
    private var nativeAttempt = false
    private var nativeExpiry: Job? = null
    fun start(input: Uri?) {
        if (started) return
        started = true
        stage(input)
    }

    fun selectAgain(input: Uri) {
        if (!ApkInstallPolicy.canReselect(state.value.phase == ApkInstallUiState.Phase.ERROR, pendingCleanup)) return
        stage(input)
    }

    fun pickerUnavailable() {
        if (state.value.phase == ApkInstallUiState.Phase.ERROR) {
            state.value = state.value.copy(message = "Android Files is unavailable. Open the APK from a file manager that shares read access.")
        }
    }

    private fun stage(input: Uri?) {
        if (input == null || input.scheme != "content") {
            state.value = ApkInstallUiState(loading = false, phase = ApkInstallUiState.Phase.ERROR,
                message = "Choose an APK from Files to grant LocalADB read access.",
                outcome = ApkInstallUiState.Outcome.FAILED)
            return
        }
        state.value = ApkInstallUiState()
        priorVersion = null
        priorUpdate = null
        apkFilename = ""
        viewModelScope.launch {
            try {
                apkFilename = withContext(Dispatchers.IO) { InstallHistory.filename(app, input) }
                val (info, bytes) = withContext(Dispatchers.IO) {
                    ApkInstallProvider.cleanupExpired(app)
                    val output = ApkInstallProvider.file(app, session)
                    require(output.parentFile?.mkdirs() == true || output.parentFile?.isDirectory == true)
                    val partial = File(output.parentFile, "$session.partial")
                    try {
                        var count = 0L
                        app.contentResolver.openInputStream(input)?.use { stream ->
                            FileOutputStream(partial).use { out ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    coroutineContext.ensureActive()
                                    val n = stream.read(buffer)
                                    if (n == -1) break
                                    count += n
                                    require(count <= ApkInstallPolicy.MAX_APK_BYTES) { "APK exceeds 512 MB" }
                                    out.write(buffer, 0, n)
                                }
                            }
                        } ?: error("Unable to read selected APK")
                        require(count > 0) { "APK is empty" }
                        val parsed = app.packageManager.getPackageArchiveInfo(
                            partial.absolutePath, PackageManager.GET_ACTIVITIES)
                            ?: error("Invalid APK or unsupported split APK")
                        require(!output.exists()) { "APK session already exists" }
                        require(partial.renameTo(output)) { "Could not stage APK" }
                        parsed to count
                    } finally {
                        partial.delete()
                    }
                }
                var installedVersionUnknown = false
                val old = try {
                    app.packageManager.getPackageInfo(info.packageName, 0)
                } catch (_: PackageManager.NameNotFoundException) {
                    null
                } catch (_: Exception) {
                    installedVersionUnknown = true
                    null
                }
                priorVersion = old?.let(::versionCode)
                priorUpdate = old?.lastUpdateTime
                val name = info.applicationInfo?.let {
                    val archive = ApkInstallProvider.file(app, session).absolutePath
                    it.sourceDir = archive
                    it.publicSourceDir = archive
                    runCatching { app.packageManager.getApplicationLabel(it).toString() }.getOrNull()
                } ?: info.packageName
                state.value = ApkInstallUiState(false, name, info.packageName,
                    info.versionName.orEmpty(), bytes, phase = ApkInstallUiState.Phase.READY,
                    installedVersion = old?.versionName,
                    installedVersionCode = priorVersion,
                    targetVersionCode = versionCode(info),
                    installedVersionUnknown = installedVersionUnknown)
                appLog.append("APK installer: validated ${info.packageName}")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                withContext(Dispatchers.IO) { runCatching { ApkInstallProvider.cleanup(app, session) } }
                appLog.append("APK installer: validation failure (${failure.javaClass.simpleName})")
                state.value = ApkInstallUiState(loading = false,
                    message = ApkInstallPolicy.stagingError(failure is SecurityException, failure is java.io.FileNotFoundException, failure.message),
                    phase = ApkInstallUiState.Phase.ERROR,
                    outcome = ApkInstallUiState.Outcome.FAILED)
            }
        }
    }

    private fun versionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }

    /** Primary Shizuku button: perform a Shizuku-backed shell package installation,
     * without opening the system installer. No automatic privileged fallback.
     */
    fun installWithAdb() {
        if (state.value.phase != ApkInstallUiState.Phase.READY) return
        installing()
        viewModelScope.launch {
        val ready = withContext(Dispatchers.IO) {
            NativeShizukuManager.serving(app) && runCatching {
                Shizuku.pingBinder() && Shizuku.getUid() == Process.SHELL_UID
            }.getOrDefault(false)
        }
        if (!ready) {
            resetReady("Shizuku is not ready. Choose the APK again after starting Shizuku.", error = true)
            appLog.append("APK installer: Shizuku shell not ready")
            return@launch
        }
        val request = Intent(app, ApkInstallForegroundService::class.java).apply {
            action = ApkInstallForegroundService.ACTION_INSTALL
            putExtra(ApkInstallForegroundService.EXTRA_SESSION, session)
            putExtra(ApkInstallForegroundService.EXTRA_PACKAGE, state.value.packageName)
            putExtra(ApkInstallForegroundService.EXTRA_NAME, state.value.name)
            putExtra("apk_filename", apkFilename)
            putExtra("prior_name", state.value.installedVersion.orEmpty())
            putExtra("target_name", state.value.version)
            state.value.targetVersionCode?.let { putExtra(ApkInstallForegroundService.EXTRA_TARGET_VERSION, it) }
            putExtra(ApkInstallForegroundService.EXTRA_BASELINE_UNKNOWN, state.value.installedVersionUnknown)
            priorVersion?.let { putExtra(ApkInstallForegroundService.EXTRA_OLD_VERSION, it) }
            priorUpdate?.let { putExtra(ApkInstallForegroundService.EXTRA_OLD_UPDATE, it) }
        }
        try {
            app.startForegroundService(request)
            appLog.append("APK installer: foreground Shizuku install started")
        } catch (failure: Exception) {
            resetReady("Could not start background installer: ${failure.message}", error = true)
        }
        }
    }

    private fun timedStep(stage: String): String =
        SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + "  " + stage

    fun appendInstallStage(stage: String) {
        if (state.value.phase != ApkInstallUiState.Phase.INSTALLING) return
        state.value = state.value.copy(activitySteps = (state.value.activitySteps + timedStep(stage)).takeLast(250))
    }

    /** Foreground service owns installation and staged APK cleanup after start. */
    fun directInstallResult(success: Boolean, message: String) {
        ApkInstallForegroundService.takeResult(session)
        if (state.value.phase != ApkInstallUiState.Phase.INSTALLING) return
        state.value = state.value.copy(
            phase = ApkInstallUiState.Phase.RESULT,
            outcome = if (success) ApkInstallUiState.Outcome.SUCCESS else ApkInstallUiState.Outcome.FAILED,
            message = message,
            activitySteps = (state.value.activitySteps + timedStep(if (success) "Installation verified" else message.take(180))).takeLast(250),
            isError = !success
        )
        pendingCleanup = true
    }

    fun stagedUri() = ApkInstallProvider.uri(app, session)

    fun installing(native: Boolean = false) {
        if (state.value.phase != ApkInstallUiState.Phase.READY &&
            state.value.phase != ApkInstallUiState.Phase.PERMISSION) return
        nativeAttempt = native
        if (native) InstallHistory.begin(app, session, state.value.packageName, state.value.name, "Android installer",
            apkFilename, state.value.installedVersion.orEmpty(), priorVersion, state.value.version, state.value.targetVersionCode)
        state.value = state.value.copy(phase = ApkInstallUiState.Phase.INSTALLING,
            message = "", isError = false, outcome = ApkInstallUiState.Outcome.NONE,
            activitySteps = listOf(timedStep(if (native) "Opening Android package installer" else "Starting Shizuku installation service")))
        if (native) {
            // Android may fail to return an ActivityResult. Bound the lifetime of
            // this private snapshot even if the installer never responds.
            nativeExpiry?.cancel()
            ApkInstallProvider.file(app, session).setLastModified(System.currentTimeMillis())
            nativeExpiry = viewModelScope.launch {
                delay(ApkInstallPolicy.NATIVE_INSTALL_TIMEOUT_MS)
                if (nativeAttempt && state.value.phase == ApkInstallUiState.Phase.INSTALLING) {
                    nativeAttempt = false
                    val message = "Installer timed out. Installation not verified; check the installed version before retrying."
                    pendingCleanup = true
                    runCatching { app.revokeUriPermission(stagedUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                    ApkInstallProvider.cleanup(app, session)
                    InstallHistory.finish(app, session, "Not verified", message, state.value.activitySteps)
                    state.value = state.value.copy(phase = ApkInstallUiState.Phase.RESULT,
                        message = message, isError = true, outcome = ApkInstallUiState.Outcome.UNVERIFIED,
                        activitySteps = (state.value.activitySteps + timedStep(message)).takeLast(250))
                }
            }
        }
    }

    fun permissionRequired() {
        state.value = state.value.copy(phase = ApkInstallUiState.Phase.PERMISSION)
        appLog.append("APK installer: install-source permission required")
    }

    fun resetReady(message: String, error: Boolean = false) {
        if (error) nativeExpiry?.cancel()
        if (nativeAttempt && error) {
            InstallHistory.finish(app, session, "Failed", message, state.value.activitySteps)
            nativeAttempt = false
        }
        if (error) {
            pendingCleanup = true
            runCatching { app.revokeUriPermission(stagedUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            ApkInstallProvider.cleanup(app, session)
        }
        state.value = state.value.copy(phase = if (error) ApkInstallUiState.Phase.RESULT else ApkInstallUiState.Phase.READY, message = message,
            isError = error, sourceDetails = "",
            outcome = if (error) ApkInstallUiState.Outcome.FAILED else ApkInstallUiState.Outcome.NONE)
    }

    fun restoreDirectInstallResult() {
        ApkInstallForegroundService.takeResult(session)?.let { directInstallResult(it.success, it.message) }
    }

    fun installed(): Boolean {
        val pkg = state.value.packageName
        if (pkg.isBlank()) return false
        val current = runCatching { app.packageManager.getPackageInfo(pkg, 0) }.getOrNull()
            ?: return false
        return !state.value.installedVersionUnknown && ApkInstallPolicy.verifiedTarget(priorVersion, priorUpdate,
            versionCode(current), current.lastUpdateTime, state.value.targetVersionCode)
    }

    fun complete(resultSuccess: Boolean, cancelled: Boolean, requestedInstaller: String? = null) {
        if (!nativeAttempt || state.value.phase != ApkInstallUiState.Phase.INSTALLING) return
        nativeExpiry?.cancel()
        val verified = installed()
        val completedStep = when {
            cancelled -> "Android installation cancelled"
            resultSuccess && verified -> "Native package installation verified"
            resultSuccess -> "Native installer returned success; verification pending"
            else -> "Native installer failed or returned no success"
        }
        val text = ApkInstallPolicy.result(resultSuccess, verified, cancelled)
        val sourceDetails = if (resultSuccess && verified) {
            DirectInstallAttribution.sourceDetails(requestedInstaller,
                DirectInstallAttribution.readBack(app, state.value.packageName))
        } else ""
        val outcome = when {
            cancelled -> ApkInstallUiState.Outcome.CANCELLED
            resultSuccess && verified -> ApkInstallUiState.Outcome.SUCCESS
            resultSuccess -> ApkInstallUiState.Outcome.UNVERIFIED
            else -> ApkInstallUiState.Outcome.FAILED
        }
        state.value = state.value.copy(phase = ApkInstallUiState.Phase.RESULT,
            message = text, activitySteps = (state.value.activitySteps + timedStep(completedStep) +
                if (outcome == ApkInstallUiState.Outcome.FAILED) listOf(timedStep(text.take(180))) else emptyList()).takeLast(250),
            isError = outcome == ApkInstallUiState.Outcome.FAILED,
            sourceDetails = sourceDetails, outcome = outcome)
        InstallHistory.finish(app, session, when (outcome) {
            ApkInstallUiState.Outcome.SUCCESS -> "Installed"
            ApkInstallUiState.Outcome.CANCELLED -> "Cancelled"
            ApkInstallUiState.Outcome.UNVERIFIED -> "Not verified"
            else -> "Failed"
        }, listOf(text, sourceDetails).filter { it.isNotBlank() }.joinToString("\n"), state.value.activitySteps)
        nativeAttempt = false
        appLog.append("APK installer: $text; " + sourceDetails.replace('\n', ' ').take(250))
        pendingCleanup = true
        // The installer has returned; no further content reads are expected.
        runCatching { app.revokeUriPermission(stagedUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        ApkInstallProvider.cleanup(app, session)
    }

    fun abandon() {
        if (state.value.phase == ApkInstallUiState.Phase.INSTALLING || pendingCleanup) return
        pendingCleanup = true
        runCatching { app.revokeUriPermission(stagedUri(), Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        ApkInstallProvider.cleanup(app, session)
    }

    override fun onCleared() {
        // Do not remove content while a system installer may still be reading it.
        if (state.value.phase != ApkInstallUiState.Phase.INSTALLING && !pendingCleanup) abandon()
        ApkInstallProvider.unregisterPopup(session)
        super.onCleared()
    }
}
