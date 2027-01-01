package dev.n2k02.localadb

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Original Rust scalar lifecycle policy. Existing Android owner/permission,
 * authenticated UID-2000 transport, Binder and user approval checks remain
 * authoritative. No native code opens a shell, grants or launches anything.
 */
internal object NativeShizukuLifecycle {
    private const val INVALID = Long.MIN_VALUE
    internal const val RECOVER = 1
    internal const val PENDING = 2
    internal const val PACE = 3
    internal const val QUEUE_START = 4
    internal const val BINDER_READY = 5
    internal const val ADB_RETRY = 6
    internal const val SAME_ANDROID_USER = 7
    internal const val PERMISSION_READBACK = 8
    internal const val PERMISSION_TARGET = 9
    internal const val RETRY_DELAY = 10
    internal const val RECOVERY_POLL = 11
    internal const val CONSENT_FRESH = 12
    internal const val CONSENT_MAX_AGE_MS = 300_000L
    internal const val RECOVERY_ROUTE = 15
    internal const val ROUTE_PATIENCE = 16
    internal const val MISSED_RECOVERY_DUE = 17

    private val used = AtomicBoolean(false)
    @Volatile private var enabled = try {
        System.loadLibrary("localadb_shizuku_lifecycle")
        true
    } catch (_: LinkageError) {
        false
    } catch (_: SecurityException) {
        false
    }
    val backendLabel: String
        get() = if (enabled && used.get()) "Rust lifecycle policy"
            else "Kotlin lifecycle policy"
    internal val nativeAvailableForTesting: Boolean get() = enabled && used.get()
    @JvmStatic private external fun nativeEvaluate(op: Int, flags: Int, a: Long, b: Long): Long

    fun shellSnapshot(current: Boolean, granted: Long, denied: Long): Long? = try {
        if (!enabled) null else nativeEvaluate(14, if (current) 1 else 0, granted, denied)
            .takeIf { it in 0L..0xfffffL }
    } catch (_: LinkageError) {
        null
    }

    private fun bit(flags: Int, index: Int) = flags and (1 shl index) != 0
    private fun mask(value: Boolean, index: Int): Int = if (value) 1 shl index else 0

    // Exact Kotlin fallback follows the same valid-input contract. Unrecognized
    // results or missing JNI may not authorize anything or change platform gates.
    internal fun fallback(op: Int, flags: Int, a: Long = 0, b: Long = 0): Long {
        fun Boolean.number() = if (this) 1L else 0L
        val nonnegativeInt = 0L..Int.MAX_VALUE.toLong()
        return when {
            op == RECOVER && flags and 31.inv() == 0 && a >= 0 && b == 0L ->
                (bit(flags, 0) && bit(flags, 1) && !bit(flags, 2) &&
                    !bit(flags, 3) && !bit(flags, 4) && a >= 90_000L).number()
            op == PENDING && flags and 3.inv() == 0 && a == 0L && b == 0L ->
                (bit(flags, 0) && !bit(flags, 1)).number()
            op == PACE && flags and 1.inv() == 0 && a >= 0 && b == 0L ->
                if (bit(flags, 0)) (a.coerceAtMost(60_000L) * 2).coerceIn(10_000L, 60_000L)
                else 10_000L
            op == QUEUE_START && flags and 15.inv() == 0 && a == 0L && b == 0L ->
                when {
                    !bit(flags, 0) && (!bit(flags, 1) || bit(flags, 2)) -> 0L
                    !bit(flags, 0) && bit(flags, 3) -> 1L
                    else -> 2L
                }
            op == BINDER_READY && flags and 1.inv() == 0 &&
                a in nonnegativeInt && b in nonnegativeInt ->
                (bit(flags, 0) && a == 2000L && b >= 13L).number()
            op == ADB_RETRY && flags and 3.inv() == 0 && a == 0L && b == 0L ->
                (!(bit(flags, 0) && bit(flags, 1))).number()
            op == SAME_ANDROID_USER && flags == 0 &&
                a in nonnegativeInt && b in nonnegativeInt ->
                (a / 100_000 == b / 100_000).number()
            op == PERMISSION_READBACK && flags == 0 && b == 0L -> when (a) {
                0L -> 0L
                2L -> 1L
                4L -> 2L
                else -> INVALID
            }
            op == PERMISSION_TARGET && flags and 127.inv() == 0 &&
                a in nonnegativeInt && b in nonnegativeInt ->
                (flags == 127 && a / 100_000 == b / 100_000).number()
            op == RETRY_DELAY && flags == 0 && a in 0L..8L && b == 0L -> when (a) {
                0L, 1L -> 90_000L
                2L -> 180_000L
                3L -> 360_000L
                4L -> 720_000L
                else -> 900_000L
            }
            op == RECOVERY_POLL && flags and 1.inv() == 0 && a in 0L..8L && b >= 0 ->
                if (bit(flags, 0)) 60_000L else if (a < 2) 10_000L else b.coerceIn(10_000L, 60_000L)
            op == CONSENT_FRESH && flags == 0 && a >= 0 && b >= a ->
                (b - a <= CONSENT_MAX_AGE_MS).number()
            op == RECOVERY_ROUTE && flags and 31.inv() == 0 && a == 0L && b == 0L ->
                when {
                    bit(flags, 0) && bit(flags, 1) || bit(flags, 2) && bit(flags, 3) -> 0L
                    !bit(flags, 2) -> 2L
                    bit(flags, 4) -> 1L
                    else -> 3L
                }
            op == ROUTE_PATIENCE && flags and 1.inv() == 0 && a in 0L..3L && b == 0L ->
                when (a) {
                    1L -> if (bit(flags, 0)) Long.MAX_VALUE else 20_000L
                    2L -> if (bit(flags, 0)) Long.MAX_VALUE else 0L
                    3L -> if (bit(flags, 0)) 45_000L else 0L
                    else -> 0L
                }
            op == MISSED_RECOVERY_DUE && flags == 0 &&
                a in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong() && b == 0L ->
                (a < 4 || a % 8 == 0L).number()
            else -> INVALID
        }
    }

    private fun evaluate(op: Int, flags: Int, a: Long = 0, b: Long = 0): Long {
        val expected = fallback(op, flags, a, b)
        if (!enabled) return expected
        return try {
            val native = nativeEvaluate(op, flags, a, b)
            if (native == expected) {
                if (!used.get()) used.set(true)
                native
            } else {
                // Early staged migration is shadow-protected: any discrepancy
                // disables this process's native policy. Kotlin remains exact.
                enabled = false
                expected
            }
        } catch (_: LinkageError) {
            enabled = false
            expected
        } catch (_: SecurityException) {
            enabled = false
            expected
        }
    }

    internal fun evaluateForTesting(op: Int, flags: Int, a: Long = 0, b: Long = 0): Long =
        evaluate(op, flags, a, b)

    fun shouldRecover(adbVerified: Boolean, auto: Boolean, stopped: Boolean,
                      busy: Boolean, binderReady: Boolean, elapsedMs: Long): Boolean =
        evaluate(RECOVER, mask(adbVerified, 0) or mask(auto, 1) or mask(stopped, 2) or mask(busy, 3) or mask(binderReady, 4), elapsedMs) == 1L

    fun keepPending(wanted: Boolean, adbReady: Boolean): Boolean =
        evaluate(PENDING, mask(wanted, 0) or mask(adbReady, 1)) == 1L

    fun healthPace(current: Long, healthy: Boolean): Long =
        evaluate(PACE, mask(healthy, 0), current.coerceAtLeast(0))

    enum class QueuePlan { PAUSED, BUSY, QUEUE }
    fun queuePlan(wanted: Boolean, auto: Boolean, stopped: Boolean, busy: Boolean): QueuePlan =
        when (evaluate(QUEUE_START, mask(wanted, 0) or mask(auto, 1) or mask(stopped, 2) or mask(busy, 3))) {
            2L -> QueuePlan.QUEUE
            1L -> QueuePlan.BUSY
            else -> QueuePlan.PAUSED
        }

    fun binderVerified(ping: Boolean, uid: Int, version: Int): Boolean =
        evaluate(BINDER_READY, mask(ping, 0), uid.toLong(), version.toLong()) == 1L

    fun permitAdbRetry(verified: Boolean, serving: Boolean): Boolean =
        evaluate(ADB_RETRY, mask(verified, 0) or mask(serving, 1)) == 1L

    fun sameAndroidUser(uid: Int, ownUid: Int): Boolean =
        evaluate(SAME_ANDROID_USER, 0, uid.toLong(), ownUid.toLong()) == 1L

    enum class PermissionReadback { ASK, ALLOWED, DENIED, UNKNOWN }
    fun permissionReadback(raw: Int): PermissionReadback =
        when (evaluate(PERMISSION_READBACK, 0, raw.toLong())) {
            0L -> PermissionReadback.ASK
            1L -> PermissionReadback.ALLOWED
            2L -> PermissionReadback.DENIED
            else -> PermissionReadback.UNKNOWN
        }

    // Actual platform identity, Binder, user consent and lifecycle checks
    // remain authoritative; the Rust predicate is an additional fail-closed
    // observational gate, not a grant API or persistent permission registry.
    fun permissionTargetObserved(uid: Int, ownUid: Int, authorityCurrent: Boolean,
                                 singlePackage: Boolean, packageMatches: Boolean,
                                 declared: Boolean, identityMatches: Boolean,
                                 explicitConsent: Boolean, running: Boolean): Boolean =
        evaluate(PERMISSION_TARGET, mask(authorityCurrent, 0) or mask(singlePackage, 1) or
            mask(packageMatches, 2) or mask(declared, 3) or mask(identityMatches, 4) or
            mask(explicitConsent, 5) or mask(running, 6), uid.toLong(), ownUid.toLong()) == 1L


    fun retryDelayMs(failures: Int): Long =
        evaluate(RETRY_DELAY, 0, failures.coerceIn(0, 8).toLong())

    fun recoveryPollMs(failures: Int, remainingMs: Long, paused: Boolean): Long =
        evaluate(RECOVERY_POLL, mask(paused, 0), failures.coerceIn(0, 8).toLong(),
            remainingMs.coerceAtLeast(0))
    fun consentFresh(createdMs: Long, nowMs: Long): Boolean =
        evaluate(CONSENT_FRESH, 0, createdMs, nowMs) == 1L

    fun recoveryRoute(tcpAllowed: Boolean, tcpListening: Boolean, wifi: Boolean,
                      wireless: Boolean, restorePending: Boolean): RecoveryLoop.Route =
        when (evaluate(RECOVERY_ROUTE, mask(tcpAllowed, 0) or mask(tcpListening, 1) or
            mask(wifi, 2) or mask(wireless, 3) or mask(restorePending, 4))) {
            0L -> RecoveryLoop.Route.OPEN
            1L -> RecoveryLoop.Route.SOON
            2L -> RecoveryLoop.Route.NO_WIFI
            else -> RecoveryLoop.Route.CLOSED
        }

    fun routePatience(route: RecoveryLoop.Route, patient: Boolean): Long =
        evaluate(ROUTE_PATIENCE, mask(patient, 0), when (route) {
            RecoveryLoop.Route.OPEN -> 0L
            RecoveryLoop.Route.SOON -> 1L
            RecoveryLoop.Route.NO_WIFI -> 2L
            RecoveryLoop.Route.CLOSED -> 3L
        })

    fun missedRecoveryDue(misses: Int): Boolean =
        evaluate(MISSED_RECOVERY_DUE, 0, misses.toLong()) == 1L
}
