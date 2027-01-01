package dev.n2k02.localadb

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Regression checks for the two independent privilege readiness gates. */
class ShizukuUidReadinessContractTest {
    private fun source(name: String) =
        File("src/main/java/dev/n2k02/localadb/$name.kt").readText()

    @Test fun nativeServerMustWaitForVerifiedAdbBeforeLaunching() {
        val s = source("NativeShizukuManager")
        assertTrue(s.contains("Waiting for verified ADB shell UID 2000 before starting Shizuku"))
        assertTrue(s.contains("Waiting for verified ADB shell UID 2000 before restarting Shizuku"))
        assertTrue(s.contains("AdbEngine.status.value.connected || !AdbTransport.isConnected"))
        assertTrue(s.contains("AdbTransport.exec(\"id -u\", 3_000)"))
        val restart = s.substringAfter("fun restart(context")
            .substringBefore("private suspend fun stopLocked(")
        val gate = restart.indexOf("if (!AdbEngine.status.value.connected || !AdbTransport.isConnected) {")
        val cancel = restart.indexOf("previous?.cancel()")
        assertTrue(gate in 0 until cancel)
        val deferred = restart.substring(gate, cancel)
        assertTrue(deferred.contains("pendingRestart = true"))
        assertTrue(deferred.contains("return"))
        assertTrue(restart.indexOf("previous?.join()") in cancel until restart.indexOf("stopLocked(app, restarting = true)"))
    }

    @Test fun helperRequiresLiveShizukuIndependentlyOfAdbAndClosesLateCallbacks() {
        val s = source("LocalHelperDiagnostics")
        assertTrue(s.contains("NativeShizukuManager.serving(context)"))
        assertTrue(s.contains("Verified Shizuku UID 2000 connection lost"))
        assertTrue(s.contains("Shizuku.pingBinder() && Shizuku.getUid() == 2000"))
        assertTrue(s.indexOf("check(managerReady)") < s.indexOf("LocalHelperProbe.run("))
        assertTrue(s.contains("if (closed) return"))
        assertTrue(s.contains("if (!closed) connected.completeExceptionally"))
        assertTrue(s.contains("Shizuku.unbindUserService(args, callback, true)"))
    }
}
