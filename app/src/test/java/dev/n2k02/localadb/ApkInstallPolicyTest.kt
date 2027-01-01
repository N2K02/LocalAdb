package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class ApkInstallPolicyTest {
    @Test fun onlyExactMediaStoreDownloadRowsQualifyForAutomaticRetry() {
        fun accepts(parts: List<String>, authority: String = "media", extra: Boolean = false) =
            ApkInstallPolicy.isDownloadUri("content", authority, parts, extra)
        org.junit.Assert.assertTrue(accepts(listOf("external", "downloads", "40646")))
        org.junit.Assert.assertTrue(accepts(listOf("external_primary", "downloads", "1")))
        org.junit.Assert.assertFalse(accepts(listOf("external", "file", "40646")))
        org.junit.Assert.assertFalse(accepts(listOf("external", "downloads", "0")))
        org.junit.Assert.assertFalse(accepts(listOf("external", "downloads", "40646", "other")))
        org.junit.Assert.assertFalse(accepts(listOf("external", "downloads", "40646"), "other"))
        org.junit.Assert.assertFalse(accepts(listOf("external", "downloads", "40646"), extra = true))
    }

    @Test fun deniedOrExpiredUriCanBeReselectedWithoutExposingProviderDetails() {
        val secret = "content://media/external/downloads/40646"
        val denied = ApkInstallPolicy.stagingError(true, false, secret)
        val missing = ApkInstallPolicy.stagingError(false, true, secret)
        org.junit.Assert.assertTrue(denied.contains("Downloads"))
        org.junit.Assert.assertTrue(missing.contains("Choose"))
        org.junit.Assert.assertFalse(denied.contains(secret))
        org.junit.Assert.assertFalse(missing.contains(secret))
        org.junit.Assert.assertTrue(ApkInstallPolicy.canReselect(true, false))
        org.junit.Assert.assertFalse(ApkInstallPolicy.canReselect(false, false))
        org.junit.Assert.assertFalse(ApkInstallPolicy.canReselect(true, true))
    }

    @Test fun acceptsOnlyCanonicalSessionIds() {
        val good = UUID.randomUUID().toString()
        assertTrue(ApkInstallPolicy.validSession(good))
        assertFalse(ApkInstallPolicy.validSession("selected"))
        assertFalse(ApkInstallPolicy.validSession("../selected"))
        assertFalse(ApkInstallPolicy.validSession(good.uppercase()))
        assertFalse(ApkInstallPolicy.validSession("$good/evil"))
        assertFalse(ApkInstallPolicy.validSession(""))
    }

    @Test fun uniqueRequestsNeverShareAnId() {
        val a = UUID.randomUUID().toString()
        val b = UUID.randomUUID().toString()
        assertNotEquals(a, b)
        assertTrue(ApkInstallPolicy.validSession(a))
        assertTrue(ApkInstallPolicy.validSession(b))
    }

    @Test fun fileLengthIsStrictlyBounded() {
        assertFalse(ApkInstallPolicy.validLength(0))
        assertFalse(ApkInstallPolicy.validLength(-1))
        assertTrue(ApkInstallPolicy.validLength(1))
        assertTrue(ApkInstallPolicy.validLength(ApkInstallPolicy.MAX_APK_BYTES))
        assertFalse(ApkInstallPolicy.validLength(ApkInstallPolicy.MAX_APK_BYTES + 1))
    }

    @Test fun doesNotConfuseExistingAppWithFreshInstallation() {
        assertFalse(ApkInstallPolicy.installedChanged(null, null, null, null))
        assertFalse(ApkInstallPolicy.installedChanged(12, 100, 12, 100))
        assertTrue(ApkInstallPolicy.installedChanged(null, null, 1, 100))
        assertTrue(ApkInstallPolicy.installedChanged(12, 100, 13, 110))
        assertTrue(ApkInstallPolicy.installedChanged(12, 100, 12, 110))
    }

    @Test fun resultsRespectCancellationAndVerifiedChange() {
        assertEquals("Installation reported success; version not verified", ApkInstallPolicy.result(true, false, false))
        assertEquals("Installation was not confirmed", ApkInstallPolicy.result(false, true, false))
        assertEquals("Installation cancelled", ApkInstallPolicy.result(false, false, true))
        assertEquals("Installation was not confirmed",
            ApkInstallPolicy.result(false, false, false))
    }
    @Test fun exactVersionAndChangedReadbackRequired() {
        assertTrue(ApkInstallPolicy.verifiedTarget(1, 100, 2, 200, 2))
        assertTrue(ApkInstallPolicy.verifiedTarget(2, 100, 2, 200, 2))
        assertFalse(ApkInstallPolicy.verifiedTarget(1, 100, 3, 200, 2))
        assertFalse(ApkInstallPolicy.verifiedTarget(2, 100, 2, 100, 2))
        assertFalse(ApkInstallPolicy.verifiedTarget(null, null, 2, 200, null))
        assertEquals("Installation cancelled", ApkInstallPolicy.result(true, true, true))
    }
}
