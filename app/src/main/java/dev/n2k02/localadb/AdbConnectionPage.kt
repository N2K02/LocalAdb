package dev.n2k02.localadb

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.n2k02.adb.core.AdbConnectionSettingsPage
import dev.n2k02.adb.core.AdbPageLifecycle

/** Exactly the same ADB Settings cards and toggles as every shared-core app. */
@Composable
internal fun AdbConnectionPage(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val adb = remember(context.applicationContext) {
        SharedAdbHostAdapter.core(context)
    }
    val lifecycle = LocalLifecycleOwner.current
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) resumeTick++
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose { lifecycle.lifecycle.removeObserver(observer) }
    }
    // Reuse the already configured LocalAdb accessibility reader, not a second
    // service declared by a dependency.
    val accessibilityEnabled = remember(resumeTick) {
        dev.n2k02.adb.core.SharedAdbPairingAccessibilityService.isEnabled(
            context, AdbPairingAccessibilityService::class.java
        )
    }
    // "Start on boot" and "Restore after restart" are one choice, so changing either redraws both.
    // The outer lifecycle keeps the connection's owner while the shared page is rebuilt.
    AdbPageLifecycle(adb)
    var startOnBoot by remember { mutableStateOf(startChoice(context)) }
    DisposableEffect(context) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            startOnBoot = startChoice(context)
        }
        AdbSettings.onOptionsChanged(context, listener)
        onDispose { AdbSettings.removeOptionsListener(context, listener) }
    }
    Column(modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        key(startOnBoot) {
            AdbConnectionSettingsPage(
                adb = adb,
                accessibilityEnabled = accessibilityEnabled,
                onOpenAccessibility = {
                    runCatching { context.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
                },
            )
        }
        ResilienceCard()
    }
}

private fun startChoice(context: Context) =
    AdbSettings.get(context, AdbSettings.Option.START_ON_BOOT) to
        AdbSettings.get(context, AdbSettings.Option.RESTORE_AFTER_RESTART)
