package dev.n2k02.localadb

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

class ShizukuApprovalWindowContractTest {
    private fun file(path: String) = listOf(File(path), File("app/$path")).first { it.isFile }

    private fun xml(path: String, element: String): List<Element> =
        DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file(path))
            .getElementsByTagName(element).let { nodes ->
                (0 until nodes.length).map { nodes.item(it) as Element }
            }

    @Test fun approvalHasAnIsolatedTranslucentHostWithoutAStartingWindow() {
        val activity = xml("src/main/AndroidManifest.xml", "activity")
            .single { it.getAttribute("android:name") == ".ShizukuApprovalActivity" }
        assertEquals("@style/Theme.LocalAdb.ShizukuApproval", activity.getAttribute("android:theme"))
        assertEquals("true", activity.getAttribute("android:excludeFromRecents"))
        assertTrue(activity.hasAttribute("android:taskAffinity"))
        assertEquals("", activity.getAttribute("android:taskAffinity"))
        assertEquals("android.permission.INTERACT_ACROSS_USERS_FULL", activity.getAttribute("android:permission"))
        assertEquals("true", activity.getAttribute("android:exported"))

        val styles = xml("src/main/res/values/styles.xml", "style")
        val approval = styles.single { it.getAttribute("name") == "Theme.LocalAdb.ShizukuApproval" }
        assertEquals("Theme.LocalAdb.ApkInstaller", approval.getAttribute("parent"))
        val host = styles.single { it.getAttribute("name") == approval.getAttribute("parent") }
        fun attributes(style: Element): Map<String, String> {
            val nodes = style.getElementsByTagName("item")
            return (0 until nodes.length).associate {
                val item = nodes.item(it) as Element
                item.getAttribute("name") to item.textContent
            }
        }
        assertEquals("true", attributes(approval)["android:windowDisablePreview"])
        assertEquals("true", attributes(host)["android:windowIsTranslucent"])
        assertEquals("@android:color/transparent", attributes(host)["android:windowBackground"])
        assertEquals("false", attributes(host)["android:backgroundDimEnabled"])
    }

    @Test fun releaseApprovalStateModelRetainsConstructorAndValidRuleComments() {
        val rules = file("proguard-rules.pro").readText()
        assertTrue(rules.contains("-keep class dev.n2k02.localadb.ShizukuApprovalSessionModel { public <init>(); }"))
        assertFalse(rules.lineSequence().any { it.trimStart().startsWith("//") })
    }

    @Test fun disposableConsentFixtureHasExactAccessibleLabelAndNoPrivilegedCommand() {
        val fixture = file("../permission-smoke/src/main/java/dev/n2k02/localadb/permissionsmoke/MainActivity.java").readText()
        assertTrue(fixture.contains("request.setText(\"Request Shizuku access\")"))
        assertTrue(fixture.contains("request.setAllCaps(false)"))
        assertTrue(fixture.contains("Shizuku.requestPermission("))
        assertFalse(fixture.contains("newProcess("))
        assertFalse(fixture.contains("ShizukuBinderWrapper"))
        val driver = file("../scripts/live_permission.py").readText()
        assertTrue(driver.contains("tap(\"Request Shizuku access\")"))
        assertTrue(driver.contains("fixture receives fresh upstream result callback"))
        assertTrue(driver.contains("manager verifies pre-operation readback"))
        assertTrue(driver.contains("manager confirms exact upstream permission readback"))
        assertTrue(driver.contains("fixture accessible toggle must match real server readback"))
        val controls = file("src/main/java/dev/n2k02/localadb/CompactControls.kt").readText()
        val toggle = controls.substringAfter("internal fun CompactPermissionSwitch(")
        assertTrue(toggle.contains("value = checked"))
        assertTrue(toggle.contains("role = Role.Switch"))
        assertTrue(toggle.contains("toggleableState = if (checked) ToggleableState.On else ToggleableState.Off"))
        assertTrue(toggle.contains("accessibilityLabel?.let { contentDescription = it }"))
    }

    @Test fun dialogDrawsNoBackdropAndRetainsConsentAndCancellation() {
        val source = file("src/main/java/dev/n2k02/localadb/ShizukuApprovalActivity.kt").readText()
        val dialog = source.substringAfter("        setContent {").substringBefore("override fun onDestroy()")
        assertEquals(1, Regex("AlertDialog[(]").findAll(dialog).count())
        assertFalse(dialog.contains("Surface("))
        assertFalse(dialog.contains("fillMaxSize("))
        assertTrue(dialog.contains("onDismissRequest = { respond(false, false) }"))
        assertTrue(dialog.contains("dismissOnBackPress = true"))
        assertTrue(dialog.contains("dismissOnClickOutside = true"))
        assertTrue(dialog.contains("usePlatformDefaultWidth = true"))
        assertTrue(dialog.contains("TextButton(onClick = { respond(true, true) })"))
        assertTrue(dialog.contains("TextButton(onClick = { respond(false, false) })"))
        assertTrue(source.contains("if (answered) return"))
        assertTrue(source.contains("!isChangingConfigurations && !answered"))
        assertTrue(source.indexOf("application.uid != requestUid") in 0 until source.indexOf("        setContent {"))
    }
}
