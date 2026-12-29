package dev.n2k02.localadb

import android.content.Context
import android.content.pm.PackageManager
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import dev.n2k02.adb.core.AdbNetworkAccess
import dev.n2k02.adb.core.AdbOption
import java.util.Date

/** What came of the last restart, so the app can say why Shizuku is not back. */
internal object StartupReport {
    enum class Note { WAITING, READY, NO_ROUTE, RETRYING, GAVE_UP }

    private const val PREFS = "localadb_startup"
    private const val NOTE = "note"
    private const val AT = "at"
    private const val BOOT = "boot"
    private const val MISSES = "misses"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun save(c: Context, note: Note) = prefs(c).edit().putString(NOTE, note.name)
        .putLong(AT, System.currentTimeMillis()).putInt(BOOT, AdbSettings.boot(c)).apply()

    fun waiting(c: Context) = save(c, Note.WAITING)
    fun record(c: Context, outcome: UnattendedRecovery.Outcome, again: Boolean) {
        noteFor(outcome, again)?.let { save(c, it) }
    }
    /** The 15-minute check finished what the start after the restart could not. */
    fun recordLateSuccess(c: Context) {
        if (last(c)?.first.let { it != null && it != Note.READY }) save(c, Note.READY)
    }
    fun noteFor(outcome: UnattendedRecovery.Outcome, again: Boolean): Note? = when (outcome) {
        UnattendedRecovery.Outcome.READY -> Note.READY
        UnattendedRecovery.Outcome.NO_ROUTE -> Note.NO_ROUTE
        UnattendedRecovery.Outcome.GAVE_UP -> if (again) Note.RETRYING else Note.GAVE_UP
        UnattendedRecovery.Outcome.STOPPED -> null
    }

    /** The note and its time, only while it is about the current restart. */
    fun last(c: Context): Pair<Note, Long>? {
        val p = prefs(c)
        if (p.getInt(BOOT, -1) != AdbSettings.boot(c)) return null
        val note = Note.entries.firstOrNull { it.name == p.getString(NOTE, null) } ?: return null
        return note to p.getLong(AT, 0L)
    }

    fun misses(c: Context) = prefs(c).getInt(MISSES, 0)
    fun setMisses(c: Context, count: Int) {
        if (misses(c) != count) prefs(c).edit().putInt(MISSES, count).apply()
    }
}

internal object StartupText {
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

    fun last(note: StartupReport.Note?, time: String): String? = when (note) {
        null -> null
        StartupReport.Note.WAITING -> "Since the last restart: waiting for Wi-Fi."
        StartupReport.Note.READY -> "Since the last restart: Shizuku came back at $time."
        StartupReport.Note.NO_ROUTE -> "Since the last restart: Wireless debugging is off, so ADB could not start."
        StartupReport.Note.RETRYING -> "Since the last restart: not connected yet. Trying again."
        StartupReport.Note.GAVE_UP -> "Since the last restart: ADB did not connect by $time. Open Home to check the pairing."
    }
}

private fun startupFacts(c: Context) = StartupText.Facts(
    on = AdbSettings.get(c, AdbSettings.Option.START_ON_BOOT),
    paired = AdbSettings.paired(c),
    nearby = AdbNetworkAccess.granted(c),
    wirelessKeptOff = !AdbSettings.get(c, AdbSettings.Option.RESTORE_AFTER_RESTART),
    mayTurnWirelessOn = c.checkSelfPermission("android.permission.WRITE_SECURE_SETTINGS") ==
        PackageManager.PERMISSION_GRANTED,
    shizukuStopped = NativeShizukuManager.manuallyStopped(c),
)

@Composable
internal fun StartupPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current.applicationContext
    var on by remember { mutableStateOf(AdbSettings.get(context, AdbSettings.Option.START_ON_BOOT)) }
    // The permission follows the switch a moment later, once the shell has confirmed it.
    val permissions by AdbPermissionBootstrap.state.collectAsState()
    val shizuku by NativeShizukuManager.state.collectAsState()
    val (ready, status) = remember(on, permissions, shizuku) { StartupText.ready(startupFacts(context)) }
    val last = remember(on, permissions, shizuku) {
        StartupReport.last(context)?.let { (note, at) ->
            StartupText.last(note, DateFormat.getTimeFormat(context).format(Date(at)))
        }
    }
    fun change(enabled: Boolean) {
        on = enabled
        SharedAdbHostAdapter.core(context).preferences.setEnabled(AdbOption.START_ON_BOOT, enabled)
    }
    Column(
        modifier.fillMaxSize().verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Card(Modifier.fillMaxWidth()) {
            ListItem(
                headlineContent = { Text("Start on boot") },
                supportingContent = { Text(StartupText.DETAIL) },
                leadingContent = { Icon(Icons.Rounded.RestartAlt, contentDescription = null) },
                trailingContent = { Switch(checked = on, onCheckedChange = ::change) },
                modifier = Modifier.clickable { change(!on) },
            )
        }
        Card(Modifier.fillMaxWidth()) {
            ListItem(
                headlineContent = { Text(status) },
                supportingContent = last?.let { { Text(it) } },
                leadingContent = {
                    Icon(if (ready) Icons.Rounded.CheckCircle else Icons.Rounded.Info, contentDescription = null)
                },
            )
        }
    }
}
