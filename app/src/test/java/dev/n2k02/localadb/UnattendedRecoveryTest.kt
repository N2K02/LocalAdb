package dev.n2k02.localadb

import dev.n2k02.localadb.UnattendedRecovery.Outcome
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Background recovery: it may only end once Shizuku answers, or when nothing can be done. */
@OptIn(ExperimentalCoroutinesApi::class)
class UnattendedRecoveryTest {
    private class FakePhone(
        private val clock: () -> Long,
        var verifiedAt: Long = Long.MAX_VALUE,
        var servingAt: Long = Long.MAX_VALUE,
        var routeFrom: Long = 0,
        var stopAt: Long = Long.MAX_VALUE,
        var wanted: Boolean = true,
        var firstStart: Boolean = true,
        /** The attempt that succeeds; 0 is the one that connect() begins itself. */
        var succeedsOnRetry: Int? = null,
    ) : UnattendedRecovery.Phone {
        var connects = 0; var retries = 0; var shizukuStarts = 0
        override fun stopped() = clock() >= stopAt
        override fun shizukuWanted() = wanted
        override fun shizukuServing() = clock() >= servingAt
        override fun adbVerified() = clock() >= verifiedAt
        override suspend fun adbAnswers() = adbVerified()
        override suspend fun routeExists() = clock() >= routeFrom
        override fun connect(): Boolean { connects++; return firstStart }
        override suspend fun retryAdb() {
            retries++
            delay(500)
            if (retries == succeedsOnRetry) verifiedAt = clock()
        }
        override fun startShizuku() {
            shizukuStarts++
            if (servingAt == Long.MAX_VALUE) servingAt = clock() + 6_000
        }
    }

    private fun TestScope.phone() = FakePhone({ currentTime })
    private suspend fun TestScope.recover(phone: FakePhone, budget: Long = UnattendedRecovery.BUDGET_MS) =
        UnattendedRecovery.recover(phone, budget) { currentTime }

    @Test fun staysUntilShizukuAnswersNotJustUntilAdbWasAsked() = runTest {
        // The Pixel's restart: the connection needed a moment, and the old worker had already left.
        val phone = phone().apply { verifiedAt = 12_000 }
        assertEquals(Outcome.READY, recover(phone))
        assertTrue("ended at $currentTime ms, before Shizuku answered", currentTime >= 18_000)
        assertEquals(1, phone.connects)
        assertEquals("the first attempt is still under way", 0, phone.retries)
        assertTrue(phone.shizukuStarts > 0)
    }

    @Test fun aLivingServerIsLeftAlone() = runTest {
        val phone = phone().apply { servingAt = 1_500 }
        assertEquals(Outcome.READY, recover(phone))
        assertTrue(currentTime < UnattendedRecovery.BINDER_GRACE_MS)
        assertEquals(0, phone.connects + phone.retries + phone.shizukuStarts)
    }

    @Test fun aFailedAttemptIsRepeated() = runTest {
        val phone = phone().apply { succeedsOnRetry = 3 }
        assertEquals(Outcome.READY, recover(phone))
        assertEquals(3, phone.retries)
    }

    @Test fun aProcessThawedWithAnOldEngineRetriesAtOnce() = runTest {
        val phone = phone().apply { firstStart = false; succeedsOnRetry = 1 }
        assertEquals(Outcome.READY, recover(phone))
        assertTrue(currentTime < UnattendedRecovery.RETRY_EVERY_MS)
    }

    @Test fun withoutAnyListenerItEndsAtOnce() = runTest {
        val phone = phone().apply { routeFrom = Long.MAX_VALUE }
        assertEquals(Outcome.NO_ROUTE, recover(phone))
        assertTrue(currentTime <= UnattendedRecovery.BINDER_GRACE_MS)
        assertEquals(0, phone.connects + phone.retries)
    }

    @Test fun itNeverOutlivesItsBudgetByMoreThanOneAttempt() = runTest {
        val phone = phone()
        assertEquals(Outcome.GAVE_UP, recover(phone, 60_000))
        assertTrue(currentTime in 60_000..62_000)
        assertTrue(phone.retries in 3..4)
    }

    @Test fun quitEndsIt() = runTest {
        val phone = phone().apply { stopAt = 20_000 }
        assertEquals(Outcome.STOPPED, recover(phone))
        assertTrue(currentTime in 20_000..22_000)
        val quitBefore = phone().apply { stopAt = 0 }
        assertEquals(Outcome.STOPPED, recover(quitBefore))
        assertEquals(0, quitBefore.connects)
    }

    @Test fun aShizukuTheUserStoppedStaysStopped() = runTest {
        val phone = phone().apply { wanted = false; verifiedAt = 5_000 }
        assertEquals(Outcome.READY, recover(phone))
        assertEquals(0, phone.shizukuStarts)
    }

    @Test fun listenersNeedTcpOrWirelessDebuggingOnWifi() {
        fun listens(allowed: Boolean, tcp: Boolean, wifi: Boolean, wireless: Boolean) =
            UnattendedRecovery.canListen(allowed, tcp, wifi, wireless)
        assertTrue(listens(allowed = true, tcp = true, wifi = false, wireless = false))
        assertFalse(listens(allowed = false, tcp = true, wifi = false, wireless = true))
        assertTrue(listens(allowed = false, tcp = false, wifi = true, wireless = true))
        assertFalse(listens(allowed = true, tcp = false, wifi = true, wireless = false))
        assertFalse(listens(allowed = true, tcp = false, wifi = false, wireless = true))
    }

    @Test fun bootStartRepeatsOnlyWhatTimeRanOutOn() {
        assertTrue(AdbWorkerStartPolicy.tryBootAgain(Outcome.GAVE_UP, 0))
        assertTrue(AdbWorkerStartPolicy.tryBootAgain(Outcome.GAVE_UP, 3))
        assertFalse(AdbWorkerStartPolicy.tryBootAgain(Outcome.GAVE_UP, 4))
        listOf(Outcome.READY, Outcome.STOPPED, Outcome.NO_ROUTE).forEach {
            assertFalse(AdbWorkerStartPolicy.tryBootAgain(it, 0))
        }
    }

    @Test fun aRestartStartsAgainAfterQuitButAnUpdateDoesNot() {
        assertTrue(AdbWorkerStartPolicy.bootStarts(startOnBoot = true, restarted = true, quit = true))
        assertTrue(AdbWorkerStartPolicy.bootStarts(startOnBoot = true, restarted = false, quit = false))
        assertFalse(AdbWorkerStartPolicy.bootStarts(startOnBoot = true, restarted = false, quit = true))
        assertFalse(AdbWorkerStartPolicy.bootStarts(startOnBoot = false, restarted = true, quit = false))
        // A Shizuku stopped by hand on Home is a choice of its own and stays stopped.
        val boot = code("AdbRecoveryWorker.kt").substringAfter("fun onBoot(").substringBefore("fun onAutomationStart(")
        assertFalse(boot.contains("NativeShizukuManager"))
    }

    @Test fun aCheckThatKeepsFailingSlowsDownAndSuccessResetsIt() {
        assertEquals(listOf(0, 1, 2, 3, 8, 16), (0..16).filter(MissedRecovery::due))
        assertEquals(6, AdbWorkerStartPolicy.missesAfter(Outcome.GAVE_UP, 5))
        assertEquals(0, AdbWorkerStartPolicy.missesAfter(Outcome.READY, 5))
        assertEquals(5, AdbWorkerStartPolicy.missesAfter(Outcome.NO_ROUTE, 5))
    }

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
    }
}
