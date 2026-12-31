package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativeShizukuLifecycleTest {
    private fun requireNativeWhenProvisioned() {
        if (System.getProperty("localadb.shizuku.native.required") == "true") {
            assertTrue("actual JNI policy must remain active for every tested input",
                NativeShizukuLifecycle.nativeAvailableForTesting)
        }
    }

    @Test fun exhaustiveNativeAndKotlinParity() {
        val policy = NativeShizukuLifecycle
        val values = longArrayOf(Long.MIN_VALUE, -1, 0, 1, 12, 13, 2000, 10_000, 59_999,
            60_000, 89_999, 90_000, 100_000, Int.MAX_VALUE.toLong(), Long.MAX_VALUE)
        for (op in 0..8) {
            for (flags in -1..33) {
                for (a in values) {
                    for (b in longArrayOf(-1, 0, 13, 2000, 112_345, Long.MAX_VALUE)) {
                        assertEquals("op=$op flags=$flags a=$a b=$b",
                            policy.fallback(op, flags, a, b),
                            policy.evaluateForTesting(op, flags, a, b))
                    }
                }
            }
        }
        requireNativeWhenProvisioned()
    }

    @Test fun stopBusyAndWrongIdentityNeverAuthorizeLaunch() {
        val p = NativeShizukuLifecycle
        assertFalse(p.shouldRecover(true, true, true, false, false, Long.MAX_VALUE))
        assertFalse(p.shouldRecover(false, true, false, false, false, Long.MAX_VALUE))
        assertFalse(p.shouldRecover(true, true, false, true, false, Long.MAX_VALUE))
        assertFalse(p.shouldRecover(true, true, false, false, true, Long.MAX_VALUE))
        assertEquals(p.queuePlan(false, true, true, false), NativeShizukuLifecycle.QueuePlan.PAUSED)
        assertEquals(p.queuePlan(false, true, false, true), NativeShizukuLifecycle.QueuePlan.BUSY)
        assertTrue(p.keepPending(true, false))
        assertFalse(p.keepPending(false, false))
        assertFalse(p.keepPending(true, true))
        assertFalse(p.binderVerified(true, 0, 13))
        assertFalse(p.binderVerified(true, 102000, 13))
        assertFalse(p.binderVerified(false, 2000, 13))
        assertFalse(p.binderVerified(true, 2000, 12))
        assertTrue(p.binderVerified(true, 2000, 13))
        assertFalse(p.sameAndroidUser(10_000, 110_000))
        assertFalse(p.sameAndroidUser(-1, 10_000))
        assertTrue(p.sameAndroidUser(110_000, 110_001))
        assertFalse(p.permitAdbRetry(true, true))
        assertTrue(p.permitAdbRetry(false, true))
        assertEquals(60_000L, p.healthPace(Long.MAX_VALUE, true))
        requireNativeWhenProvisioned()
    }

    @Test fun existingAndroidAuthorityAndQuitGatesRemainInTheRealController() {
        val path = listOf(File("src/main/java/dev/n2k02/localadb"),
            File("app/src/main/java/dev/n2k02/localadb")).first { it.isDirectory }
        val controller = path.resolve("NativeShizukuManager.kt").readText()
        val binder = controller.substringAfter("private fun binderReady(").substringBefore("fun refresh(")
        assertTrue(binder.indexOf("ensureValidOwnership(context)") < binder.indexOf("Shizuku.pingBinder()"))
        assertTrue(binder.contains("uid == Process.SHELL_UID && version >= 13 &&"))
        assertTrue(binder.contains("NativeShizukuLifecycle.binderVerified"))
        val start = controller.substringAfter("private suspend fun startLocked(").substringBefore("private suspend fun readFailureDiagnostics")
        assertTrue(start.indexOf("ensureValidOwnership(app)") < start.indexOf("AdbTransport.exec(\"id -u\", 3_000)"))
        assertTrue(start.indexOf("AdbTransport.exec(\"id -u\", 3_000)") < start.indexOf("val extraction"))
        assertTrue(start.contains("SERVER_SHA256"))
        assertTrue(start.contains("if (binderReady(app))"))
        val grant = controller.substringAfter("suspend fun changeGrant(").substringBefore("fun resumeAfterQuit(")
        assertTrue(grant.indexOf("ensureValidOwnership(context)") < grant.indexOf("Shizuku.updateFlagsForUid"))
        assertTrue(grant.indexOf("require(requestedClient)") < grant.indexOf("Shizuku.updateFlagsForUid"))
        assertTrue(grant.contains("check(verified == allow)"))
        val quit = controller.substringAfter("suspend fun shutdown(")
        assertTrue(quit.indexOf("pendingStart = false") < quit.indexOf("launch.also"))
        assertFalse(path.resolve("NativeShizukuLifecycle.kt").readText().contains("AdbTransport.exec"))
    }

    @Test fun sameInputHostTimingIsEvidenceNotAThreshold() {
        val p = NativeShizukuLifecycle
        fun batch(native: Boolean): Pair<Long, Long> {
            var sum = 0L
            val start = System.nanoTime()
            for (n in 0 until 100_000) {
                val elapsed = n.toLong() * 100
                sum += if (native) p.evaluateForTesting(p.RECOVER, n and 31, elapsed)
                    else p.fallback(p.RECOVER, n and 31, elapsed)
            }
            return (System.nanoTime() - start) to sum
        }
        repeat(3) { batch(false); batch(true) }
        val kotlin = batch(false)
        val staged = batch(true)
        assertEquals(kotlin.second, staged.second)
        println("Shizuku lifecycle 100000 synthetic decisions Kotlin ns=${kotlin.first}; shadow-protected ${p.backendLabel} ns=${staged.first}. Not device or battery evidence.")
        requireNativeWhenProvisioned()
    }
}
