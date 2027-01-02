package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test

class ApkInstallPopupPolicyTest {
    @Test fun onlyRealTransferProgressIsShown() {
        assertNull(ApkInstallPopupPolicy.transferPercent(emptyList()))
        assertNull(ApkInstallPopupPolicy.transferPercent(listOf("fake 75% transferred")))
        assertNull(ApkInstallPopupPolicy.transferPercent(listOf("pm install-write: 101% transferred")))
        assertEquals(0, ApkInstallPopupPolicy.transferPercent(listOf("pm install-write: 0% transferred")))
        assertEquals(75, ApkInstallPopupPolicy.transferPercent(listOf(
            "10:00:01  pm install-write: 0% transferred", "10:00:03  pm install-write: 75% transferred")))
        assertEquals(100, ApkInstallPopupPolicy.transferPercent(listOf("pm install-write: 100% transferred")))
    }

    @Test fun packageCommitIsNotTransferProgress() {
        assertFalse(ApkInstallPopupPolicy.isFinalizing(null))
        assertFalse(ApkInstallPopupPolicy.isFinalizing("pm install-write: 75% transferred"))
        for (stage in listOf("pm install-write: completed", "pm install-commit: starting",
            "pm install-commit: completed", "Verifying installed package version",
            "Shizuku shell installer returned: Success", "ADB package manager returned")) {
            assertTrue(stage, ApkInstallPopupPolicy.isFinalizing(stage))
        }
    }

    @Test fun progressLabelsDescribeRealStagesWithoutShellCommands() {
        assertEquals("Preparing installation", ApkInstallPopupPolicy.stageLabel(null))
        assertEquals("Checking APK compatibility", ApkInstallPopupPolicy.stageLabel("Validating APK compatibility and signature"))
        assertEquals("Connecting to Shizuku", ApkInstallPopupPolicy.stageLabel("Starting Shizuku installation service"))
        assertEquals("Preparing installation", ApkInstallPopupPolicy.stageLabel("pm install-create: completed"))
        assertEquals("Transferring APK", ApkInstallPopupPolicy.stageLabel("10:00:01  pm install-write: 75% transferred"))
        assertEquals("APK transferred", ApkInstallPopupPolicy.stageLabel("pm install-write: completed"))
        assertEquals("Closing app before update", ApkInstallPopupPolicy.stageLabel("Closing app before package update"))
        assertTrue(ApkInstallPopupPolicy.isFinalizing("App closed before package update"))
        assertEquals("Applying package", ApkInstallPopupPolicy.stageLabel("pm install-commit: starting"))
        assertEquals("Checking installed version", ApkInstallPopupPolicy.stageLabel("Verifying installed package version"))
        assertEquals("Waiting for Android installer", ApkInstallPopupPolicy.stageLabel("Opening Android package installer"))
    }

    @Test fun onlyVerifiedOtherPackagesHaveManualOpenAction() {
        assertFalse(ApkInstallPopupPolicy.canOpenInstalledApp(false, "example.app", "example.installer"))
        assertFalse(ApkInstallPopupPolicy.canOpenInstalledApp(true, "", "example.installer"))
        assertFalse(ApkInstallPopupPolicy.canOpenInstalledApp(true, "example.installer", "example.installer"))
        assertTrue(ApkInstallPopupPolicy.canOpenInstalledApp(true, "example.app", "example.installer"))
    }
}
