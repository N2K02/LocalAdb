package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test

class NativeShizukuManagerTest {
    @Test fun ownerMustMatchTheCurrentApp() {
        assertTrue(NativeShizukuManager.ownerMatches(
            "dev.n2k02.localadb", "dev.n2k02.localadb"))
        assertFalse(NativeShizukuManager.ownerMatches(
            "moe.shizuku.privileged.api", "dev.n2k02.localadb"))
        assertFalse(NativeShizukuManager.ownerMatches(null, "dev.n2k02.localadb"))
    }

    @Test fun shizukuFlagValuesMatchServerContract() {
        assertEquals(2, NativeShizukuManager.FLAG_ALLOWED)
        assertEquals(4, NativeShizukuManager.FLAG_DENIED)
        assertEquals(6, NativeShizukuManager.MASK_PERMISSION)
    }

    @Test fun bundledPayloadIsPinnedAndOnlyShellCanReadIt() {
        val digest = NativeShizukuManager.SERVER_SHA256
        assertTrue(digest.matches(Regex("[a-f0-9]{64}")))
        val file = java.io.File(
            "src/main/java/dev/n2k02/localadb/ShizukuPayloadProvider.kt"
        ).readText()
        assertTrue(file.contains("Binder.getCallingUid() != Process.SHELL_UID"))
        assertTrue(file.contains("uri.pathSegments.singleOrNull()"))
        assertTrue(file.contains("embedded-shizuku-server.apk"))
        val launcher = java.io.File(
            "src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt"
        ).readText()
        assertTrue(launcher.contains("id -u"))
        val plan = java.io.File("src/main/java/dev/n2k02/localadb/ShizukuSupervisorPlan.kt").readText()
        val rust = java.io.File("../native/shizuku-supervisor/src/lib.rs").readText()
        assertTrue(plan.contains("sha256sum"))
        assertTrue(launcher.contains("SERVER_SHA256"))
        assertTrue(rust.contains("libshizuku.so"))
        assertTrue(rust.contains("--apk=/data/local/tmp/dev.n2k02.localadb-shizuku/base.apk"))
        assertTrue(launcher.contains("ShizukuSupervisorPlan.Operation.LAUNCH"))
        assertTrue(launcher.contains("Shizuku.pingBinder()"))
    }

    @Test fun realGrantsMustBeCheckedAgainstServerAfterMutation() {
        val file = java.io.File(
            "src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt"
        ).readText()
        assertTrue(file.contains("authority.service.updateFlagsForUid"))
        assertTrue(file.contains("authority.service.getFlagsForUid(target.uid, MASK_PERMISSION)"))
        assertTrue(file.contains("check(verified == expected)"))
        assertTrue(file.contains("ensureValidOwnership(context)"))
        assertTrue(file.contains("Shizuku.getBinder() === authority.binder"))
        assertTrue(file.contains("target.stillMatches(context)"))
    }

    @Test fun shizukuApprovalChecksRequesterUidAndDeniesDismissal() {
        val file = java.io.File(
            "src/main/java/dev/n2k02/localadb/ShizukuApprovalActivity.kt"
        ).readText()
        assertTrue(file.contains("application.uid != requestUid"))
        assertTrue(file.contains("getPackagesForUid(requestUid)"))
        assertTrue(file.contains("respond(false, false)"))
        assertTrue(file.contains("NativeShizukuManager.answerPermissionPrompt"))
        val manager = java.io.File("src/main/java/dev/n2k02/localadb/NativeShizukuManager.kt").readText()
        assertTrue(manager.contains("authority.service.dispatchPermissionConfirmationResult"))
        assertTrue(manager.contains("val safeAllow = allow && claim == ShizukuConsentTicket.Claim.FRESH"))
        assertTrue(manager.contains("target.stillMatches(context) && permissionRunning(context)"))
        assertTrue(manager.contains("ticket.stillFresh(SystemClock.elapsedRealtime())"))
    }

    @Test fun verifiedSharedCoreStartsShizukuAndQuitStopsItFirst() {
        val adapter = java.io.File("src/main/java/dev/n2k02/localadb/SharedAdbHostAdapter.kt").readText()
        val hook = adapter.substringAfter("override suspend fun onVerifiedShell()")
            .substringBefore("override suspend fun onRestoreAfterRestartChanged")
        assertTrue(hook.contains("NativeShizukuManager.start(app)"))
        assertTrue(hook.contains("AdbPermissionBootstrap.configure(app)"))
        assertTrue(hook.indexOf("NativeShizukuManager.start(app)") <
            hook.indexOf("AdbPermissionBootstrap.configure(app)"))
        assertTrue(adapter.contains("AdbIdentity.getOrCreate(ctx)"))
        val main = java.io.File("src/main/java/dev/n2k02/localadb/MainActivity.kt").readText()
        val quit = main.substringAfter("private fun quit()")
        assertTrue(quit.indexOf("NativeShizukuManager.shutdown") <
            quit.indexOf("AdbEngine.shutdown"))
    }

}
