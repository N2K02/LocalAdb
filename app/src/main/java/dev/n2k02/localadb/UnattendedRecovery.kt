package dev.n2k02.localadb

import android.content.Context
import android.os.SystemClock
import android.provider.Settings
import dev.n2k02.adb.core.AdbCore
import dev.n2k02.adb.core.AdbNetworkAccess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Brings ADB and Shizuku back while nobody has LocalAdb open.
 *
 * Android freezes a background process seconds after its last job ends. Starting the
 * connection and returning therefore leaves it half made until the user opens the app, so a
 * worker must stay in [run] until Shizuku really answers. Each run is bounded, and it ends
 * at once when Shizuku already answers or when no ADB listener can exist.
 */
internal object UnattendedRecovery {
    enum class Outcome { READY, STOPPED, NO_ROUTE, GAVE_UP }

    const val BUDGET_MS = 150_000L
    const val CHECK_BUDGET_MS = 60_000L
    const val BINDER_GRACE_MS = 4_000L
    const val RETRY_EVERY_MS = 15_000L
    private const val POLL_MS = 1_000L

    /** What the loop needs from the phone; tests supply their own. */
    interface Phone {
        /** Quit, or background starts are off. */
        fun stopped(): Boolean
        fun shizukuWanted(): Boolean
        fun shizukuServing(): Boolean
        fun adbVerified(): Boolean
        /** Asks the shell itself; a remembered connection may have died while frozen. */
        suspend fun adbAnswers(): Boolean
        /** Turns Wireless debugging back on when allowed, then says whether ADB can listen at all. */
        suspend fun routeExists(): Boolean
        /** True when this began the first connection attempt itself. */
        fun connect(): Boolean
        suspend fun retryAdb()
        fun startShizuku()
    }

    private val single = Mutex()

    suspend fun run(context: Context, budgetMs: Long, askedByUser: Boolean = false): Outcome {
        val phone = AndroidPhone(context.applicationContext, askedByUser)
        return single.withLock { recover(phone, budgetMs) { SystemClock.elapsedRealtime() } }
    }

    internal suspend fun recover(phone: Phone, budgetMs: Long, now: () -> Long): Outcome {
        val began = now()
        // A living server hands a new process its Binder a moment after the process starts.
        // Going over ADB before that would replace a healthy server and cut off its clients.
        while (phone.shizukuWanted() && now() - began < BINDER_GRACE_MS) {
            if (phone.stopped()) return Outcome.STOPPED
            if (phone.shizukuServing()) return Outcome.READY
            delay(POLL_MS)
        }
        if (phone.stopped()) return Outcome.STOPPED
        if (phone.adbAnswers()) phone.connect()
        else {
            if (!phone.routeExists()) return Outcome.NO_ROUTE
            if (!phone.connect()) phone.retryAdb()
        }
        var nextRetry = now() + RETRY_EVERY_MS
        while (true) {
            if (phone.stopped()) return Outcome.STOPPED
            if (done(phone)) return Outcome.READY
            if (now() - began >= budgetMs) return Outcome.GAVE_UP
            if (phone.adbVerified()) phone.startShizuku()
            else if (now() >= nextRetry) {
                if (!phone.routeExists()) return Outcome.NO_ROUTE
                phone.retryAdb()
                nextRetry = now() + RETRY_EVERY_MS
            }
            delay(POLL_MS)
        }
    }

    private fun done(phone: Phone) =
        if (phone.shizukuWanted()) phone.shizukuServing() else phone.adbVerified()

    /** ADB can only listen on TCP/5555, or on Wireless debugging while Wi-Fi is connected. */
    fun canListen(tcpAllowed: Boolean, tcpListening: Boolean, wifi: Boolean, wireless: Boolean) =
        (tcpAllowed && tcpListening) || (wifi && wireless)

    private class AndroidPhone(private val app: Context, private val asked: Boolean) : Phone {
        override fun stopped() = AdbSettings.stopped(app) ||
            (!asked && !AdbSettings.backgroundRecoveryAllowed(app))
        override fun shizukuWanted() = !NativeShizukuManager.manuallyStopped(app) &&
            (asked || NativeShizukuManager.autostart(app))
        override fun shizukuServing() = NativeShizukuManager.serving(app)
        override fun adbVerified() = AdbTransport.isConnected
        override suspend fun adbAnswers() =
            AdbTransport.isConnected && AdbTransport.exec("id -u", 3_000).getOrNull()?.trim() == "2000"
        override suspend fun routeExists() = withContext(Dispatchers.IO) {
            if (!AdbNetworkAccess.granted(app)) return@withContext false
            AdbEngine.restoreAfterReboot(app)
            val tcpAllowed = AdbSettings.get(app, AdbSettings.Option.TCP_5555)
            canListen(
                tcpAllowed = tcpAllowed,
                tcpListening = tcpAllowed && AdbCore.localListenerAvailable(),
                wifi = AdbEngine.onWifi(app),
                wireless = runCatching {
                    Settings.Global.getInt(app.contentResolver, "adb_wifi_enabled", 0) == 1
                }.getOrDefault(false),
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

/**
 * Pace of the 15-minute check while it keeps failing although ADB could listen, for example after
 * Android forgot the pairing: the first four run, then one in eight, so a phone that needs the
 * user does not spend its battery searching.
 */
internal object MissedRecovery {
    fun due(misses: Int): Boolean = misses < 4 || misses % 8 == 0
}
