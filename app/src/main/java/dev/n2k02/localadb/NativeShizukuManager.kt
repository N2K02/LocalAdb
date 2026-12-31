package dev.n2k02.localadb

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.os.Bundle
import android.os.Process
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuApiConstants
import moe.shizuku.server.IShizukuService
import java.util.concurrent.atomic.AtomicLong

/** Runs the Apache-2.0 Shizuku-Next server inside LocalAdb, not in a separate app. */
// The Shizuku manager-only API methods are restricted to the library group
// for ordinary clients. Runtime verification restricts calls to LocalAdb
// when it owns the MANAGER permission and the Binder is live.
@SuppressLint("RestrictedApi")
internal object NativeShizukuManager {
    const val MANAGER_PERMISSION = "moe.shizuku.manager.permission.MANAGER"
    const val SHIZUKU_API_PERMISSION = "moe.shizuku.manager.permission.API_V23"
    const val FLAG_ALLOWED = 1 shl 1
    const val FLAG_DENIED = 1 shl 2
    const val MASK_PERMISSION = FLAG_ALLOWED or FLAG_DENIED
    const val SERVER_SHA256 = "f75b8b74727d281f3d7fd242298f676bfb4ee81d2feb5298aa719b05284fa149"

    internal data class Status(
        val starting: Boolean = false,
        val stopping: Boolean = false,
        val serviceReady: Boolean = false,
        val manuallyStopped: Boolean = false,
        val diagnostics: String = "",
        val lifecycleBackend: String = NativeShizukuLifecycle.backendLabel,
        val startDurationMs: Long? = null,
        val recoveryFailures: Int = 0,
        val integrityRetryBlocked: Boolean = false,
        val shellUid: Int? = null,
        val message: String = "Shizuku server not started.",
    )
    val state = MutableStateFlow(Status())

    private const val PREF = "native_shizuku"
    private const val ENABLED = "autostart"
    private const val MANUAL_STOP = "manual_stop"
    private const val TAG = "LocalAdbShizuku"
    private const val PROCESS_NAME = "localadb_shizuku_server"
    private val mutex = Mutex()
    private val permissionMutex = Mutex()
    // A permission prompt may outlive a lifecycle transition. Never submit it
    // to a replacement Binder or after Stop/Quit/restart.
    private val permissionEpoch = AtomicLong(0)
    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var launch: Job? = null
    @Volatile private var lastAttemptMs = 0L
    private val failureBudget = AdaptiveFailureBudget()
    @Volatile private var shuttingDown = false
    /** An authorized START that arrived before ADB was verified; the verified shell completes it. */
    private var pendingStart = false

    fun autostart(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(ENABLED, true)

    fun setAutostart(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(ENABLED, enabled).apply()
    }

    fun manuallyStopped(context: Context): Boolean =
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE).getBoolean(MANUAL_STOP, false)

    private fun setManuallyStopped(context: Context, stopped: Boolean) {
        context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .edit().putBoolean(MANUAL_STOP, stopped).apply()
    }

    fun managerPermissionOwner(context: Context): String? = runCatching {
        @Suppress("DEPRECATION")
        context.packageManager.getPermissionInfo(MANAGER_PERMISSION, 0).packageName
    }.getOrNull()

    internal fun ownerMatches(owner: String?, packageName: String): Boolean =
        owner == packageName

    private fun ensureValidOwnership(context: Context) {
        check(ownerMatches(managerPermissionOwner(context), context.packageName)) {
            "Shizuku manager permission belongs to another installed app. " +
                "Disable or uninstall that manager before LocalAdb can act as the manager."
        }
        check(context.packageManager.checkPermission(MANAGER_PERMISSION, context.packageName) ==
            PackageManager.PERMISSION_GRANTED) {
            "Android has not granted LocalAdb the Shizuku manager permission"
        }
    }

    /** True while LocalAdb's Shizuku server answers: an adbd restart now would kill it. */
    internal fun serving(context: Context): Boolean =
        binderReady(context.applicationContext)

    /** A live manager binder, *not* an APK install or an optimistic shell result. */
    private fun binderReady(context: Context): Boolean = runCatching {
        ensureValidOwnership(context)
        // Existing Android owner/manager permission and live Binder checks
        // remain independent authority. The Rust observation can only agree.
        if (!Shizuku.pingBinder()) return@runCatching false
        val uid = Shizuku.getUid()
        val version = Shizuku.getVersion()
        uid == Process.SHELL_UID && version >= 13 &&
            NativeShizukuLifecycle.binderVerified(true, uid, version)
    }.getOrDefault(false)

    /** Never overwrite the last failure with a generic "unavailable" message. */
    fun refresh(context: Context) {
        if (shuttingDown) return
        val ready = binderReady(context)
        if (ready) failureBudget.verifiedReady()
        val recovery = failureBudget.snapshot()
        val stopped = manuallyStopped(context)
        state.update { old ->
            old.copy(
                serviceReady = ready,
                lifecycleBackend = NativeShizukuLifecycle.backendLabel,
                recoveryFailures = recovery.failures,
                integrityRetryBlocked = recovery.integrityBlocked,
                startDurationMs = old.startDurationMs.takeIf { ready },
                shellUid = if (ready) Process.SHELL_UID else null,
                manuallyStopped = stopped,
                message = when {
                    ready -> "Bundled Shizuku server connected · UID 2000"
                    old.starting || old.stopping -> old.message
                    stopped -> "Stopped manually. Tap Restart to run again."
                    old.diagnostics.isNotBlank() -> old.message
                    old.serviceReady -> "Shizuku Binder disconnected; recovery is available."
                    else -> old.message
                }
            )
        }
    }

    private fun ensureScope() {
        if (scope.coroutineContext[Job]?.isActive != true) {
            scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        }
    }

    /**
     * ADB UID 2000 verification triggers this automatically. A deliberate Stop
     * persists through activity recreation, watchdog checks and device restart.
     */
    @Synchronized fun start(context: Context, explicit: Boolean = false) {
        val app = context.applicationContext
        if (shuttingDown || AdbSettings.stopped(app)) return
        // Authenticated external START is an explicit user-authorized resume.
        if (explicit) {
            setManuallyStopped(app, false)
            failureBudget.explicitRetry()
        }
        val wanted = explicit || pendingStart
        if (!wanted && failureBudget.snapshot().integrityBlocked) return
        val previous = launch
        when (NativeShizukuLifecycle.queuePlan(wanted, autostart(app),
            manuallyStopped(app), previous?.isCompleted == false)) {
            NativeShizukuLifecycle.QueuePlan.PAUSED -> {
                if (manuallyStopped(app)) state.update {
                    it.copy(manuallyStopped = true,
                        lifecycleBackend = NativeShizukuLifecycle.backendLabel,
                        message = "Stopped manually. Tap Restart to run again.")
                }
                return
            }
            NativeShizukuLifecycle.QueuePlan.BUSY -> return
            NativeShizukuLifecycle.QueuePlan.QUEUE -> Unit
        }
        val adbReady = AdbEngine.status.value.connected && AdbTransport.isConnected
        pendingStart = ShizukuRecoveryPolicy.keepPendingStart(wanted, adbReady)
        ensureScope()
        launch = scope.launch {
            previous?.join()
            mutex.withLock {
                if (shuttingDown || AdbSettings.stopped(app) || manuallyStopped(app)) return@withLock
                if (binderReady(app)) {
                    refresh(app)
                    return@withLock
                }
                if (!AdbEngine.status.value.connected || !AdbTransport.isConnected) {
                    state.update { it.copy(serviceReady = false, shellUid = null,
                        message = "Waiting for verified ADB shell UID 2000 before starting Shizuku…") }
                    return@withLock
                }
                startLocked(app)
            }
        }
    }

    /** ADB watchdog checks both transport and the Shizuku binder. */
    @Synchronized fun maybeRecover(context: Context) {
        val app = context.applicationContext
        if (shuttingDown || AdbSettings.stopped(app)) return
        refresh(app)
        val recovery = failureBudget.snapshot()
        if (recovery.integrityBlocked) return
        val sinceLastAttempt = failureBudget.elapsedMs(SystemClock.elapsedRealtime(), lastAttemptMs)
        if (!ShizukuRecoveryPolicy.shouldRecover(
                adbVerified = AdbEngine.status.value.connected && AdbTransport.isConnected,
                autoEnabled = autostart(app),
                manuallyStopped = manuallyStopped(app),
                busy = launch?.isCompleted == false,
                binderReady = state.value.serviceReady,
                elapsedMs = sinceLastAttempt,
                failedAttempts = recovery.failures
            )) return
        Log.i(TAG, "Shizuku binder unhealthy; automatic retry after bounded backoff")
        start(app)
    }

    /** Only helper Binder monitoring adapts; ADB core's own health policy is unchanged. */
    fun adaptiveCheckPace(context: Context, base: Long, adbVerifiedAndWatchdog: Boolean): Long {
        if (!adbVerifiedAndWatchdog || state.value.serviceReady) return base
        val recovery = failureBudget.snapshot()
        val paused = recovery.integrityBlocked || manuallyStopped(context) || !autostart(context)
        return NativeShizukuLifecycle.recoveryPollMs(recovery.failures,
            failureBudget.remainingMs(SystemClock.elapsedRealtime(), lastAttemptMs), paused)
    }

    /** Explicit Stop disables auto-restart until the user asks to Restart. */
    @Synchronized fun stop(context: Context) {
        LocalHelperDiagnostics.cancel()
        val app = context.applicationContext
        if (shuttingDown || AdbSettings.stopped(app)) return
        pendingStart = false
        permissionEpoch.incrementAndGet()
        setManuallyStopped(app, true)
        launch?.cancel()
        ensureScope()
        launch = scope.launch { mutex.withLock { stopLocked(app) } }
    }

    /** Explicit Restart clears the sticky Stop flag and recreates the server. */
    @Synchronized fun restart(context: Context) {
        LocalHelperDiagnostics.cancel()
        val app = context.applicationContext
        if (shuttingDown || AdbSettings.stopped(app)) return
        permissionEpoch.incrementAndGet()
        failureBudget.explicitRetry()
        setManuallyStopped(app, false)
        if (!AdbEngine.status.value.connected || !AdbTransport.isConnected) {
            state.update { it.copy(manuallyStopped = false, message =
                "Waiting for verified ADB shell UID 2000 before restarting Shizuku…") }
            return
        }
        launch?.cancel()
        ensureScope()
        launch = scope.launch {
            mutex.withLock {
                stopLocked(app, restarting = true)
                if (state.value.serviceReady) {
                    Log.w(TAG, "Restart aborted: the previous Shizuku Binder is still alive")
                    return@withLock
                }
                if (AdbEngine.status.value.connected && AdbTransport.isConnected && !shuttingDown && !AdbSettings.stopped(app)) startLocked(app)
                else state.value = Status(
                    message = "Reconnect authorized ADB UID 2000 to restart Shizuku.")
            }
        }
    }

    private fun serverDirectory(context: Context) =
        "/data/local/tmp/" + context.packageName + "-shizuku"

    private suspend fun stopLocked(context: Context, restarting: Boolean = false) {
        state.update { it.copy(starting = false, stopping = true,
            message = if (restarting) "Stopping old server for restart…" else "Stopping Shizuku server…") }
        Log.i(TAG, if (restarting) "Restart requested" else "Manual Stop requested")
        try {
            if (binderReady(context)) {
                runCatching { Shizuku.exit() }.onFailure {
                    Log.w(TAG, "Binder exit failed", it)
                }
            }
            // Only kill a process we previously started: its own private PID file
            // AND a unique process name must match. Do not kill an external Shizuku.
            if (AdbEngine.status.value.connected && AdbTransport.isConnected) {
                val dir = serverDirectory(context)
                // The native starter logs its detached server PID.
                // The prior app_process implementation stored server.pid.
                // Both PID and the original private CLASSPATH must match.
                val command = "pid=\$(sed -n " +
                    "'s/.*shizuku_server pid is \\([0-9][0-9]*\\).*/\\1/p' " +
                    dir + "/server.log 2>/dev/null | tail -n 1); " +
                    "oldpid=\$(cat " + dir + "/server.pid 2>/dev/null); " +
                    "for target in \"\$pid\" \"\$oldpid\"; do " +
                    "case \"\$target\" in ''|*[!0-9]*) continue ;; esac; " +
                    "cmd=\$(tr '\\000' ' ' < /proc/\$target/cmdline 2>/dev/null); " +
                    "case \"\$cmd\" in *shizuku_server*|*rikka.shizuku.server.ShizukuService*) " +
                    "envline=\$(tr '\\000' '\\n' < /proc/\$target/environ 2>/dev/null | " +
                    "grep -F 'CLASSPATH=" + dir + "/base.apk' || true); " +
                    "if [ -n \"\$envline\" ]; then kill \"\$target\" 2>/dev/null || true; fi " +
                    ";; esac; done; " +
                    "rm -f " + dir + "/server.pid " + dir + "/starter.pid"
                AdbTransport.exec(command, 8_000).onFailure {
                    Log.w(TAG, "PID stop command failed", it)
                }
            }
            repeat(12) {
                if (!binderReady(context)) return@repeat
                delay(250)
            }
            if (binderReady(context)) {
                state.value = Status(serviceReady = true, shellUid = Process.SHELL_UID,
                    manuallyStopped = manuallyStopped(context),
                    message = "Stop requested, but Shizuku Binder is still active.")
            } else {
                state.value = Status(manuallyStopped = manuallyStopped(context),
                    message = if (restarting) "Old server stopped; restarting…"
                    else "Stopped manually. Tap Restart to run again.")
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            Log.e(TAG, "Shizuku Stop failed", failure)
            state.value = Status(manuallyStopped = manuallyStopped(context),
                message = "Stop failed: " + failure.message.orEmpty().take(180))
        }
    }

    /** Only one operation at a time: protected by the same coroutine Mutex. */
    private suspend fun startLocked(app: Context) {
        if (shuttingDown || AdbSettings.stopped(app) || manuallyStopped(app)) return
        lastAttemptMs = SystemClock.elapsedRealtime()
        val dir = serverDirectory(app)
        val file = dir + "/base.apk"
        var verifiedShell = false
        var confirmedDigestMismatch = false
        try {
            ensureValidOwnership(app)
            refresh(app)
            if (state.value.serviceReady) return
            permissionEpoch.incrementAndGet()
            state.value = Status(starting = true,
                message = "Verifying ADB shell and extracting bundled server…")
            check(AdbEngine.status.value.connected && AdbTransport.isConnected &&
                AdbTransport.exec("id -u", 3_000).getOrNull()?.trim() == "2000") {
                "Connect authorized local ADB shell UID 2000 before starting Shizuku"
            }
            verifiedShell = true
            check(app.packageName.matches(Regex("[A-Za-z0-9_.]+"))) {
                "Invalid package name"
            }
            Log.i(TAG, "Verified UID 2000. Checking embedded server SHA-256.")
            val uri = "content://" + app.packageName + ".embedded-shizuku/embedded"
            val extraction = "mkdir -p " + dir + " && chmod 700 " + dir + " && " +
                "rm -f " + file + ".tmp && " +
                "content read --uri " + uri + " > " + file + ".tmp && chmod 400 " + file +
                ".tmp && mv -f " + file + ".tmp " + file +
                " && sha256sum " + file
            val digestResult = AdbTransport.exec(extraction, 55_000).getOrThrow()
            val digestReadback = AdaptiveFailureBudget.digestReadback(digestResult, SERVER_SHA256, file)
            confirmedDigestMismatch = digestReadback == AdaptiveFailureBudget.Companion.DigestReadback.MISMATCH
            check(digestReadback == AdaptiveFailureBudget.Companion.DigestReadback.VERIFIED) {
                "Shizuku payload checksum mismatch or extraction failed"
            }

            state.update { it.copy(message = "Preparing native Shizuku-Next starter…") }
            // The upstream native starter detaches the server, supplies the
            // hidden API flags, handles SELinux/cgroup checks and retries launch.
            // Calling app_process directly skipped that compatibility work.
            val starter = dir + "/libshizuku.so"
            val starterUri = "content://" + app.packageName +
                ".embedded-shizuku/starter"
            val prepare = "content read --uri " + starterUri + " > " + starter +
                " && chmod 700 " + starter + " && test -s " + starter +
                " && echo localadb_starter_ready"
            val ready = AdbTransport.exec(prepare, 60_000).getOrThrow()
            check(ready.lines().any { it.trim() == "localadb_starter_ready" }) {
                "Could not extract native Shizuku starter: " + ready.takeLast(180)
            }

            // The server's Java RishConfig.init() calls System.load() on
            // <dirname(base.apk)>/lib/<native ABI>/librish.so. The native
            // starter only launches the server; it does NOT copy this library.
            val native = ShizukuNativeLibraries.select(Build.SUPPORTED_ABIS.toList())
            val rishDir = dir + "/lib/" + native.serverAbi
            val rishFile = native.shellRishPath(dir)
            val rishUri = "content://" + app.packageName + ".embedded-shizuku/rish"
            state.update { it.copy(message = "Installing Shizuku Rish JNI library…") }
            val installRish = "mkdir -p " + rishDir + " && chmod 755 " + rishDir +
                " && content read --uri " + rishUri + " > " + rishFile +
                " && chmod 644 " + rishFile + " && test -s " + rishFile +
                " && echo localadb_rish_ready"
            val rishResult = AdbTransport.exec(installRish, 30_000).getOrThrow()
            check(rishResult.lines().any { it.trim() == "localadb_rish_ready" }) {
                "Could not install required Shizuku JNI library " + rishFile +
                    ": " + rishResult.takeLast(240)
            }
            Log.i(TAG, "Native Rish dependency ready")

            state.update { it.copy(message = "Launching Shizuku-Next native starter…") }
            Log.i(TAG, "Server digest verified; running native starter as a foreground shell command")
            // Shizuku-Next itself runs libshizuku.so as a shell command and
            // waits for that command to exit. Its NATIVE starter forks the
            // detached Java server. Backgrounding the starter a second time
            // hid its exit status and could leave our persistent shell waiting.
            val command = "LD_LIBRARY_PATH=" + dir + " " + starter +
                " --apk=" + file + " > " + dir + "/server.log 2>&1 < /dev/null; " +
                "localadb_rc=\$?; echo localadb_starter_exit:\$localadb_rc; " +
                "tail -n 20 " + dir + "/server.log 2>/dev/null"
            val startupOutput = AdbTransport.exec(command, 20_000).getOrThrow()
            Log.i(TAG, "Native starter completion received")
            check(startupOutput.lines().any {
                it.trim() == "localadb_starter_exit:0"
            }) {
                "Native Shizuku starter failed: " + startupOutput.takeLast(1100)
            }
            // The upstream starter may exit 0 even when its forked server
            // immediately dies (as on Android 17 when librish.so was missing).
            check(!startupOutput.contains("server was killed by signal", ignoreCase = true)) {
                "Shizuku child process crashed: " + startupOutput.takeLast(1100)
            }

            val beganWaiting = SystemClock.elapsedRealtime()
            val deadline = beganWaiting + 60_000
            var lastReport = -1
            while (SystemClock.elapsedRealtime() < deadline) {
                if (binderReady(app)) {
                    failureBudget.verifiedReady()
                    state.value = Status(serviceReady = true, shellUid = Process.SHELL_UID,
                        startDurationMs = (SystemClock.elapsedRealtime() - lastAttemptMs).coerceAtLeast(0),
                        message = "Bundled Shizuku server connected · UID 2000")
                    Log.i(TAG, "Native Shizuku Binder connected as UID 2000")
                    return
                }
                val seconds = ((SystemClock.elapsedRealtime() - beganWaiting) / 1000).toInt()
                if (seconds / 5 != lastReport) {
                    lastReport = seconds / 5
                    state.update { current ->
                        current.copy(message = "Waiting for Shizuku Binder (" +
                            seconds + "s / 60s)…")
                    }
                }
                delay(650)
            }
            error("Shizuku server did not deliver a working manager Binder after 60s")
        } catch (cancelled: CancellationException) {
            state.update { it.copy(starting = false,
                message = "Shizuku start was interrupted") }
            throw cancelled
        } catch (failure: Exception) {
            failureBudget.failed(SystemClock.elapsedRealtime(), confirmedDigestMismatch)
            val recovery = failureBudget.snapshot()
            // Do not inspect old shell output if ownership/UID verification failed.
            val detail = if (verifiedShell && AdbEngine.status.value.connected &&
                AdbTransport.isConnected) readFailureDiagnostics(dir, app.packageName) else ""
            val message = (failure.localizedMessage ?: "Shizuku startup failed").take(240)
            // Raw server output stays in the existing local, bounded diagnostics
            // card; logcat gets a bounded class/reason marker, never raw output.
            Log.e(TAG, "Shizuku startup failed (" + failure.javaClass.simpleName + ")")
            if (detail.isNotBlank()) Log.i(TAG, "Bounded startup diagnostics available in app")
            state.value = Status(message = message, diagnostics = detail,
                recoveryFailures = recovery.failures, integrityRetryBlocked = recovery.integrityBlocked,
                manuallyStopped = manuallyStopped(app))
        } finally {
            state.update { it.copy(starting = false) }
        }
    }

    private suspend fun readFailureDiagnostics(dir: String, packageName: String): String {
        // Bounded. Never execute or trust commands from the log content.
        return AdbTransport.exec(
            "echo '--- Shizuku server output ---'; tail -n 30 " +
                dir + "/server.log 2>/dev/null; " +
                "echo '--- startup metadata ---'; ls -lh " + dir +
                "/base.apk " + dir + "/libshizuku.so " +
                dir + "/lib/*/librish.so 2>/dev/null; " +
                "echo '--- server phases ---'; tail -n 30 " +
                "/storage/emulated/0/Android/media/" +
                packageName + "/starter.log 2>/dev/null; " +
                "echo '--- app data starter phases ---'; tail -n 20 " +
                "/storage/emulated/0/Android/data/" + packageName +
                "/files/starter.log 2>/dev/null",
            5_000
        ).getOrNull().orEmpty().takeLast(5000).trim()
    }

    /**
     * Existing upstream AIDL interface, pinned to this verified Binder object.
     * Never send a permission operation via a replacement/global cached proxy.
     */
    internal class PermissionAuthority internal constructor(
        internal val binder: IBinder,
        internal val service: IShizukuService,
        internal val epoch: Long,
    )

    internal fun permissionAuthority(context: Context): PermissionAuthority? = runCatching {
        ensureValidOwnership(context)
        val epoch = permissionEpoch.get()
        val binder = Shizuku.getBinder() ?: return@runCatching null
        if (!binder.pingBinder() || !Shizuku.pingBinder()) return@runCatching null
        val service = IShizukuService.Stub.asInterface(binder) ?: return@runCatching null
        // These are fresh privileged-side observations on the exact generated
        // AIDL interface, not cached Shizuku UI state.
        val uid = service.getUid()
        val version = service.getVersion()
        if (uid != Process.SHELL_UID || version < 13 ||
            !NativeShizukuLifecycle.binderVerified(true, uid, version)) return@runCatching null
        PermissionAuthority(binder, service, epoch).takeIf { authorityCurrent(context, it) }
    }.getOrNull()

    internal fun authorityCurrent(context: Context, authority: PermissionAuthority): Boolean = runCatching {
        ensureValidOwnership(context)
        authority.epoch == permissionEpoch.get() &&
            Shizuku.getBinder() === authority.binder && authority.binder.pingBinder()
    }.getOrDefault(false)

    private fun permissionRunning(context: Context): Boolean =
        !shuttingDown && !AdbSettings.stopped(context) && !manuallyStopped(context) &&
            !state.value.starting && !state.value.stopping

    /** One verified Binder for the whole read-only UI scan; no per-UID setup. */
    fun grantedBatch(context: Context, uids: Collection<Int>): Map<Int, Boolean?> {
        if (!state.value.serviceReady) return emptyMap()
        val candidates = uids.distinct()
        if (candidates.size > 4096) return emptyMap()
        val authority = permissionAuthority(context) ?: return emptyMap()
        val result = candidates.associateWith { uid ->
            if (uid < 0 || uid / 100_000 != Process.myUid() / 100_000 ||
                !NativeShizukuLifecycle.sameAndroidUser(uid, Process.myUid())) null
            else runCatching {
                when (NativeShizukuLifecycle.permissionReadback(authority.service.getFlagsForUid(uid, MASK_PERMISSION))) {
                    NativeShizukuLifecycle.PermissionReadback.ALLOWED -> true
                    NativeShizukuLifecycle.PermissionReadback.ASK,
                    NativeShizukuLifecycle.PermissionReadback.DENIED -> false
                    NativeShizukuLifecycle.PermissionReadback.UNKNOWN -> null
                }
            }.getOrNull()
        }
        // A changed Binder or manager invalidates the whole observation.
        return if (authorityCurrent(context, authority)) result else emptyMap()
    }

    /** Null means not verified, never interpret it as a denied Shizuku grant. */
    fun granted(context: Context, uid: Int): Boolean? = grantedBatch(context, listOf(uid))[uid]

    // Bound to the actual Binder at dialog creation and the actual package
    // snapshot. A replacement server requires a fresh user confirmation.
    internal class PermissionSelection internal constructor(
        val target: ShizukuPermissionTarget,
        internal val authority: PermissionAuthority,
        internal val ticket: ShizukuConsentTicket = ShizukuConsentTicket.manual(
            SystemClock.elapsedRealtime(), target.uid, authority.epoch),
    )

    suspend fun capturePermissionTarget(context: Context, packageName: String, uid: Int): Result<PermissionSelection> =
        withContext(Dispatchers.IO) {
            runCatching {
                check(state.value.serviceReady && permissionRunning(context)) { "Shizuku is unavailable." }
                val authority = checkNotNull(permissionAuthority(context)) { "Shizuku is unavailable." }
                val target = ShizukuPermissionTarget.capture(context, packageName, uid)
                check(authorityCurrent(context, authority) && permissionRunning(context)) {
                    "Shizuku changed. Reopen the permission prompt."
                }
                PermissionSelection(target, authority)
            }
        }

    suspend fun changeGrant(context: Context, selection: PermissionSelection, allow: Boolean): Result<Unit> =
        withContext(Dispatchers.IO) {
            permissionMutex.withLock {
                try {
                    ensureValidOwnership(context)
                    val target = selection.target
                    val authority = selection.authority
                    require(authorityCurrent(context, authority)) { "Shizuku changed. Reopen the permission prompt." }
                    require(selection.ticket.claim(SystemClock.elapsedRealtime(),
                        ShizukuConsentTicket.Binding(target.uid, 0, 0, authority.epoch)) ==
                        ShizukuConsentTicket.Claim.FRESH) { "Confirmation expired or already used. Reopen the permission prompt." }
                    val uid = authority.service.getUid()
                    val version = authority.service.getVersion()
                    check(uid == Process.SHELL_UID && version >= 13 &&
                        NativeShizukuLifecycle.binderVerified(true, uid, version)) {
                        "Shizuku no longer has verified shell UID 2000."
                    }
                    require(state.value.serviceReady && permissionRunning(context)) {
                        "Shizuku is stopping, restarting or unavailable."
                    }
                    // The selection was re-resolved from Android before the
                    // explicit confirmation dialog. Recheck immediately before
                    // the existing UID-scoped upstream transaction.
                    require(target.stillMatches(context)) { "App changed. Reopen the permission prompt." }
                    require(authorityCurrent(context, authority)) { "Shizuku connection changed. Try again." }
                    require(NativeShizukuLifecycle.permissionTargetObserved(target.uid, Process.myUid(),
                        authorityCurrent = true, singlePackage = true, packageMatches = true,
                        declared = true, identityMatches = true, explicitConsent = true,
                        running = permissionRunning(context))) { "Permission target could not be verified." }
                    currentCoroutineContext().ensureActive()
                    require(authorityCurrent(context, authority) && permissionRunning(context) &&
                        selection.ticket.stillFresh(SystemClock.elapsedRealtime())) {
                        "Shizuku or confirmation changed before the permission operation."
                    }
                    authority.service.updateFlagsForUid(target.uid, MASK_PERMISSION,
                        if (allow) FLAG_ALLOWED else FLAG_DENIED)
                    // Never claim a successful revoke on zero/conflicting bits,
                    // never repeat or rollback onto a different UID/Binder.
                    val verified = NativeShizukuLifecycle.permissionReadback(
                        authority.service.getFlagsForUid(target.uid, MASK_PERMISSION))
                    check(target.stillMatches(context) && authorityCurrent(context, authority) &&
                        permissionRunning(context)) { "App or Shizuku changed; refresh to check access." }
                    val expected = if (allow) NativeShizukuLifecycle.PermissionReadback.ALLOWED
                        else NativeShizukuLifecycle.PermissionReadback.DENIED
                    check(verified == expected) { "Shizuku did not confirm this exact permission change." }
                    Result.success(Unit)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    Result.failure(failure)
                }
            }
        }

    /** Reject an unverified protected prompt without ever granting or using a new Binder. */
    internal fun denyUnverifiedPermissionPrompt(context: Context, authority: PermissionAuthority,
                                               uid: Int, pid: Int, code: Int) {
        if (uid < 0 || uid / 100_000 != Process.myUid() / 100_000 || pid <= 0 || code < 0 ||
            !authorityCurrent(context, authority)) return
        runCatching {
            authority.service.dispatchPermissionConfirmationResult(uid, pid, code, Bundle().apply {
                putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, false)
                putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME, true)
            })
        }
    }

    /**
     * Reply solely to the existing protected manager intent on its original
     * verified Binder. A stale identity/lifecycle request can never allow.
     * Upstream checks the pending request UID/PID/code; no new grant endpoint.
     */
    internal fun answerPermissionPrompt(context: Context, authority: PermissionAuthority,
                                        target: ShizukuPermissionTarget, requestPid: Int,
                                        requestCode: Int, ticket: ShizukuConsentTicket,
                                        allow: Boolean, permanent: Boolean) {
        if (requestPid <= 0 || requestCode < 0 || !authorityCurrent(context, authority)) return
        val claim = ticket.claim(SystemClock.elapsedRealtime(),
            ShizukuConsentTicket.Binding(target.uid, requestPid, requestCode, authority.epoch))
        // A different or already answered request gets no second response.
        // An expired prompt can only deny the exact existing protected request.
        if (claim == ShizukuConsentTicket.Claim.DIFFERENT || claim == ShizukuConsentTicket.Claim.REPLAY) return
        val safeAllow = allow && claim == ShizukuConsentTicket.Claim.FRESH &&
            target.stillMatches(context) && permissionRunning(context) &&
            NativeShizukuLifecycle.permissionTargetObserved(target.uid, Process.myUid(),
                authorityCurrent = true, singlePackage = true, packageMatches = true,
                declared = true, identityMatches = true, explicitConsent = true, running = true)
        if (!authorityCurrent(context, authority)) return
        val confirmedAllow = safeAllow && ticket.stillFresh(SystemClock.elapsedRealtime()) &&
            permissionRunning(context)
        runCatching {
            authority.service.dispatchPermissionConfirmationResult(
                target.uid, requestPid, requestCode, Bundle().apply {
                    putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_ALLOWED, confirmedAllow)
                    putBoolean(ShizukuApiConstants.REQUEST_PERMISSION_REPLY_IS_ONETIME, !confirmedAllow || !permanent)
                })
        }
    }

    /**
     * Quit must stop the embedded server *before* AdbEngine closes its shell
     * connection, even if binder handoff previously failed.
     */
    @Synchronized fun resumeAfterQuit() {
        shuttingDown = false
    }

    suspend fun shutdown(context: Context) {
        LocalHelperDiagnostics.cancel()
        val previous = synchronized(this) {
            shuttingDown = true
            permissionEpoch.incrementAndGet()
            pendingStart = false // Quit must not retain a deferred explicit start.
            launch.also { it?.cancel(); launch = null }
        }
        val app = context.applicationContext
        val finished = withTimeoutOrNull(15_000L) {
            previous?.cancelAndJoin()
            mutex.withLock { stopLocked(app) }
            true
        } == true
        scope.cancel()
        val ready = binderReady(app)
        state.value = Status(serviceReady = ready,
            shellUid = if (ready) Process.SHELL_UID else null,
            manuallyStopped = manuallyStopped(app),
            message = if (ready || !finished) "Quit: Shizuku shutdown could not be confirmed."
                else "Stopped by Quit.")
        if (ready || !finished) Log.w(TAG, state.value.message)
    }
}
