package dev.n2k02.localadb

/**
 * Automatic pace of the background health check. A healthy connection is checked less and less,
 * down to once a minute; the first sign of trouble brings back the ten-second check.
 */
internal object HelperCheckPace {
    const val FIRST_MS = 10_000L
    const val SLOWEST_MS = 60_000L

    fun next(current: Long, healthy: Boolean): Long =
        if (healthy) (current * 2).coerceIn(FIRST_MS, SLOWEST_MS) else FIRST_MS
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
    ): Boolean = adbVerified && autoEnabled && !manuallyStopped && !busy &&
        !binderReady && elapsedMs >= MIN_RETRY_INTERVAL_MS

    /** A requested start waits for a verified ADB shell, and only for one. */
    fun keepPendingStart(wanted: Boolean, adbReady: Boolean): Boolean = wanted && !adbReady
}
