package dev.n2k02.localadb

import java.util.concurrent.atomic.AtomicReference

/** Process-local scheduling state only. No authorization or persistent grant. */
internal class AdaptiveFailureBudget {
    data class Snapshot(val failures: Int = 0, val lastFailureMs: Long = -1,
                        val integrityBlocked: Boolean = false, val launchUncertain: Boolean = false)
    private val empty = Snapshot()
    private val state = AtomicReference(empty)

    fun snapshot(): Snapshot = state.get()

    fun failed(nowMs: Long, confirmedIntegrityMismatch: Boolean, launchUncertain: Boolean = false) {
        state.updateAndGet { old -> Snapshot((old.failures + 1).coerceAtMost(8),
            nowMs.coerceAtLeast(0), old.integrityBlocked || confirmedIntegrityMismatch,
            old.launchUncertain || launchUncertain) }
    }

    /** Only actual verified Binder readiness resets the cumulative penalty. */
    fun verifiedReady() {
        if (state.get() != empty) state.set(empty)
    }

    /** Explicit user action bypasses the integrity stop, not the accumulated
     * automatic penalty. The existing checksum is still checked on retry. */
    fun explicitRetry(afterStop: Boolean = false) {
        state.updateAndGet { old -> old.copy(integrityBlocked = false,
            launchUncertain = old.launchUncertain && !afterStop) }
    }

    /** Exact previous-generation shutdown proof clears uncertainty only.
     * Automatic recovery must not bypass an integrity block or erase backoff. */
    fun confirmedStopped() {
        state.updateAndGet { old -> old.copy(launchUncertain = false) }
    }

    fun elapsedMs(nowMs: Long, lastAttemptMs: Long): Long {
        val last = maxOf(if (lastAttemptMs > 0) lastAttemptMs else -1, state.get().lastFailureMs)
        return if (last < 0) Long.MAX_VALUE else (nowMs.coerceAtLeast(last) - last)
    }

    fun remainingMs(nowMs: Long, lastAttemptMs: Long): Long =
        (NativeShizukuLifecycle.retryDelayMs(snapshot().failures) -
            elapsedMs(nowMs, lastAttemptMs)).coerceAtLeast(0)

    companion object {
        enum class DigestReadback { VERIFIED, MISMATCH, UNAVAILABLE }

        /** One syntactically valid exact-path digest only. A missing, duplicate,
         * unrelated or malformed summary is not verified and is not evidence
         * of definite corruption. */
        fun digestReadback(output: String, expected: String, path: String): DigestReadback {
            val digests = output.lineSequence().map { it.trim() }.mapNotNull { line ->
                val digest = line.substringBefore(' ')
                if (digest.length == 64 && digest.all { it in '0'..'9' || it in 'a'..'f' } &&
                    line.substringAfter(' ', "").trim() == path) digest else null
            }.take(2).toList()
            return if (digests.size != 1) DigestReadback.UNAVAILABLE
                else if (digests.single() == expected) DigestReadback.VERIFIED
                else DigestReadback.MISMATCH
        }
    }
}
