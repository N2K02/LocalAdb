package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** How Android runs the recovery; RecoveryLoopTest covers what it does. */
class UnattendedRecoveryTest {
    private fun code(name: String): String = listOf(
        File("src/main/java/dev/n2k02/localadb/$name"),
        File("app/src/main/java/dev/n2k02/localadb/$name"),
    ).first { it.isFile }.readText()

    @Test fun noBackgroundJobStartsTheConnectionAndLeaves() {
        val worker = code("AdbRecoveryWorker.kt")
        assertFalse(worker.contains("AdbEngine.start("))
        assertEquals(3, worker.split("UnattendedRecovery.run(").size - 1)
        val watch = code("Resilience.kt").substringAfter("override suspend fun doWork()")
            .substringBefore("companion object")
        assertTrue(watch.contains("UnattendedRecovery.run("))
        assertFalse(watch.contains("AdbEngine.start("))
    }

    @Test fun afterARestartAndroidHoldsTheWorkForWifi() {
        val boot = code("AdbRecoveryWorker.kt").substringAfter("fun onBoot(").substringBefore("fun onAutomationStart(")
        assertTrue(boot.contains("if (restarted) onWifi()"))
        assertTrue(boot.contains("addTransportType(NetworkCapabilities.TRANSPORT_WIFI)"))
        assertTrue(boot.contains("setExpedited("))
        assertFalse("expedited work may not be delayed", boot.contains("setInitialDelay("))
        // Only the start after a restart waits for a listener that is late; the check stays short.
        val worker = code("AdbRecoveryWorker.kt")
        assertTrue(worker.substringAfter("fun afterRestart(").substringBefore("fun check(").contains("patient = true"))
        assertFalse(worker.substringAfter("fun check(").substringBefore("companion object").contains("patient"))
        assertFalse(boot.contains("NativeShizukuManager"))
    }
}
