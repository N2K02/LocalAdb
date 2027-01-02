package dev.n2k02.localadb

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModernUiContractTest {
    private fun contrast(a: Color, b: Color): Float {
        val x = a.luminance()
        val y = b.luminance()
        return (maxOf(x, y) + 0.05f) / (minOf(x, y) + 0.05f)
    }

    @Test fun statusInkIsReadableOnRepresentativeLightAndDarkSurfaces() {
        DashboardTone.entries.forEach { tone ->
            assertTrue(tone.name, contrast(tone.inkFor(true), Color(0xFFF1F1F1)) >= 4.5f)
            assertTrue(tone.name, contrast(tone.inkFor(false), Color(0xFF252525)) >= 4.5f)
        }
    }

    @Test fun approvedMockupUsesRealActionsAndLivePermissionCounts() {
        val home = File("src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        val ui = File("src/main/java/dev/n2k02/localadb/ModernDashboardUi.kt").readText()
        val activity = File("src/main/java/dev/n2k02/localadb/MainActivity.kt").readText()
        assertTrue(activity.contains("N2K02Theme { LocalAdbScreen"))
        assertTrue(!ui.contains("LocalAdbVisualTheme"))
        assertTrue(!ui.contains("0xFF0C0E16"))
        assertTrue(ui.contains("INFO -> MaterialTheme.colorScheme.primary"))
        assertTrue(ui.contains("FontWeight.SemiBold"))
        assertTrue(home.contains("AdbHomeSetupCard()"))
        assertTrue(!home.contains("Set up ADB (onboarding)"))
        val setup = File("src/main/java/dev/n2k02/localadb/AdbHomeSetupCard.kt").readText()
        assertTrue(setup.indexOf("if (state.connected) return") in 0 until setup.indexOf("AdbHomeSetupPage(adb, accessibilityEnabled"))
        assertTrue(home.contains("permissions.granted.size"))
        assertTrue(home.contains("if (shizukuDetailsExpanded)"))
        assertTrue(home.contains("AndroidAutoInstallerCard()"))
        assertTrue(!home.contains("Manage all files"))
    }

    @Test fun interactionsKeepExplicitAccessibilityAndBoundedAnimation() {
        fun source(name: String) = File("src/main/java/dev/n2k02/localadb/$name").readText()
        val controls = source("CompactControls.kt")
        assertTrue(controls.contains("animateDpAsState"))
        assertTrue(controls.contains("role = Role.Switch"))
        assertTrue(controls.contains("IconButton(onClick = { onValueChange"))
        assertTrue(controls.contains("size(width = 48.dp, height = 48.dp)"))
        val dashboard = source("ModernDashboardUi.kt")
        assertTrue(!dashboard.contains("Brush.linearGradient"))
        assertTrue(dashboard.contains("animateColorAsState"))
        val screen = source("LocalAdbScreen.kt")
        assertTrue(screen.contains("Modifier.animateContentSize()"))
        assertTrue(screen.contains("Icons.Rounded.ChevronRight"))
    }
}
