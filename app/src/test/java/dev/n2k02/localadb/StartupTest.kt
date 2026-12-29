package dev.n2k02.localadb

import dev.n2k02.localadb.StartupReport.Note
import dev.n2k02.localadb.UnattendedRecovery.Outcome
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupTest {
    private val good = StartupText.Facts(on = true, paired = true, nearby = true, wirelessKeptOff = false,
        mayTurnWirelessOn = true, shizukuStopped = false)

    @Test fun readyOnlyWhenNothingStandsInTheWay() {
        assertEquals(true to "Ready for the next restart", StartupText.ready(good))
        val blocked = listOf(
            good.copy(on = false) to "Off.",
            good.copy(nearby = false) to "Allow Nearby devices",
            good.copy(paired = false) to "Pair this phone",
            good.copy(shizukuStopped = true) to "You stopped Shizuku",
            good.copy(wirelessKeptOff = true) to "Wireless debugging was set to stay off",
            good.copy(mayTurnWirelessOn = false) to "Android has not yet let LocalAdb",
        )
        blocked.forEach { (facts, start) ->
            val (ready, text) = StartupText.ready(facts)
            assertFalse(ready)
            assertTrue(text, text.startsWith(start))
        }
        // Off is the user's choice, so it is named before anything that would only matter when on.
        assertTrue(StartupText.ready(good.copy(on = false, wirelessKeptOff = true)).second.startsWith("Off."))
    }

    @Test fun successIsOnlyReportedAfterShizukuAnswered() {
        assertEquals(Note.READY, StartupReport.noteFor(Outcome.READY, false))
        assertEquals(Note.NO_ROUTE, StartupReport.noteFor(Outcome.NO_ROUTE, false))
        assertEquals(Note.RETRYING, StartupReport.noteFor(Outcome.GAVE_UP, true))
        assertEquals(Note.GAVE_UP, StartupReport.noteFor(Outcome.GAVE_UP, false))
        assertNull(StartupReport.noteFor(Outcome.STOPPED, false))
        Note.entries.forEach {
            assertEquals(it == Note.READY, StartupText.last(it, "5:38 PM")!!.contains("Shizuku came back"))
        }
        assertEquals("Since the last restart: Shizuku came back at 5:38 PM.", StartupText.last(Note.READY, "5:38 PM"))
        assertNull(StartupText.last(null, ""))
    }

    @Test fun switchHasItsOwnPlaceInSettings() {
        val screen = File("src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        val settings = screen.substringAfter("private fun SettingsPage(").substringBefore("private fun UpdatesPage(")
        assertTrue(settings.contains("Text(\"Start on boot\")"))
        assertTrue(settings.contains("onNavigate(Page.STARTUP)"))
        assertTrue(screen.contains("Page.STARTUP -> StartupPage("))
    }

    @Test fun switchingBootStartOffKeepsThePermissionTheShieldNeeds() {
        assertTrue(SharedAdbHostAdapter.mayChangeSecureSettings(grant = true, shieldOn = true))
        assertTrue(SharedAdbHostAdapter.mayChangeSecureSettings(grant = false, shieldOn = false))
        assertFalse(SharedAdbHostAdapter.mayChangeSecureSettings(grant = false, shieldOn = true))
    }
}
