package dev.n2k02.localadb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardPresentationTest {
    @Test fun namesOnlyRealKnownLocalAdbPermissions() {
        assertEquals("Nearby Wi-Fi",
            DashboardPresentation.permissionName("android.permission.NEARBY_WIFI_DEVICES"))
        assertEquals("Local network",
            DashboardPresentation.permissionName("android.permission.ACCESS_LOCAL_NETWORK"))
        assertEquals("Secure settings",
            DashboardPresentation.permissionName("android.permission.WRITE_SECURE_SETTINGS"))
        assertEquals("Read Logs",
            DashboardPresentation.permissionName("android.permission.READ_LOGS"))
    }

    @Test fun optionalFileAccessUsesLiveReadbackInExistingPermissionCard() {
        val key = "android.permission.MANAGE_EXTERNAL_STORAGE"
        val base = AdbPermissionBootstrap.State(finished = true,
            granted = setOf("android.permission.NEARBY_WIFI_DEVICES"))
        val denied = DashboardPresentation.withDownloadAccess(base, true, false)
        assertEquals(setOf(key), denied.unavailable)
        assertEquals(1, denied.granted.size)
        val granted = DashboardPresentation.withDownloadAccess(denied, true, true)
        assertEquals(2, granted.granted.size)
        assertTrue(granted.unavailable.isEmpty())
        assertEquals(base, DashboardPresentation.withDownloadAccess(granted, false, true))
        assertEquals("All files access", DashboardPresentation.permissionName(key))
        val screen = java.io.File("src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        val card = screen.substringAfter("title = \"Android permissions\"").substringBefore("AndroidAutoInstallerCard()")
        assertTrue(card.contains("Allow all files access"))
        assertTrue(!card.contains("ModernPanel("))
        assertTrue(screen.contains("Lifecycle.Event.ON_RESUME"))
        val bootstrap = java.io.File("src/main/java/dev/n2k02/localadb/AdbPermissionBootstrap.kt").readText()
        assertTrue(!bootstrap.contains(key))
    }

    @Test fun permissionSummaryReflectsAndroidVerifiedReadback() {
        val granted = setOf("android.permission.ACCESS_LOCAL_NETWORK",
            "android.permission.NEARBY_WIFI_DEVICES")
        val unavailable = setOf("android.permission.WRITE_SECURE_SETTINGS")
        assertEquals("Checking verified Android permissions…",
            DashboardPresentation.permissionSummary(false, granted, unavailable))
        assertEquals("2 granted · 1 unavailable",
            DashboardPresentation.permissionSummary(true, granted, unavailable))
    }

    @Test fun coverageNeverFabricatesFullSuccessWhenDataMissing() {
        assertNull(DashboardPresentation.permissionCoverage(false, 3, 0))
        assertNull(DashboardPresentation.permissionCoverage(true, 0, 0))
        assertNull(DashboardPresentation.permissionCoverage(true, -1, 0))
        assertEquals(1f, DashboardPresentation.permissionCoverage(true, 3, 0)!!, 0.0001f)
        assertEquals(0.5f, DashboardPresentation.permissionCoverage(true, 2, 2)!!, 0.0001f)
    }

    @Test fun installerActionsRespectSelectionActivityAndLiveShizuku() {
        for (selected in listOf(false, true))
            for (busy in listOf(false, true))
                for (pending in listOf(false, true))
                    for (activity in listOf(false, true))
                        for (ready in listOf(false, true)) {
                            val actions = DashboardPresentation.installerActions(selected, busy, pending, activity, ready)
                            val idle = !busy && !pending
                            assertEquals(idle, actions.chooseEnabled)
                            assertEquals(selected, actions.showMethods)
                            assertEquals(idle && selected && activity, actions.systemEnabled)
                            assertEquals(idle && selected && activity && ready, actions.shizukuEnabled)
                        }
    }

    @Test fun installerPrimaryActionReflectsAllStateCombinations() {
        for (selected in listOf(false, true))
            for (busy in listOf(false, true))
                for (pending in listOf(false, true))
                    for (installed in listOf(false, true)) {
                        val expected = when {
                            busy || pending -> DashboardPresentation.InstallerPrimaryAction.NONE
                            !selected || installed -> DashboardPresentation.InstallerPrimaryAction.CHOOSE
                            else -> DashboardPresentation.InstallerPrimaryAction.INSTALL
                        }
                        assertEquals(expected, DashboardPresentation.installerPrimaryAction(
                            selected, busy, pending, installed))
                    }
    }

    @Test fun installerButtonsUseAvailabilityPolicy() {
        val source = java.io.File("src/main/java/dev/n2k02/localadb/AndroidAutoInstallerCard.kt").readText()
        assertTrue(source.contains("if (actions.showMethods) {"))
        assertEquals(2, "enabled = actions.shizukuEnabled".toRegex().findAll(source).count())
        assertTrue(source.contains("enabled = actions.systemEnabled"))
        assertTrue(source.contains("server.serviceReady && !server.starting && !server.stopping"))
    }

    @Test fun homePermissionChipsAlwaysUseVerifiedSets() {
        val screen = java.io.File(
            "src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        val home = screen.substringAfter("private fun HomePage(")
            .substringBefore("private fun SettingsPage(")
        assertTrue(home.contains("permissions.granted.sorted()"))
        assertTrue(home.contains("permissions.unavailable.sorted()"))
        assertTrue(home.contains("DashboardPresentation.permissionName(permission)"))
        assertTrue(home.contains("DashboardPresentation.permissionCoverage("))
        assertTrue(!home.contains("Notifications\""))
        assertTrue(!home.contains("Storage\""))
        assertTrue(!home.contains("Phone\""))
    }

    @Test fun dashboardCountsComeFromLiveAppDiscovery() {
        val source = java.io.File(
            "src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        val home = source.substringAfter("private fun HomePage(")
            .substringBefore("private fun SettingsPage(")
        assertTrue(home.contains("AppAccessRepository.dashboardCounts(context.applicationContext)"))
        val repo = java.io.File("src/main/java/dev/n2k02/localadb/AppAccessRepository.kt").readText()
        val counts = repo.substringAfter("suspend fun dashboardCounts(").substringBefore("suspend fun list(")
        assertTrue(counts.contains("eligiblePackages(context)"))
        assertTrue(counts.contains("if (pkg.shizuku) clients++"))
        assertTrue(counts.contains("pm.checkPermission(it, pkg.packageName)"))
        assertTrue(!counts.contains("loadLabel"))
        assertTrue(!counts.contains("getLaunchIntentForPackage"))
        assertTrue(!counts.contains("isGrantable"))
    }
}
