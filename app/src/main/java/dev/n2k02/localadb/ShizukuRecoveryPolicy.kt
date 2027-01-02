package dev.n2k02.localadb

/**
 * Automatic pace of the background health check. A healthy connection is checked less and less,
 * down to once a minute; the first sign of trouble brings back the ten-second check.
 */
internal object HelperCheckPace {
    const val FIRST_MS = 10_000L
    const val SLOWEST_MS = 60_000L

    fun next(current: Long, healthy: Boolean): Long =
        NativeShizukuLifecycle.healthPace(current, healthy)
}

/** Pure lifecycle policy: a deliberate Stop always wins over automatic recovery. */
internal object ShizukuRecoveryPolicy {
    const val MIN_RETRY_INTERVAL_MS = 90_000L

    fun shouldRecover(
        adbVerified: Boolean,
        autoEnabled: Boolean,
        manuallyStopped: Boolean,
        busy: Boolean,
        binderReady: Boolean,
        elapsedMs: Long,
        failedAttempts: Int = 0,
    ): Boolean = elapsedMs >= NativeShizukuLifecycle.retryDelayMs(failedAttempts) &&
        NativeShizukuLifecycle.shouldRecover(adbVerified, autoEnabled, manuallyStopped,
            busy, binderReady, elapsedMs)

    enum class DeferredAction { NONE, START, RESTART }

    /** Explicit work may bypass auto-start/backoff, never Stop or the verified-shell gate. */
    fun deferredAction(restart: Boolean, start: Boolean, stopped: Boolean, adbReady: Boolean, busy: Boolean): DeferredAction = when {
        stopped || !adbReady || busy -> DeferredAction.NONE
        restart -> DeferredAction.RESTART
        start -> DeferredAction.START
        else -> DeferredAction.NONE
    }

    /** A requested start waits for a verified ADB shell, and only for one. */
    fun keepPendingStart(wanted: Boolean, adbReady: Boolean): Boolean = NativeShizukuLifecycle.keepPending(wanted, adbReady)
}
