package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class CarApkInspectionTest {
    @Test fun declarationStatesNeverClaimHostApproval() {
        assertEquals(CarApkInspection.Declaration.ABSENT, CarApkInspection.declarationSummary(false, false))
        assertEquals(CarApkInspection.Declaration.ABSENT, CarApkInspection.declarationSummary(false, true))
        assertEquals(CarApkInspection.Declaration.UNREADABLE, CarApkInspection.declarationSummary(true, false))
        assertEquals(CarApkInspection.Declaration.DECLARED, CarApkInspection.declarationSummary(true, true))
        assertEquals("Declared car capabilities: media, template",
            CarApkInspection.Report(CarApkInspection.Declaration.DECLARED,
                listOf("media", "template")).summary)
        assertTrue(CarApkInspection.Report(CarApkInspection.Declaration.UNREADABLE).summary.contains("could not be read"))
    }

    @Test fun capabilityLabelsAreBoundedAndDeduplicated() {
        assertEquals(listOf("media", "template"),
            CarApkInspection.normalizeCapabilities(listOf("media", " template ", "media", "", "bad label", "<xml>")))
        assertEquals(16, CarApkInspection.normalizeCapabilities((1..40).map { "test-" + it }).size)
    }

    @Test fun recommendedPathAlwaysUsesSystemConfirmation() {
        assertEquals(AndroidAutoInstallPolicy.Path.SHELL, CarApkInspection.automaticPath(true))
        assertEquals(AndroidAutoInstallPolicy.Path.APP, CarApkInspection.automaticPath(false))
        for (sdk in listOf(29, 34, 35, 36, 37)) {
            assertTrue(CarApkInspection.requiresInstallApproval(AndroidAutoInstallPolicy.Path.APP, sdk))
            assertEquals(sdk <= 34,
                CarApkInspection.requiresInstallApproval(AndroidAutoInstallPolicy.Path.SHELL, sdk))
        }
        val dir = File("src/main/java/dev/n2k02/localadb")
        val card = File(dir, "AndroidAutoInstallerCard.kt").readText()
        val activity = File(dir, "MainActivity.kt").readText()
        val controller = File(dir, "AndroidAutoPackageInstaller.kt").readText()
        val inspection = File(dir, "CarApkInspection.kt").readText()
        assertTrue(card.contains("activity?.installRecommendedApk()"))
        assertTrue(card.contains("if (showMethods)"))
        assertTrue(activity.contains("installRecommended(this, packageInstaller::launch, installApproval::launch)"))
        assertTrue(controller.contains("requestInstall(activity, CarApkInspection.automaticPath(shellReady()), true"))
        assertTrue(controller.contains("Shizuku.getUid() == Process.SHELL_UID"))
        assertTrue(controller.contains("val pending = awaitingInstallApproval ?: return"))
        assertTrue(controller.contains("archive !== pending.selected"))
        assertTrue(controller.contains("if (!activity.packageManager.canRequestPackageInstalls())"))
        assertTrue(controller.contains("while (attempt === session)"))
        assertTrue(controller.contains("delay(8_000)"))
        assertFalse(card.contains("Text(\"Check result\")"))
        val popup = File(dir, "ApkInstallActivity.kt").readText()
        assertTrue(popup.contains("model.permissionRequired()\n            requestUnknownSources()"))
        assertTrue(inspection.contains("getResourcesForApplication(archiveInfo).getXml(id)"))
        assertTrue(inspection.contains("setPackage(HOST_PACKAGE)"))
    }
}
