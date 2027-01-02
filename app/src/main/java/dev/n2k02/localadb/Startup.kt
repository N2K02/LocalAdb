package dev.n2k02.localadb

import android.content.Context
import android.content.SharedPreferences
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
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    private const val PREFS = "localadb_startup"
    private const val NOTE = "note"
    private const val AT = "at"
    private const val BOOT = "boot"
    private const val MISSES = "misses"

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private fun save(c: Context, note: StartupText.Note) = prefs(c).edit().putString(NOTE, note.name)
        .putLong(AT, System.currentTimeMillis()).putInt(BOOT, AdbSettings.boot(c)).apply()

    fun waiting(c: Context) = save(c, StartupText.Note.WAITING)
    @Synchronized fun record(c: Context, outcome: RecoveryLoop.Outcome, again: Boolean) {
        StartupText.workerNote(last(c)?.first, outcome, again)?.let { save(c, it) }
    }
    /** The 15-minute check may find what the start after the restart had not reached yet. */
    @Synchronized fun recordLate(c: Context, outcome: RecoveryLoop.Outcome) {
        StartupText.lateNote(last(c)?.first, outcome)?.let { save(c, it) }
    }

    // A confirmed shell connection may finish after the boot worker returns.
    // Only complete a current-boot report, and never infer Shizuku readiness.
    @Synchronized fun recordVerifiedShell(c: Context, manuallyStopped: Boolean, binderReady: Boolean) {
        StartupText.verifiedShellNote(last(c)?.first, manuallyStopped, binderReady)
            ?.let { save(c, it) }
    }

    fun observe(c: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs(c).registerOnSharedPreferenceChangeListener(listener)
    fun removeObserver(c: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs(c).unregisterOnSharedPreferenceChangeListener(listener)

    /** The note and its time, only while it is about the current restart. */
    fun last(c: Context): Pair<StartupText.Note, Long>? {
        val p = prefs(c)
        if (p.getInt(BOOT, -1) != AdbSettings.boot(c)) return null
        val note = StartupText.Note.entries.firstOrNull { it.name == p.getString(NOTE, null) } ?: return null
        return note to p.getLong(AT, 0L)
    }

    fun misses(c: Context) = prefs(c).getInt(MISSES, 0)
    fun setMisses(c: Context, count: Int) {
        if (misses(c) != count) prefs(c).edit().putInt(MISSES, count).apply()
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
    val permissions by AdbPermissionBootstrap.state.collectAsStateWithLifecycle()
    val shizuku by NativeShizukuManager.state.collectAsStateWithLifecycle()
    val (ready, status) = remember(on, permissions, shizuku) { StartupText.ready(startupFacts(context)) }
    var report by remember(context) { mutableStateOf(StartupReport.last(context)) }
    DisposableEffect(context) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            report = StartupReport.last(context)
        }
        StartupReport.observe(context, listener)
        report = StartupReport.last(context)
        onDispose { StartupReport.removeObserver(context, listener) }
    }
    val last = remember(report) {
        report?.let { (note, at) ->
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
