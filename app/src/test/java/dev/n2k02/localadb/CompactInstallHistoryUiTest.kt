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
        assertFalse(source.contains("TextButton("))
    }
}
