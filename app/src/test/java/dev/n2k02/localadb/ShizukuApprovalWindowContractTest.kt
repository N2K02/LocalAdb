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
