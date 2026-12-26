package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AdbIdleEfficiencyTest {
    private fun source(name: String) = listOf(
        File("src/main/java/dev/n2k02/localadb/" + name),
        File("app/src/main/java/dev/n2k02/localadb/" + name)
    ).first { it.isFile }.readText()

    @Test fun onlyOneServiceOwnerAndWatchdog() {
        val engine = source("AdbEngine.kt")
        assertTrue(engine.contains("if (!active || ownedCore !== shared)"))
        assertTrue(engine.contains("shared.acquireService()"))
        assertTrue(engine.contains("AdbRecoveryWorker.schedule(app)"))
        assertFalse(engine.contains("startWatchdog("))
        assertFalse(engine.contains("startDiscovery("))
        val adapter = source("SharedAdbHostAdapter.kt")
        assertTrue(adapter.contains("AdbRecoveryWorker.schedule(app)"))
        assertTrue(adapter.contains("AdbEngine.updateHelperRecovery(app, enabled)"))
        assertTrue(engine.contains("NativeShizukuManager.maybeRecover(app)"))
        assertTrue(engine.contains("HelperCheckPace.next(wait, shared.state.value.connected"))
        assertTrue(engine.contains("NativeShizukuManager.refresh(app)"))
        assertTrue(engine.contains("helperRecovery?.isActive == true"))
        assertTrue(engine.contains("shared.state.value.connected"))
        assertTrue(adapter.contains("AdbCoreRegistry.install(it)"))
    }

    @Test fun healthyConnectionIsCheckedLessOftenAndTroubleRestoresTheFastCheck() {
        val paces = generateSequence(HelperCheckPace.FIRST_MS) { HelperCheckPace.next(it, true) }.take(5).toList()
        assertEquals(listOf(10_000L, 20_000L, 40_000L, 60_000L, 60_000L), paces)
        assertEquals(10_000L, HelperCheckPace.next(60_000L, false))
        // The slowest check still comes round before a recovery attempt may repeat.
        assertTrue(HelperCheckPace.SLOWEST_MS <= ShizukuRecoveryPolicy.MIN_RETRY_INTERVAL_MS)
    }

    @Test fun quitReleasesWorkerObserverAndSharedCore() {
        val engine = source("AdbEngine.kt")
        assertTrue(engine.contains("observer?.cancel()"))
        assertTrue(engine.contains("scope.cancel()"))
        assertTrue(engine.contains("helperRecovery?.cancel()"))
        assertTrue(engine.contains("AdbRecoveryWorker.cancel(app)"))
        assertTrue(engine.contains("withContext(NonCancellable + Dispatchers.IO)"))
        assertTrue(engine.contains("SharedAdbHostAdapter.shutdown()"))
        assertTrue(source("SharedAdbHostAdapter.kt").contains("it.quit()"))
    }
}
