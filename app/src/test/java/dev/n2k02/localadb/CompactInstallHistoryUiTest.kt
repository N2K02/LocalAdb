package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CompactInstallHistoryUiTest {
    @Test fun onlyVerifiedInstallUsesSuccessAccent() {
        assertEquals(DashboardTone.GOOD, installationHistoryTone("Installed"))
        assertEquals(DashboardTone.ERROR, installationHistoryTone("Failed"))
        assertEquals(DashboardTone.NEUTRAL, installationHistoryTone("Cancelled"))
        for (status in listOf("Pending / not verified", "Not verified", "Interrupted / not verified",
            "Cancelled / not verified", "", "Unknown")) {
            assertEquals(DashboardTone.WARN, installationHistoryTone(status))
        }
    }

    @Test fun deletionProtectsActiveAndRecentPendingAttempts() {
        val now = 2_000_000L
        val old = now - ApkInstallPolicy.ABANDONED_APK_AGE_MS
        assertTrue(ApkInstallPolicy.canDeleteHistory(true, now, now, false))
        assertFalse(ApkInstallPolicy.canDeleteHistory(true, now, now, true))
        assertFalse(ApkInstallPolicy.canDeleteHistory(false, now, now, false))
        assertFalse(ApkInstallPolicy.canDeleteHistory(false, old, now, true))
        assertTrue(ApkInstallPolicy.canDeleteHistory(false, old, now, false))
        assertFalse(ApkInstallPolicy.canDeleteHistory(false, 0, now, false))
    }

    @Test fun cleanupRecognizesOnlyExactPrivateSessionFilenames() {
        val id = "12345678-1234-1234-1234-123456789abc"
        assertEquals(id, ApkInstallPolicy.temporarySession("$id.apk", false))
        assertEquals(id, ApkInstallPolicy.temporarySession("$id.partial", true))
        assertNull(ApkInstallPolicy.temporarySession("$id.partial", false))
        for (name in listOf("selected.apk", "other.apk", "../$id.apk", "$id.apk.bak", "$id/APK.apk")) {
            assertNull(ApkInstallPolicy.temporarySession(name, true))
        }
    }

    @Test fun versionTextRetainsAvailableVersionAndCode() {
        assertEquals("1.2 (12)", installationHistoryVersion("1.2", 12))
        assertEquals("1.2", installationHistoryVersion("1.2", null))
        assertEquals("(12)", installationHistoryVersion("", 12))
        assertEquals("Unknown / not installed", installationHistoryVersion(" ", null))
    }

    @Test fun compactRowsKeepFullDetailsAvailableOnExpansion() {
        val source = File("src/main/java/dev/n2k02/localadb/InstallHistoryPage.kt").readText()
        assertTrue(source.contains("rememberSaveable { mutableStateOf(false) }"))
        assertTrue(source.contains("heightIn(min = 48.dp)"))
        assertTrue(source.contains("vertical = 8.dp"))
        assertTrue(source.contains("items(filtered, key ="))
        val details = source.substringAfter("if (expanded) {")
        for (label in listOf("Package", "Previous", "Method", "Date", "APK", "Installation details", "Activity")) {
            assertTrue(label, details.contains(label))
        }
        assertTrue(details.contains("optJSONArray(\"stages\")"))
        assertFalse(source.contains("TextButton(onClick = { expanded"))
        assertTrue(source.contains("Delete all installation records and temporary APKs"))
        assertTrue(source.contains("DeleteOutline"))
    }
}
