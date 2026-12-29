package dev.n2k02.localadb

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.n2k02.adb.core.AdbCore
import dev.n2k02.adb.core.AdbNetworkAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Brings ADB and Shizuku back while nobody has LocalAdb open.
 *
 * Android freezes a background process seconds after its last job ends. Starting the
 * connection and returning therefore leaves it half made until the user opens the app, so a
 * worker must stay in [run] until Shizuku really answers. [RecoveryLoop] bounds each run.
 */
internal object UnattendedRecovery {
    const val BUDGET_MS = 150_000L
    const val CHECK_BUDGET_MS = 60_000L

    private val single = Mutex()

    /** [patient] after a restart or on the user's word: a listener that is late is waited for. */
    suspend fun run(context: Context, budgetMs: Long, askedByUser: Boolean = false,
                    patient: Boolean = askedByUser): RecoveryLoop.Outcome {
        val phone = AndroidPhone(context.applicationContext, askedByUser)
        return single.withLock {
            RecoveryLoop.run(phone, budgetMs, patient) { SystemClock.elapsedRealtime() }
        }
    }

    private class AndroidPhone(private val app: Context, private val asked: Boolean) : RecoveryLoop.Phone {
        override fun stopped() = AdbSettings.stopped(app) ||
            (!asked && !AdbSettings.backgroundRecoveryAllowed(app))
        override fun shizukuWanted() = !NativeShizukuManager.manuallyStopped(app) &&
            (asked || NativeShizukuManager.autostart(app))
        override fun shizukuServing() = NativeShizukuManager.serving(app)
        override fun adbVerified() = AdbTransport.isConnected
        override suspend fun adbAnswers() =
            AdbTransport.isConnected && AdbTransport.exec("id -u", 3_000).getOrNull()?.trim() == "2000"
        override suspend fun route() = withContext(Dispatchers.IO) {
            if (!AdbNetworkAccess.granted(app)) return@withContext RecoveryLoop.Route.CLOSED
            val restore = AdbEngine.restoreAfterReboot(app)
            val tcpAllowed = AdbSettings.get(app, AdbSettings.Option.TCP_5555)
            RecoveryLoop.route(
                tcpAllowed = tcpAllowed,
                tcpListening = tcpAllowed && AdbCore.localListenerAvailable(),
                wifi = AdbEngine.onWifi(app),
                wireless = runCatching {
                    Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0) == 1
                }.getOrDefault(false),
                restore = restore,
            )
        }
        override fun connect() = AdbEngine.start(app)
        override suspend fun retryAdb() {
            val adb = SharedAdbHostAdapter.core(app)
            if (!AdbdRestartGuard.mayRetry(adb.state.value.connected, shizukuServing()) ||
                adb.retry(auto = true)) return
            // Discovery reports a port once. When that attempt failed, only this tries it again.
            adb.state.value.connectionPort?.let { if (!adb.state.value.connected) adb.connectTls(it) }
        }
        override fun startShizuku() = NativeShizukuManager.maybeRecover(app)
    }
}
