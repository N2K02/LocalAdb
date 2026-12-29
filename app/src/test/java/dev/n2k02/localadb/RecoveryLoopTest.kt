package dev.n2k02.localadb

import dev.n2k02.localadb.RecoveryLoop.Outcome
import dev.n2k02.localadb.RecoveryLoop.Route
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
class RecoveryLoopTest {
    private class FakePhone(private val clock: () -> Long) : RecoveryLoop.Phone {
        var verifiedAt = Long.MAX_VALUE
        var servingAt = Long.MAX_VALUE
        var stopAt = Long.MAX_VALUE
        var wanted = true
        var firstStart = true
        var succeedsOnRetry: Int? = null
        /** False for a server that never answers, although it was started. */
        var serverWorks = true
        var routeAt: (Long) -> Route = { Route.OPEN }
        var connects = 0; var retries = 0; var shizukuStarts = 0; var routeReads = 0
        override fun stopped() = clock() >= stopAt
        override fun shizukuWanted() = wanted
        override fun shizukuServing() = clock() >= servingAt
        override fun adbVerified() = clock() >= verifiedAt
        override suspend fun adbAnswers() = adbVerified()
        override suspend fun route(): Route { routeReads++; return routeAt(clock()) }
        override fun connect(): Boolean { connects++; return firstStart }
        override suspend fun retryAdb() {
            retries++
            delay(500)
            if (retries == succeedsOnRetry) verifiedAt = clock()
        }
        override fun startShizuku() {
            shizukuStarts++
            if (serverWorks && servingAt == Long.MAX_VALUE) servingAt = clock() + 6_000
        }
    }

    private val budget = 150_000L
    private fun TestScope.phone(set: FakePhone.() -> Unit = {}) = FakePhone { currentTime }.apply(set)
    private suspend fun TestScope.recover(phone: FakePhone, budgetMs: Long = budget, patient: Boolean = true) =
        RecoveryLoop.run(phone, budgetMs, patient) { currentTime }

    @Test fun staysUntilShizukuAnswersNotJustUntilAdbWasAsked() = runTest {
        // The Pixel's restart: the connection needed a moment, and the old worker had already left.
        val phone = phone { verifiedAt = 12_000 }
        assertEquals(Outcome.READY, recover(phone))
        assertTrue("ended at $currentTime ms, before Shizuku answered", currentTime >= 18_000)
        assertEquals(1, phone.connects)
        assertEquals("the first attempt is still under way", 0, phone.retries)
        assertTrue(phone.shizukuStarts > 0)
    }

    @Test fun aConnectedAdbIsNeverReadyWhileShizukuDoesNotAnswer() = runTest {
        val phone = phone { verifiedAt = 5_000; serverWorks = false }
        assertEquals(Outcome.GAVE_UP, recover(phone))
        assertTrue(currentTime >= budget)
    }

    @Test fun aShizukuTheUserStoppedStaysStoppedAndIsNotReportedAsBack() = runTest {
        val phone = phone { wanted = false; verifiedAt = 5_000 }
        assertEquals(Outcome.ADB_ONLY, recover(phone))
        assertEquals(0, phone.shizukuStarts)
        val stoppedMeanwhile = phone { verifiedAt = currentTime + 5_000; serverWorks = false }
        stoppedMeanwhile.routeAt = { stoppedMeanwhile.wanted = false; Route.OPEN }
        assertEquals(Outcome.ADB_ONLY, recover(stoppedMeanwhile))
    }

    @Test fun aLateWirelessDebuggingIsWaitedForAfterARestart() = runTest {
        val phone = phone { routeAt = { if (it < 70_000) Route.SOON else Route.OPEN }; succeedsOnRetry = 1; firstStart = false }
        assertEquals(Outcome.READY, recover(phone))
        assertTrue(currentTime in 70_000..90_000)
    }

    @Test fun aWifiThatIsGoneForAMomentDoesNotEndIt() = runTest {
        // The first attempt fails, and at the time of the second one Wi-Fi is just changing over.
        val phone = phone { routeAt = { if (it in 10_000..25_000) Route.NO_WIFI else Route.OPEN }; succeedsOnRetry = 1 }
        assertEquals(Outcome.READY, recover(phone))
        assertEquals(1, phone.retries)
    }

    @Test fun androidMayTurnItOnByItselfAShortWhileAfterARestart() = runTest {
        val phone = phone { routeAt = { if (it < 30_000) Route.CLOSED else Route.OPEN }; succeedsOnRetry = 1; firstStart = false }
        assertEquals(Outcome.READY, recover(phone))
    }

    @Test fun aListenerStillOnItsWayIsTriedAgainLaterButOneSwitchedOffIsNot() = runTest {
        assertEquals(Outcome.GAVE_UP, recover(phone { routeAt = { Route.SOON } }))
        assertEquals(Outcome.GAVE_UP, recover(phone { routeAt = { Route.NO_WIFI } }))
        val began = currentTime
        assertEquals(Outcome.NO_ROUTE, recover(phone { routeAt = { Route.CLOSED } }))
        assertTrue(currentTime - began in 45_000..55_000)
    }

    @Test fun theQuarterHourlyCheckStaysShortWithoutAListener() = runTest {
        for ((route, longest) in listOf(Route.NO_WIFI to 5_000L, Route.CLOSED to 5_000L, Route.SOON to 28_000L)) {
            val began = currentTime
            val phone = phone { routeAt = { route } }
            assertEquals(Outcome.NO_ROUTE, recover(phone, 60_000, patient = false))
            assertTrue("$route took ${currentTime - began} ms", currentTime - began <= longest)
            assertEquals(0, phone.connects + phone.retries)
        }
    }

    @Test fun aLivingServerIsLeftAlone() = runTest {
        val phone = phone { servingAt = 1_500 }
        assertEquals(Outcome.READY, recover(phone))
        assertTrue(currentTime < RecoveryLoop.BINDER_GRACE_MS)
        assertEquals(0, phone.connects + phone.retries + phone.shizukuStarts + phone.routeReads)
    }

    @Test fun aFailedAttemptIsRepeated() = runTest {
        val phone = phone { succeedsOnRetry = 3 }
        assertEquals(Outcome.READY, recover(phone))
        assertEquals(3, phone.retries)
    }

    @Test fun aProcessThawedWithAnOldEngineRetriesAtOnce() = runTest {
        val phone = phone { firstStart = false; succeedsOnRetry = 1 }
        assertEquals(Outcome.READY, recover(phone))
        assertTrue(currentTime < RecoveryLoop.RETRY_EVERY_MS)
    }

    @Test fun itNeverOutlivesItsBudgetByMoreThanOneAttempt() = runTest {
        val phone = phone()
        assertEquals(Outcome.GAVE_UP, recover(phone, 60_000))
        assertTrue(currentTime in 60_000..62_000)
        assertTrue(phone.retries in 3..4)
        val began = currentTime
        assertEquals(Outcome.GAVE_UP, recover(phone { routeAt = { Route.SOON } }, 60_000))
        assertTrue(currentTime - began in 60_000..64_000)
    }

    @Test fun quitEndsItAlsoWhileWaitingForAListener() = runTest {
        assertEquals(Outcome.STOPPED, recover(phone { stopAt = 20_000 }))
        assertTrue(currentTime in 20_000..22_000)
        assertEquals(Outcome.STOPPED, recover(phone { stopAt = 40_000; routeAt = { Route.SOON } }))
        assertTrue(currentTime in 40_000..44_000)
        val quitBefore = phone { stopAt = 0 }
        assertEquals(Outcome.STOPPED, recover(quitBefore))
        assertEquals(0, quitBefore.connects)
    }

    @Test fun listenersNeedTcpOrWirelessDebuggingOnWifi() {
        fun route(allowed: Boolean, tcp: Boolean, wifi: Boolean, wireless: Boolean,
                  restore: RestorePolicy.Decision = RestorePolicy.Decision.USER_DISABLED) =
            RecoveryLoop.route(allowed, tcp, wifi, wireless, restore)
        assertEquals(Route.OPEN, route(allowed = true, tcp = true, wifi = false, wireless = false))
        assertEquals(Route.NO_WIFI, route(allowed = false, tcp = true, wifi = false, wireless = true))
        assertEquals(Route.OPEN, route(allowed = false, tcp = false, wifi = true, wireless = true))
        assertEquals(Route.CLOSED, route(allowed = true, tcp = false, wifi = true, wireless = false))
        for (decision in RestorePolicy.Decision.entries) {
            val coming = decision == RestorePolicy.Decision.RESTORE || decision == RestorePolicy.Decision.RESTORE_LATER
            assertEquals(if (coming) Route.SOON else Route.CLOSED,
                route(allowed = true, tcp = false, wifi = true, wireless = false, restore = decision))
        }
    }

    @Test fun androidDroppingTheSettingIsAnsweredForFiveMinutes() {
        val input = RestorePolicy.Input(optedIn = true, paired = true, stopped = false, supported = true,
            permission = true, wifiConnected = true, wirelessEnabled = false, currentBoot = 16, verifiedBoot = 15)
        val restores = mutableListOf<Long>()
        for (second in 0L..900L) {
            val since = restores.lastOrNull()?.let { (second - it) * 1_000 } ?: Long.MAX_VALUE
            val decision = RestorePolicy.decide(input.copy(restoresThisBoot = restores.size, sinceLastRestoreMs = since))
            if (decision == RestorePolicy.Decision.RESTORE) restores += second
            else assertEquals(if (restores.size < RestorePolicy.MAX_RESTORES) RestorePolicy.Decision.RESTORE_LATER
                else RestorePolicy.Decision.USER_DISABLED, decision)
        }
        assertEquals(listOf(0L, 20L, 60L, 120L, 200L, 300L), restores)
        // Once ADB answered in this restart, an off is the user's own and is never touched.
        assertEquals(RestorePolicy.Decision.USER_DISABLED, RestorePolicy.decide(input.copy(verifiedBoot = 16)))
        assertEquals(RestorePolicy.Decision.ALREADY_ON,
            RestorePolicy.decide(input.copy(restoresThisBoot = 9, wirelessEnabled = true)))
    }

    @Test fun bootStartRepeatsOnlyWhatTimeRanOutOn() {
        assertTrue(AdbWorkerStartPolicy.tryBootAgain(Outcome.GAVE_UP, 0))
        assertTrue(AdbWorkerStartPolicy.tryBootAgain(Outcome.GAVE_UP, 3))
        assertFalse(AdbWorkerStartPolicy.tryBootAgain(Outcome.GAVE_UP, 4))
        (Outcome.entries - Outcome.GAVE_UP).forEach { assertFalse(AdbWorkerStartPolicy.tryBootAgain(it, 0)) }
    }

    @Test fun aRestartStartsAgainAfterQuitButAnUpdateDoesNot() {
        assertTrue(AdbWorkerStartPolicy.bootStarts(startOnBoot = true, restarted = true, quit = true))
        assertTrue(AdbWorkerStartPolicy.bootStarts(startOnBoot = true, restarted = false, quit = false))
        assertFalse(AdbWorkerStartPolicy.bootStarts(startOnBoot = true, restarted = false, quit = true))
        assertFalse(AdbWorkerStartPolicy.bootStarts(startOnBoot = false, restarted = true, quit = false))
    }

    @Test fun aCheckThatKeepsFailingSlowsDownAndSuccessResetsIt() {
        assertEquals(listOf(0, 1, 2, 3, 8, 16), (0..16).filter(MissedRecovery::due))
        assertEquals(6, AdbWorkerStartPolicy.missesAfter(Outcome.GAVE_UP, 5))
        assertEquals(0, AdbWorkerStartPolicy.missesAfter(Outcome.READY, 5))
        assertEquals(0, AdbWorkerStartPolicy.missesAfter(Outcome.ADB_ONLY, 5))
        assertEquals(5, AdbWorkerStartPolicy.missesAfter(Outcome.NO_ROUTE, 5))
    }
}
