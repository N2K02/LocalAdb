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
        assertEquals(AndroidAutoInstallPolicy.Path.APP, CarApkInspection.automaticPath())
        val dir = File("src/main/java/dev/n2k02/localadb")
        val card = File(dir, "AndroidAutoInstallerCard.kt").readText()
        val activity = File(dir, "MainActivity.kt").readText()
        val controller = File(dir, "AndroidAutoPackageInstaller.kt").readText()
        val inspection = File(dir, "CarApkInspection.kt").readText()
        assertTrue(card.contains("activity?.installRecommendedApk()"))
        assertTrue(card.contains("if (showMethods)"))
        assertTrue(activity.contains("installRecommended(this, packageInstaller::launch)"))
        assertTrue(controller.contains("launch(activity, CarApkInspection.automaticPath(), openInstaller)"))
        assertTrue(inspection.contains("getResourcesForApplication(archiveInfo).getXml(id)"))
        assertTrue(inspection.contains("setPackage(HOST_PACKAGE)"))
    }
}
