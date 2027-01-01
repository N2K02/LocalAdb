package dev.n2k02.localadb

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class ShizukuLifecycleTest {
    private fun allowed(adb: Boolean = true, auto: Boolean = true, stopped: Boolean = false,
                        busy: Boolean = false, binder: Boolean = false,
                        elapsedMs: Long = 90_000L) =
        ShizukuRecoveryPolicy.shouldRecover(adb, auto, stopped, busy, binder, elapsedMs)

    @Test fun autoStartsOnlyAfterAuthorizedAdbUid2000() {
        assertFalse(allowed(adb = false))
        assertTrue(allowed(adb = true))
    }

    @Test fun manualStopOverridesEveryWatchdogRecovery() {
        assertFalse(allowed(stopped = true))
        assertFalse(allowed(stopped = true, elapsedMs = Long.MAX_VALUE))
        assertTrue(allowed(stopped = false))
    }

    @Test fun retryIsRateLimitedAndSafeForRunningServer() {
        assertFalse(allowed(busy = true))
        assertFalse(allowed(binder = true))
        assertFalse(allowed(auto = false))
        assertFalse(allowed(elapsedMs = 0))
        assertFalse(allowed(elapsedMs = 89_999))
        assertTrue(allowed(elapsedMs = 90_000))
    }

    @Test fun uiHasStopAndRestartOnHomeOnlyAndNotInApps() {
        val ui = java.io.File("src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt")
            .readText()
        val apps = java.io.File("src/main/java/dev/n2k02/localadb/AppsPage.kt")
            .readText()
        val home = ui.substringAfter("private fun HomePage(")
            .substringBefore("private fun SettingsPage(")
        assertTrue(home.contains("NativeShizukuManager.stop(context)"))
        assertTrue(home.contains("NativeShizukuManager.restart(context)"))
        assertTrue(home.contains("Text(\"Stop\""))
        assertTrue(home.contains("Text(\"Restart\""))
        assertTrue(home.contains("shizuku.diagnostics.isNotBlank()"))
        assertFalse(apps.contains("NativeShizukuManager.stop(context)"))
        assertFalse(apps.contains("NativeShizukuManager.restart(context)"))
        assertFalse(apps.contains("Text(\"Shizuku manager\""))
        assertFalse(home.contains("\"Start server\""))
    }

    @Test fun launchUsesShizukuHiddenApiFlagsAndReadbackDiagnostics() {
        val s = java.io.File("src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt")
            .readText()
        // The upstream native starter configures hidden APIs and detaches
        // app_process, which direct LocalAdb launch previously skipped.
        val rust = java.io.File("../native/shizuku-supervisor/src/lib.rs").readText()
        assertTrue(rust.contains("libshizuku.so"))
        assertTrue(rust.contains("--apk=/data/local/tmp/dev.n2k02.localadb-shizuku/base.apk"))
        assertTrue(s.contains("ShizukuSupervisorPlan.Operation.LAUNCH"))
        assertTrue(s.contains("Outcome.FINISHED"))
        assertTrue(s.contains("starter.log"))
        assertTrue(s.contains("SERVER_SHA256"))
        assertTrue(s.contains("tail -n 30 "))
        assertTrue(s.contains("LocalAdbShizuku"))
        assertTrue(s.contains("SHIZUKU_API_PERMISSION"))
        assertTrue(s.contains("authority.service.getFlagsForUid"))
        assertTrue(s.contains("authority.service.updateFlagsForUid"))
        assertTrue(s.contains("MANUAL_STOP"))
        assertTrue(s.contains("private suspend fun stopLocked"))
        assertTrue(s.contains("readFailureDiagnostics"))
    }

    @Test fun adbVerificationHooksStartServerBeforeOptionalPermissionGrants() {
        val src = java.io.File("src/main/java/dev/n2k02/localadb/SharedAdbHostAdapter.kt").readText()
        val callback = src.substringAfter("override suspend fun onVerifiedShell()")
            .substringBefore("override suspend fun onRestoreAfterRestartChanged")
        assertTrue(callback.contains("NativeShizukuManager.start(app)"))
        assertTrue(callback.contains("AdbPermissionBootstrap.configure(app)"))
        assertTrue(callback.indexOf("NativeShizukuManager.start(app)") <
            callback.indexOf("AdbPermissionBootstrap.configure(app)"))
        val engine = java.io.File("src/main/java/dev/n2k02/localadb/AdbEngine.kt").readText()
        assertTrue(engine.contains("AdbPhase.VERIFIED -> Phase.CONNECTED"))
    }

    @Test fun providerStreamsOnlyTheBundledAbiMatchedStarterToShellUid2000() {
        val provider = java.io.File(
            "src/main/java/dev/n2k02/localadb/ShizukuPayloadProvider.kt").readText()
        assertTrue(provider.contains("Binder.getCallingUid() != Process.SHELL_UID"))
        assertTrue(provider.contains("setOf(\"embedded\", \"starter\", \"rish\", \"supervisor\")"))
        assertTrue(provider.contains("ZipInputStream"))
        assertTrue(provider.contains("ShizukuNativeLibraries.select(Build.SUPPORTED_ABIS.toList())"))
        val mapping = java.io.File(
            "src/main/java/dev/n2k02/localadb/ShizukuNativeLibraries.kt").readText()
        assertTrue(mapping.contains("/libshizuku.so"))
        assertTrue(mapping.contains("/librish.so"))
    }

    @Test fun upstreamStarterMustNotBeBackgroundedTwice() {
        val s = java.io.File(
            "src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt").readText()
        assertTrue(s.contains("ShizukuSupervisorPlan.command(ShizukuSupervisorPlan.Operation.LAUNCH"))
        assertTrue(s.contains("ShizukuSupervisorPlan.outcome(result.exitCode, result.output, result.truncated)"))
        assertTrue(s.contains("uncertainLaunch = true"))
        assertTrue(s.contains("supervisedStart = true"))
        assertFalse(s.contains("localadb_starter_exit:0"))
        assertTrue(s.contains("Waiting for Shizuku Binder ("))
        assertFalse(s.contains("echo \\$! > " + "dir + \"/starter.pid\""))
    }

    @Test fun providerDeliversVerifiedSeekableDescriptorNotBlockingPipe() {
        val source = java.io.File(
            "src/main/java/dev/n2k02/localadb/ShizukuPayloadProvider.kt").readText()
        assertTrue(source.contains("ParcelFileDescriptor.open(target, ParcelFileDescriptor.MODE_READ_ONLY)"))
        assertTrue(source.contains("EXPECTED_SHA256"))
        assertTrue(source.contains("digest.digest()"))
        assertTrue(source.contains("target.isFile"))
        assertTrue(source.contains("output.fd.sync()"))
        assertFalse(source.contains("ParcelFileDescriptor.createPipe()"))
    }

    @Test fun deferredRestartWinsOverStartAndRequiresVerifiedAdb() {
        val none = ShizukuRecoveryPolicy.DeferredAction.NONE
        val restart = ShizukuRecoveryPolicy.DeferredAction.RESTART
        val start = ShizukuRecoveryPolicy.DeferredAction.START
        assertEquals(restart, ShizukuRecoveryPolicy.deferredAction(true,true,false,true,false))
        assertEquals(start, ShizukuRecoveryPolicy.deferredAction(false,true,false,true,false))
        assertEquals(none, ShizukuRecoveryPolicy.deferredAction(true,true,true,true,false))
        assertEquals(none, ShizukuRecoveryPolicy.deferredAction(true,false,false,false,false))
        assertEquals(none, ShizukuRecoveryPolicy.deferredAction(true,false,false,true,true))
        assertEquals(none, ShizukuRecoveryPolicy.deferredAction(false,false,false,true,false))
        val manager = java.io.File("src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt").readText()
        assertTrue(manager.contains("if (adbReady && !busy && (pendingShutdown || state.value.serviceReady || state.value.launchRetryBlocked)) stop(app)"))
        assertTrue(manager.contains("pendingRestart = false"))
    }
    @Test fun stopDoesNotReportSuccessWhileShutdownIsUnverified() {
        val manager = java.io.File("src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt").readText()
        val ui = java.io.File("src/main/java/dev/n2k02/localadb/LocalAdbScreen.kt").readText()
        assertTrue(manager.contains("stopped && (ready || recovery.launchUncertain || old.launchRetryBlocked || pendingShutdown)"))
        assertTrue(manager.contains("if (shellOwned && !priorBoot)"))
        assertTrue(manager.contains("failureBudget.confirmedStopped()"))
        assertTrue(ui.contains("Stop unverified"))
    }
    @Test fun manualStopDoesNotKillOtherShizukuManagerProcess() {
        val s = java.io.File("src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt")
            .readText()
        assertTrue(s.contains("server.pid"))
        assertTrue(s.contains("cmdline"))
        assertTrue(s.contains("PROCESS_NAME"))
        assertFalse(s.contains("pkill -f"))
        assertFalse(s.contains("killall"))
    }
}
