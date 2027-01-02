package dev.n2k02.localadb

/** The words of the Start on boot page, and which outcome may use which. */
internal object StartupText {
    enum class Note { WAITING, READY, ADB_ONLY, NO_ROUTE, RETRYING, GAVE_UP }

    /** READY needs Shizuku's own answer; a connected ADB is never reported as Shizuku. */
    fun noteFor(outcome: RecoveryLoop.Outcome, again: Boolean): Note? = when (outcome) {
        RecoveryLoop.Outcome.READY -> Note.READY
        RecoveryLoop.Outcome.ADB_ONLY -> Note.ADB_ONLY
        RecoveryLoop.Outcome.NO_ROUTE -> Note.NO_ROUTE
        RecoveryLoop.Outcome.GAVE_UP -> if (again) Note.RETRYING else Note.GAVE_UP
        RecoveryLoop.Outcome.STOPPED -> null
    }

    /** What a later check adds to the note of this restart. The first success keeps its time. */
    fun lateNote(last: Note?, outcome: RecoveryLoop.Outcome): Note? = when (outcome) {
        RecoveryLoop.Outcome.READY -> Note.READY
        RecoveryLoop.Outcome.ADB_ONLY -> Note.ADB_ONLY
        else -> null
    }.takeIf { last != null && last != Note.READY && last != it }

    /** Never replace an already observed success with a late failed worker result. */
    fun workerNote(last: Note?, outcome: RecoveryLoop.Outcome, again: Boolean): Note? {
        val next = noteFor(outcome, again) ?: return null
        if (last == Note.READY || last == next) return null
        if (last == Note.ADB_ONLY && next != Note.READY) return null
        return next
    }

    /** Called only from the shared core's verified-shell hook. */
    fun verifiedShellNote(last: Note?, manuallyStopped: Boolean, binderReady: Boolean): Note? =
        if (manuallyStopped && !binderReady) lateNote(last, RecoveryLoop.Outcome.ADB_ONLY)
        else null

    data class Facts(
        val on: Boolean, val paired: Boolean, val nearby: Boolean, val wirelessKeptOff: Boolean,
        val mayTurnWirelessOn: Boolean, val shizukuStopped: Boolean,
    )

    fun row(on: Boolean) =
        if (on) "Shizuku starts by itself after a restart" else "Open LocalAdb after a restart"

    const val DETAIL = "After your phone restarts and you unlock it, turn Wireless debugging back on " +
        "and start ADB and Shizuku as soon as Wi-Fi connects, also when you had quit LocalAdb."

    /** The first thing that would stop it, or that nothing does. */
    fun ready(f: Facts): Pair<Boolean, String> = when {
        !f.on -> false to "Off. Shizuku stays stopped after a restart until you open LocalAdb."
        !f.nearby -> false to "Allow Nearby devices for LocalAdb in Android's app permissions."
        !f.paired -> false to "Pair this phone once on Home."
        f.shizukuStopped -> false to "You stopped Shizuku. Press Restart on Home to let it start by itself again."
        f.wirelessKeptOff -> false to "Wireless debugging was set to stay off after a restart. " +
            "Turn this switch off and on to change that."
        !f.mayTurnWirelessOn -> false to "Android has not yet let LocalAdb turn Wireless debugging on. " +
            "It gets that right the next time ADB connects."
        else -> true to "Ready for the next restart"
    }

    fun last(note: Note?, time: String): String? = when (note) {
        null -> null
        Note.WAITING -> "Since the last restart: waiting for Wi-Fi."
        Note.READY -> "Since the last restart: Shizuku was back by $time."
        Note.ADB_ONLY -> "Since the last restart: ADB was back by $time. Shizuku stays stopped, as you left it."
        Note.NO_ROUTE -> "Since the last restart: Wireless debugging is off, so ADB could not start."
        Note.RETRYING -> "Since the last restart: Shizuku is not back yet. Trying again."
        Note.GAVE_UP -> "Since the last restart: Shizuku was not back by $time. Open Home to see why."
    }
}
