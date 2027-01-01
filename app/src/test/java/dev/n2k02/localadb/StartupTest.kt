package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class StartupTest {
    @Test fun switchHasItsOwnPlaceInSettings() {
        val screen = File("src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        val settings = screen.substringAfter("private fun SettingsPage(").substringBefore("private fun UpdatesPage(")
        assertTrue(settings.contains("Text(\"Start on boot\")"))
        assertTrue(settings.contains("onNavigate(Page.STARTUP)"))
        assertTrue(screen.contains("Page.STARTUP -> StartupPage("))
    }

    @Test fun bootReportUpdatesIndependentlyOfOtherUiState() {
        val source = File("src/main/java/dev/n2k02/localadb/Startup.kt").readText()
        assertTrue(source.contains("StartupReport.observe(context, listener)"))
        assertTrue(source.contains("report = StartupReport.last(context)"))
        assertTrue(source.contains("onDispose { StartupReport.removeObserver(context, listener) }"))
        val hook = File("src/main/java/dev/n2k02/localadb/SharedAdbHostAdapter.kt").readText()
            .substringAfter("override suspend fun onVerifiedShell()")
            .substringBefore("override suspend fun onRestoreAfterRestartChanged")
        assertTrue(hook.contains("adb.state.value.connected && NativeShizukuManager.manuallyStopped(app)"))
        assertTrue(hook.contains("StartupReport.recordVerifiedShell("))
        assertTrue(hook.contains("binderReady = NativeShizukuManager.serving(app)"))
    }

    @Test fun switchingBootStartOffKeepsThePermissionTheShieldNeeds() {
        assertTrue(SharedAdbHostAdapter.mayChangeSecureSettings(grant = true, shieldOn = true))
        assertTrue(SharedAdbHostAdapter.mayChangeSecureSettings(grant = false, shieldOn = false))
        assertFalse(SharedAdbHostAdapter.mayChangeSecureSettings(grant = false, shieldOn = true))
    }
}
