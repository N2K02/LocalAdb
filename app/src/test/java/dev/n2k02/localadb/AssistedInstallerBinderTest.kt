package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test
import java.io.File

class AssistedInstallerBinderTest {
    private val policy = AndroidAutoInstallPolicy

    @Test fun onlyKnownCompleteSignaturesAreAccepted() {
        val modern = listOf("android.app.IApplicationThread", "java.lang.String", "java.lang.String",
            "android.content.Intent", "java.lang.String", "android.os.IBinder", "java.lang.String",
            "int", "int", "android.app.ProfilerInfo", "android.os.Bundle", "int")
        assertEquals(AndroidAutoInstallPolicy.ActivityStartShape.FEATURE_ID, policy.activityStartShape(modern))
        assertEquals(AndroidAutoInstallPolicy.ActivityStartShape.LEGACY,
            policy.activityStartShape(modern.filterIndexed { i, _ -> i != 2 }))
        for (index in modern.indices) {
            assertNull(policy.activityStartShape(modern.mapIndexed { i, value ->
                if (i == index) "unexpected.Type" else value }))
        }
        assertNull(policy.activityStartShape(modern + "int"))
        assertNull(policy.activityStartShape(emptyList()))
    }

    @Test fun successfulInstallationDoesNotClaimLauncherVisibility() {
        assertTrue(policy.compatibilityMessage(true, true).contains("Check the Android Auto launcher"))
        assertTrue(policy.compatibilityMessage(true, false).contains("does not match"))
        assertTrue(policy.compatibilityMessage(false, true).contains("did not provide complete"))
    }

    @Test fun wrappedBinderRetainsSystemInstallerAndNeverRetriesAfterDispatch() {
        val dir = File("src/main/java/dev/n2k02/localadb")
        val binder = File(dir, "AssistedInstallerBinder.kt").readText()
        val host = File(dir, "AndroidAutoPackageInstaller.kt").readText()
        assertTrue(binder.contains("ShizukuBinderWrapper(binder)"))
        assertTrue(binder.contains("component.flattenToString() !in verifiedComponents"))
        assertTrue(binder.contains("AndroidAutoInstallPolicy.sessionFromUri("))
        assertTrue(binder.contains("Process.SHELL_UID"))
        assertTrue(binder.contains("Intent.FLAG_GRANT_READ_URI_PERMISSION"))
        assertTrue(binder.contains("val code = prepared.method.invoke"))
        val dispatched = binder.substringAfter("Once dispatched")
        assertFalse(dispatched.contains("return null"))
        assertTrue(dispatched.contains("LaunchStatus.UNKNOWN"))
        assertTrue(host.contains("?: startWithLocalHelper(activity, intent)"))
        assertTrue(host.contains("activity.grantUriPermission(\"com.android.shell\", uri"))
        assertTrue(host.contains("activity.grantUriPermission(target.packageName"))
        assertTrue(host.contains("attributionStatus = attribution"))
    }
}
