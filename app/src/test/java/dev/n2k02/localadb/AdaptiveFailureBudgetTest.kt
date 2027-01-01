package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AdaptiveFailureBudgetTest {
    @Test fun firstRetryPreservedThenBoundedEscalation() {
        val expected = listOf(90_000L, 90_000L, 180_000L, 360_000L, 720_000L,
            900_000L, 900_000L, 900_000L, 900_000L)
        expected.forEachIndexed { count, delay ->
            assertEquals(delay, NativeShizukuLifecycle.retryDelayMs(count))
            assertFalse(ShizukuRecoveryPolicy.shouldRecover(true, true, false, false, false,
                delay - 1, count))
            assertTrue(ShizukuRecoveryPolicy.shouldRecover(true, true, false, false, false,
                delay, count))
            assertFalse(ShizukuRecoveryPolicy.shouldRecover(true, true, true, false, false,
                Long.MAX_VALUE, count))
            assertFalse(ShizukuRecoveryPolicy.shouldRecover(false, true, false, false, false,
                Long.MAX_VALUE, count))
        }
    }

    @Test fun verifiedBinderResetsAndExplicitRetryNeverClearsAutomaticPenalty() {
        val budget = AdaptiveFailureBudget()
        // No attempt yet: first verified transport can start immediately.
        assertEquals(0L, budget.remainingMs(10, 0))
        budget.failed(100_000, false)
        budget.failed(200_000, true)
        assertEquals(2, budget.snapshot().failures)
        assertTrue(budget.snapshot().integrityBlocked)
        assertEquals(180_000L, budget.remainingMs(200_000, 100_000))
        budget.explicitRetry()
        assertFalse(budget.snapshot().integrityBlocked)
        assertEquals(2, budget.snapshot().failures)
        // A slow failed launch starts the backoff at its completion; no instant retry.
        assertEquals(180_000L, budget.remainingMs(200_000, 100_000))
        budget.verifiedReady()
        assertEquals(0, budget.snapshot().failures)
        assertFalse(budget.snapshot().integrityBlocked)
        val oldClock = budget.elapsedMs(100, 200)
        assertEquals(0L, oldClock)
        repeat(20) { budget.failed(300_000, false) }
        assertEquals(8, budget.snapshot().failures)
        assertEquals(900_000L, budget.remainingMs(300_000, 200_000))
    }

    @Test fun onlyExactUnambiguousPayloadSummaryCanVerifyOrBlockDigestRetry() {
        val expected = "a".repeat(64)
        val wrong = "b".repeat(64)
        val payload = "/data/local/tmp/dev.test-app/base.apk"
        // Direct enum references keep all malformed cases explicit.
        fun observe(output: String) = AdaptiveFailureBudget.digestReadback(output, expected, payload)
        assertEquals(AdaptiveFailureBudget.Companion.DigestReadback.VERIFIED, observe("$expected  $payload\n"))
        assertEquals(AdaptiveFailureBudget.Companion.DigestReadback.MISMATCH, observe("$wrong $payload"))
        assertEquals(AdaptiveFailureBudget.Companion.DigestReadback.UNAVAILABLE, observe("extract failed"))
        assertEquals(AdaptiveFailureBudget.Companion.DigestReadback.UNAVAILABLE, observe("$expected /unrelated"))
        assertEquals(AdaptiveFailureBudget.Companion.DigestReadback.UNAVAILABLE,
            observe("$expected $payload\n$wrong $payload"))
    }

    @Test fun ambiguousLaunchRequiresProvedStopOrVerifiedBinder() {
        val budget = AdaptiveFailureBudget()
        budget.failed(5, false, true)
        assertTrue(budget.snapshot().launchUncertain)
        budget.explicitRetry()
        assertTrue(budget.snapshot().launchUncertain)
        budget.confirmedStopped()
        assertFalse(budget.snapshot().launchUncertain)
        assertEquals(1, budget.snapshot().failures)
        budget.failed(6, true, true)
        budget.confirmedStopped()
        assertTrue(budget.snapshot().integrityBlocked)
        assertFalse(budget.snapshot().launchUncertain)
        assertEquals(2, budget.snapshot().failures)
        budget.failed(6, false, true)
        budget.verifiedReady()
        assertFalse(budget.snapshot().launchUncertain)
    }

    @Test fun droppedLaunchCanRecoverOnlyAfterBackoffAndConfirmedStop() {
        val budget = AdaptiveFailureBudget()
        budget.failed(100_000, false, true)
        assertFalse(ShizukuRecoveryPolicy.shouldRecover(false, true, false, false, false,
            budget.elapsedMs(200_000, 100_000), budget.snapshot().failures))
        assertFalse(ShizukuRecoveryPolicy.shouldRecover(true, true, false, false, false,
            budget.elapsedMs(189_999, 100_000), budget.snapshot().failures))
        assertTrue(ShizukuRecoveryPolicy.shouldRecover(true, true, false, false, false,
            budget.elapsedMs(190_000, 100_000), budget.snapshot().failures))
        assertTrue(budget.snapshot().launchUncertain)
        val proof = ShizukuSupervisorPlan.stoppedProof(
            ShizukuSupervisorPlan.CancelProof.MAY_HAVE_STARTED, false, false, 1, 1, false)
        assertFalse(proof)
        assertTrue(budget.snapshot().launchUncertain)
        assertTrue(ShizukuSupervisorPlan.stoppedProof(
            ShizukuSupervisorPlan.CancelProof.MAY_HAVE_STARTED, false, false, 1, 1, true))
        budget.confirmedStopped()
        assertFalse(budget.snapshot().launchUncertain)
        assertEquals(1, budget.snapshot().failures)
        budget.verifiedReady()
        assertEquals(0, budget.snapshot().failures)
    }

    @Test fun oneHourPersistentFailureSimulationCountsAttemptsAndHelperPolls() {
        data class Count(val wakes: Int, val attempts: Int)
        fun run(adaptive: Boolean): Count {
            val budget = AdaptiveFailureBudget()
            var now = 0L
            var last = -1L
            var wakes = 0
            var attempts = 0
            while (now < 3_600_000L) {
                wakes++
                val failed = budget.snapshot().failures
                val elapsed = if (last < 0) Long.MAX_VALUE else budget.elapsedMs(now, last)
                val due = if (adaptive) ShizukuRecoveryPolicy.shouldRecover(true, true, false, false, false, elapsed, failed)
                    else elapsed >= 90_000L
                if (due) {
                    attempts++
                    last = now
                    budget.failed(now, false)
                }
                now += if (adaptive) NativeShizukuLifecycle.recoveryPollMs(budget.snapshot().failures,
                    budget.remainingMs(now, last), false) else 10_000L
            }
            return Count(wakes, attempts)
        }
        val before = run(false)
        val after = run(true)
        assertEquals(Count(360, 40), before)
        assertTrue(after.attempts < before.attempts)
        assertTrue(after.wakes < before.wakes)
        println("One-hour synthetic persistent failure: helper poll wakeups ${before.wakes} -> ${after.wakes}; " +
            "restart attempts ${before.attempts} -> ${after.attempts}. Simulation, not device battery.")
        assertEquals(60_000L, NativeShizukuLifecycle.recoveryPollMs(2, 900_000, false))
        assertEquals(10_000L, NativeShizukuLifecycle.recoveryPollMs(1, 90_000, false))
        assertEquals(60_000L, NativeShizukuLifecycle.recoveryPollMs(0, 0, true))
    }

    @Test fun actualControllerKeepsVerifiedStartupStopAndOneProbePerWatchdogTick() {
        val path = listOf(File("src/main/java/dev/n2k02/localadb"),
            File("app/src/main/java/dev/n2k02/localadb")).first { it.isDirectory }
        val manager = path.resolve("NativeShizukuManager.kt").readText()
        val engine = path.resolve("AdbEngine.kt").readText()
        assertTrue(manager.contains("if (ready && !manuallyStopped(context) && !state.value.stopping) failureBudget.verifiedReady()"))
        assertTrue(manager.contains("if (recovery.integrityBlocked) return"))
        assertFalse(manager.contains("if (recovery.integrityBlocked || recovery.launchUncertain) return"))
        val start = manager.substringAfter("private suspend fun startLocked(")
        assertTrue(start.indexOf("stopLocked(app, restarting = true, automaticRecovery = true)") in
            0 until start.indexOf("ShizukuSupervisorPlan.prepareDirectories"))
        assertTrue(start.indexOf("saveSupervisorGeneration(app, generation)") <
            start.indexOf("uncertainLaunch = true", start.indexOf("saveSupervisorGeneration(app, generation)")))
        val stop = manager.substringAfter("private suspend fun stopLocked(").substringBefore("private suspend fun startLocked(")
        val confirmed = stop.substringAfter("if (ready || !cancellationConfirmed)").substringAfter("} else {")
        assertTrue(confirmed.indexOf("saveSupervisorGeneration(context, null)") in 0 until confirmed.indexOf("failureBudget.confirmedStopped()"))
        assertTrue(manager.contains("if (!wanted && recovery.integrityBlocked) return"))
        assertTrue(manager.contains("failedAttempts = recovery.failures"))
        assertTrue(manager.contains("failureBudget.explicitRetry()"))
        assertTrue(manager.contains("if (verifiedShell && AdbEngine.status.value.connected"))
        assertTrue(manager.contains("if (readback != AdaptiveFailureBudget.Companion.DigestReadback.VERIFIED)"))
        assertTrue(engine.contains("if (watching) NativeShizukuManager.maybeRecover(app)"))
        assertTrue(engine.contains("else NativeShizukuManager.refresh(app)"))
        assertTrue(engine.contains("NativeShizukuManager.adaptiveCheckPace(app, wait, watching)"))
    }
}
