package dev.n2k02.localadb

import kotlinx.coroutines.delay

/**
 * The bounded wait behind every background recovery, free of Android so that tests can run it.
 *
 * READY means one thing only: Shizuku itself answered. ADB alone is ADB_ONLY. A listener that is
 * still on its way is waited for, and only one that cannot come without the user ends the run.
 */
internal object RecoveryLoop {
    enum class Outcome { READY, ADB_ONLY, STOPPED, NO_ROUTE, GAVE_UP }

    /** OPEN: ADB can listen now. SOON: Wireless debugging is on its way. CLOSED: it is off and stays off. */
    enum class Route { OPEN, SOON, NO_WIFI, CLOSED }

    const val BINDER_GRACE_MS = 4_000L
    const val RETRY_EVERY_MS = 15_000L
    const val ROUTE_POLL_MS = 3_000L
    /** Right after a restart Android may still be switching debugging on by itself. */
    const val BOOT_SETTLE_MS = 45_000L
    const val CHECK_SETTLE_MS = 20_000L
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
        /** Turns Wireless debugging back on when allowed, then says whether ADB can listen. */
        suspend fun route(): Route
        /** True when this began the first connection attempt itself. */
        fun connect(): Boolean
        suspend fun retryAdb()
        fun startShizuku()
    }

    /** ADB can only listen on TCP/5555, or on Wireless debugging while Wi-Fi is connected. */
    fun route(tcpAllowed: Boolean, tcpListening: Boolean, wifi: Boolean, wireless: Boolean,
              restore: RestorePolicy.Decision): Route = when {
        (tcpAllowed && tcpListening) || (wifi && wireless) -> Route.OPEN
        !wifi -> Route.NO_WIFI
        restore == RestorePolicy.Decision.RESTORE || restore == RestorePolicy.Decision.RESTORE_LATER -> Route.SOON
        else -> Route.CLOSED
    }

    /** How long a missing listener is worth waiting for. The 15-minute check must stay cheap. */
    fun patience(route: Route, patient: Boolean): Long = when (route) {
        Route.OPEN -> 0L
        Route.SOON -> if (patient) Long.MAX_VALUE else CHECK_SETTLE_MS
        Route.NO_WIFI -> if (patient) Long.MAX_VALUE else 0L
        Route.CLOSED -> if (patient) BOOT_SETTLE_MS else 0L
    }

    suspend fun run(phone: Phone, budgetMs: Long, patient: Boolean, now: () -> Long): Outcome {
        val began = now()
        fun outOfTime() = now() - began >= budgetMs

        /** Null once ADB can listen or already answered; otherwise how the run ends. */
        suspend fun awaitRoute(): Outcome? {
            val since = now()
            while (true) {
                ended(phone)?.let { return it }
                if (phone.adbVerified()) return null
                val route = phone.route()
                if (route == Route.OPEN) return null
                if (outOfTime() || now() - since >= patience(route, patient))
                    return if (patient && route != Route.CLOSED) Outcome.GAVE_UP else Outcome.NO_ROUTE
                delay(ROUTE_POLL_MS)
            }
        }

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
            awaitRoute()?.let { return it }
            if (!phone.connect()) phone.retryAdb()
        }
        var nextRetry = now() + RETRY_EVERY_MS
        while (true) {
            ended(phone)?.let { return it }
            if (outOfTime()) return Outcome.GAVE_UP
            if (phone.adbVerified()) phone.startShizuku()
            else if (now() >= nextRetry) {
                awaitRoute()?.let { return it }
                if (!phone.adbVerified()) phone.retryAdb()
                nextRetry = now() + RETRY_EVERY_MS
            }
            delay(POLL_MS)
        }
    }

    private fun ended(phone: Phone): Outcome? = when {
        phone.stopped() -> Outcome.STOPPED
        phone.shizukuServing() -> Outcome.READY
        // The user stopped Shizuku, so a verified ADB is all there is to bring back.
        !phone.shizukuWanted() && phone.adbVerified() -> Outcome.ADB_ONLY
        else -> null
    }
}

/** When a background job may start, repeat and slow down. */
internal object AdbWorkerStartPolicy {
    const val BOOT_ATTEMPTS = 5

    /** Disabling periodic health monitoring must not disable boot startup. */
    fun shouldStart(bootRequest: Boolean, watchdogEnabled: Boolean): Boolean =
        bootRequest || watchdogEnabled

    /**
     * As in the other N2K02 apps, the switch opts back in after a restart, even after Quit.
     * An app update keeps things as they were: Quit stays Quit.
     */
    fun bootStarts(startOnBoot: Boolean, restarted: Boolean, quit: Boolean): Boolean =
        startOnBoot && (restarted || !quit)

    /** Only a run that ran out of time is worth repeating; the 15-minute check follows later. */
    fun tryBootAgain(outcome: RecoveryLoop.Outcome, earlierAttempts: Int): Boolean =
        outcome == RecoveryLoop.Outcome.GAVE_UP && earlierAttempts + 1 < BOOT_ATTEMPTS

    fun missesAfter(outcome: RecoveryLoop.Outcome, misses: Int): Int = when (outcome) {
        RecoveryLoop.Outcome.READY, RecoveryLoop.Outcome.ADB_ONLY -> 0
        RecoveryLoop.Outcome.GAVE_UP -> misses + 1
        // Ends soon, so it costs too little to slow down.
        RecoveryLoop.Outcome.NO_ROUTE, RecoveryLoop.Outcome.STOPPED -> misses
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

internal object RestorePolicy {
    enum class Decision { NOT_ENABLED, NOT_PAIRED, STOPPED, UNSUPPORTED, NO_PERMISSION, NO_WIFI, ALREADY_ON, USER_DISABLED, RESTORE_LATER, RESTORE }
    data class Input(
        val optedIn: Boolean, val paired: Boolean, val stopped: Boolean,
        val supported: Boolean, val permission: Boolean, val wifiConnected: Boolean,
        val wirelessEnabled: Boolean, val currentBoot: Int, val verifiedBoot: Int,
        val restoresThisBoot: Int = 0, val sinceLastRestoreMs: Long = Long.MAX_VALUE
    )
    /**
     * Android drops the setting while Wi-Fi is not settled yet. Six tries, each waiting 20 s longer
     * than the one before, cover the first five minutes; after that it is the user's off.
     */
    const val MAX_RESTORES = 6
    const val RESTORE_STEP_MS = 20_000L
    fun decide(i: Input): Decision = when {
        !i.optedIn -> Decision.NOT_ENABLED
        !i.paired -> Decision.NOT_PAIRED
        i.stopped -> Decision.STOPPED
        !i.supported -> Decision.UNSUPPORTED
        !i.permission -> Decision.NO_PERMISSION
        !i.wifiConnected -> Decision.NO_WIFI
        i.wirelessEnabled -> Decision.ALREADY_ON
        i.currentBoot < 0 || i.verifiedBoot < 0 || i.currentBoot == i.verifiedBoot -> Decision.USER_DISABLED
        i.restoresThisBoot >= MAX_RESTORES -> Decision.USER_DISABLED
        i.sinceLastRestoreMs < RESTORE_STEP_MS * i.restoresThisBoot -> Decision.RESTORE_LATER
        else -> Decision.RESTORE
    }
}
