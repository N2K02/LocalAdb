package dev.n2k02.localadb

import dev.n2k02.localadb.RecoveryLoop.Outcome
import dev.n2k02.localadb.StartupText.Note
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupTextTest {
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

    @Test fun onlyShizukusOwnAnswerIsReportedAsShizukuBack() {
        for (outcome in Outcome.entries) for (again in listOf(true, false)) {
            val text = StartupText.last(StartupText.noteFor(outcome, again), "5:38 PM").orEmpty()
            assertEquals("$outcome: $text", outcome == Outcome.READY, text.contains("Shizuku was back"))
        }
        assertEquals("Since the last restart: ADB was back by 5:38 PM. Shizuku stays stopped, as you left it.",
            StartupText.last(Note.ADB_ONLY, "5:38 PM"))
        assertEquals(Note.RETRYING, StartupText.noteFor(Outcome.GAVE_UP, true))
        assertEquals(Note.GAVE_UP, StartupText.noteFor(Outcome.GAVE_UP, false))
        assertNull(StartupText.noteFor(Outcome.STOPPED, false))
        assertNull(StartupText.last(null, ""))
    }

    @Test fun verifiedShellCanCompleteAnUnresolvedBootButNeverClaimShizukuReady() {
        for (note in Note.entries) for (stopped in listOf(false, true)) for (binder in listOf(false, true)) {
            val expected = if (stopped && !binder && note != Note.READY && note != Note.ADB_ONLY)
                Note.ADB_ONLY else null
            assertEquals("$note/$stopped/$binder", expected,
                StartupText.verifiedShellNote(note, stopped, binder))
        }
        assertNull(StartupText.verifiedShellNote(null, true, false))
    }

    @Test fun delayedWorkerCannotOverwriteVerifiedBootResult() {
        for (outcome in Outcome.entries) {
            assertNull(StartupText.workerNote(Note.READY, outcome, false))
            assertEquals(if (outcome == Outcome.READY) Note.READY else null,
                StartupText.workerNote(Note.ADB_ONLY, outcome, true))
        }
        assertEquals(Note.ADB_ONLY, StartupText.workerNote(Note.WAITING, Outcome.ADB_ONLY, false))
        assertEquals(Note.RETRYING, StartupText.workerNote(Note.WAITING, Outcome.GAVE_UP, true))
    }

    @Test fun aLaterCheckCompletesTheNoteButNeverMovesTheFirstSuccess() {
        assertEquals(Note.READY, StartupText.lateNote(Note.NO_ROUTE, Outcome.READY))
        assertEquals(Note.READY, StartupText.lateNote(Note.ADB_ONLY, Outcome.READY))
        assertEquals(Note.ADB_ONLY, StartupText.lateNote(Note.WAITING, Outcome.ADB_ONLY))
        assertNull(StartupText.lateNote(Note.ADB_ONLY, Outcome.ADB_ONLY))
        assertNull(StartupText.lateNote(Note.READY, Outcome.READY))
        assertNull(StartupText.lateNote(Note.READY, Outcome.ADB_ONLY))
        assertNull(StartupText.lateNote(null, Outcome.READY))
        assertNull(StartupText.lateNote(Note.WAITING, Outcome.GAVE_UP))
    }
}
