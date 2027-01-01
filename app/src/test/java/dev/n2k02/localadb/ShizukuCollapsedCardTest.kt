package dev.n2k02.localadb

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ShizukuCollapsedCardTest {
    @Test fun permissionSnapshotFollowsBinderAndNeverWritesPermissions() {
        val dir = File("src/main/java/dev/n2k02/localadb")
        val screen = File(dir, "LocalAdbScreen.kt").readText()
        for (event in listOf("Dead", "Received")) {
            assertTrue(screen.contains("Shizuku.addBinder${event}Listener("))
            assertTrue(screen.contains("Shizuku.removeBinder${event}Listener("))
        }
        val audit = File(dir, "NativeShizukuManager.kt").readText()
            .substringAfter("internal fun shellReport(").substringBefore("internal fun authorityCurrent(")
        assertTrue(audit.contains("it.source.binder === source.binder"))
        assertTrue(audit.contains("it.source.epoch == source.epoch"))
        assertTrue(audit.contains("source.service.checkPermission("))
        assertTrue(!audit.contains("updateFlagsForUid"))
    }

    @Test fun fourMetricsRemainVisibleAndActionsCanCollapse() {
        val source = File("src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        assertTrue(source.contains("var shizukuExpanded by rememberSaveable { mutableStateOf(true) }"))
        assertTrue(source.contains("shizukuExpanded = !shizukuExpanded"))
        assertTrue(source.contains("var shizukuDetailsExpanded by rememberSaveable { mutableStateOf(false) }"))
        assertTrue(source.indexOf("if (shizukuDetailsExpanded) {") < source.indexOf("Text(\"Shizuku start / stop intents\""))

        val header = source.indexOf("title = \"Shizuku server\"")
        val guard = source.indexOf("if (shizukuExpanded) {", header)
        assertTrue(header >= 0 && guard > header)
        listOf("Binder", "Shell", "Eligible apps", "ADB grants").forEach { label ->
            val metric = source.indexOf("HomeMetric(\"$label\"", header)
            assertTrue("$label must remain outside collapsed section", metric in (header + 1) until guard)
        }
        // The count is a PackageManager scan of eligible API-declaring apps,
        // not a server-side live Binder session count.
        assertTrue(source.contains("AppAccessRepository.dashboardCounts(context.applicationContext)"))
        assertTrue(source.indexOf("HomeMetric(\"Eligible apps\"", header) < guard)
        val stop = source.indexOf("NativeShizukuManager.stop(context)", guard)
        val restart = source.indexOf("NativeShizukuManager.restart(context)", guard)
        val helper = source.indexOf("LocalHelperDiagnostics.start(context)", guard)
        val token = source.indexOf("Text(\"Shizuku start / stop intents\"", guard)
        assertTrue(stop > guard && restart > guard && helper > guard && token > guard)
    }
}
