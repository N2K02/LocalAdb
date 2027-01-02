package dev.n2k02.localadb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The transport and embedded Binder server must not share misleading UI labels. */
class ConnectionNamingContractTest {
    private fun source(name: String) = listOf(
        File("src/main/java/dev/n2k02/localadb/$name.kt"),
        File("app/src/main/java/dev/n2k02/localadb/$name.kt")
    ).first { it.isFile }.readText()

    @Test fun homeDistinguishesAdbTransportFromShizukuServer() {
        val screen = source("LocalAdbScreen")
        assertTrue(screen.contains("title = \"ADB connection\""))
        assertTrue(screen.contains("title = \"Shizuku server\""))
        assertTrue(screen.contains("Embedded Shizuku server · UID 2000"))
        assertTrue(screen.contains("Shizuku starts automatically after ADB verifies"))
        assertTrue(screen.contains("Start Shizuku"))
        assertTrue(screen.contains("Stop Shizuku"))
        assertTrue(screen.contains("adb shell am broadcast -a "))
        assertTrue(screen.contains("HomeMetric(\"ADB grants\""))
        assertFalse(screen.contains("ADB manager"))
        assertFalse(screen.contains("Embedded ADB server"))
    }

    @Test fun installerNamesMatchActualShizukuBackend() {
        val card = source("AndroidAutoInstallerCard")
        val installer = source("AndroidAutoPackageInstaller")
        assertTrue(card.contains("Shizuku assisted"))
        assertTrue(card.contains("Shizuku direct"))
        assertTrue(card.contains("Android system installer"))
        assertTrue(card.contains("server.serviceReady -> \"Shizuku ready\""))
        assertTrue(installer.contains("Shizuku.UserServiceArgs"))
        assertTrue(installer.contains("Installed using Shizuku shell"))
        assertFalse(card.contains("Direct ADB"))
        assertTrue(source("ApkInstallViewModel").contains("Shizuku is not ready"))
        assertTrue(source("ApkInstallActivity").contains("Text(\"Install with Shizuku\")"))
        assertTrue(source("ApkInstallForegroundService").contains("Installing via Shizuku"))
    }

    @Test fun adbConsoleRemainsExplicitlyAdb() {
        assertTrue(source("LocalAdbScreen").contains("Page.ADB -> \"ADB console\""))
        assertTrue(source("AdbConsolePage").contains("Executing through authorized ADB shell"))
        assertTrue(source("AppsPage").contains("Connect ADB to edit Android permissions"))
    }
}
