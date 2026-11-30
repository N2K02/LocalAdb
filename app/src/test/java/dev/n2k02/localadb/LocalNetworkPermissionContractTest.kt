package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LocalNetworkPermissionContractTest {
    @Test fun android17RequiresRuntimeNearbyDevicesApprovalBeforeAdbStarts() {
        val base = listOf(File("app/src/main/java/dev/n2k02/localadb"),
            File("src/main/java/dev/n2k02/localadb")).first { it.isDirectory }
        val activity = base.resolve("MainActivity.kt").readText()
        assertTrue(activity.contains("AdbNetworkAccess.PERMISSION"))
        assertTrue(activity.contains("ActivityResultContracts.RequestPermission()"))
        assertTrue(activity.contains("AdbNetworkAccess.granted(this)"))
        assertTrue(activity.contains("if (canUseLocalNetwork())"))
        assertTrue(activity.contains("requestLocalNetwork.launch(localNetworkPermission)"))
        assertTrue(activity.contains("AdbEngine.start(applicationContext, explicit = freshLaunch)"))
        assertTrue(activity.contains("freshLaunch = savedInstanceState == null"))
        val freshLaunchBlock = activity.substringAfter("freshLaunch = savedInstanceState == null")
            .substringBefore("startAdbWhenPermitted()")
        assertTrue(Regex("""if\s*\(freshLaunch\)\s*\{[^}]*AdbSettings\.markForegroundOpened\(applicationContext\)[^}]*\}""")
            .containsMatchIn(freshLaunchBlock))
        assertTrue(freshLaunchBlock.indexOf("NativeShizukuManager.resumeAfterQuit()") >= 0)
        assertFalse(activity.contains("super.onCreate(savedInstanceState)\n        AdbEngine.start("))
        val engine = base.resolve("AdbEngine.kt").readText()
        val start = engine.substringAfter("fun start(context: Context").substringBefore("fun updateHelperRecovery")
        val permissionGate = start.indexOf("!AdbNetworkAccess.granted(app)")
        assertTrue(permissionGate >= 0 && permissionGate < start.indexOf("SharedAdbHostAdapter.core(app)"))
        assertTrue(activity.contains("if (quitting) return@registerForActivityResult"))
    }

    @Test fun permissionIsDeclaredButCannotBeAssumedGranted() {
        val manifest = listOf(File("app/src/main/AndroidManifest.xml"),
            File("src/main/AndroidManifest.xml")).first { it.isFile }.readText()
        assertTrue(manifest.contains("android.permission.ACCESS_LOCAL_NETWORK"))
        assertTrue(manifest.contains("android.permission.CHANGE_WIFI_MULTICAST_STATE"))
    }
}
