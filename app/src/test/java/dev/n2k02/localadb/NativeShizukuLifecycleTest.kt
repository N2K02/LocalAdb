package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class NativeShizukuLifecycleTest {
    private fun requireNativeWhenProvisioned() {
        if (System.getProperty("localadb.shizuku.native.required") == "true") {
            assertTrue("actual JNI policy must remain active for every tested input",
                NativeShizukuLifecycle.nativeAvailableForTesting)
        }
    }

    @Test fun shellSnapshotIsNativeOnlyAndRejectsConflicts() {
        val p = NativeShizukuLifecycle
        assertNull(p.shellSnapshot(false, 1, 2))
        assertNull(p.shellSnapshot(true, 1, 1))
        assertNull(p.shellSnapshot(true, 1024, 0))
        if (System.getProperty("localadb.shizuku.native.required") == "true") {
            assertEquals(2049L, p.shellSnapshot(true, 1, 2))
        }
    }

    @Test fun exhaustiveNativeAndKotlinParity() {
        val policy = NativeShizukuLifecycle
        val values = longArrayOf(Long.MIN_VALUE, -1, 0, 1, 2, 4, 8, 9, 12, 13, 2000, 10_000, 59_999,
            60_000, 89_999, 90_000, 100_000, Int.MAX_VALUE.toLong(), Long.MAX_VALUE)
        for (op in 0..13) {
            for (flags in -1..129) {
                for (a in values) {
                    for (b in longArrayOf(-1, 0, 13, 2000, 10_000, 30_000, 60_000, 90_000, 112_345, Long.MAX_VALUE)) {
                        assertEquals("op=$op flags=$flags a=$a b=$b",
                            policy.fallback(op, flags, a, b),
                            policy.evaluateForTesting(op, flags, a, b))
                    }
                }
            }
        }
        requireNativeWhenProvisioned()
    }

    @Test fun recoveryRoutePatienceAndMissedChecksUseNativeWithoutChangingPolicy() {
        val p = NativeShizukuLifecycle
        for (flags in 0..31) {
            fun bit(n: Int) = flags and (1 shl n) != 0
            val restore = if (bit(4)) RestorePolicy.Decision.RESTORE_LATER else RestorePolicy.Decision.USER_DISABLED
            val expected = when {
                bit(0) && bit(1) || bit(2) && bit(3) -> RecoveryLoop.Route.OPEN
                !bit(2) -> RecoveryLoop.Route.NO_WIFI
                bit(4) -> RecoveryLoop.Route.SOON
                else -> RecoveryLoop.Route.CLOSED
            }
            assertEquals(expected, RecoveryLoop.route(bit(0), bit(1), bit(2), bit(3), restore))
        }
        for (route in RecoveryLoop.Route.entries) for (patient in listOf(false, true)) {
            val expected = when (route) {
                RecoveryLoop.Route.OPEN -> 0L
                RecoveryLoop.Route.SOON -> if (patient) Long.MAX_VALUE else 20_000L
                RecoveryLoop.Route.NO_WIFI -> if (patient) Long.MAX_VALUE else 0L
                RecoveryLoop.Route.CLOSED -> if (patient) 45_000L else 0L
            }
            assertEquals(expected, RecoveryLoop.patience(route, patient))
        }
        for (misses in (-100..1000).toList() + listOf(Int.MIN_VALUE, Int.MAX_VALUE))
            assertEquals(misses < 4 || misses % 8 == 0, MissedRecovery.due(misses))
        for (op in 15..17) for (flags in -1..33)
            for (a in listOf(Long.MIN_VALUE, -1L, 0L, 1L, 2L, 3L, 4L, 8L, Long.MAX_VALUE))
                for (b in listOf(-1L, 0L, 1L))
                    assertEquals(p.fallback(op, flags, a, b), p.evaluateForTesting(op, flags, a, b))
        requireNativeWhenProvisioned()
    }

    @Test fun stopBusyAndWrongIdentityNeverAuthorizeLaunch() {
        val p = NativeShizukuLifecycle
        assertFalse(p.shouldRecover(true, true, true, false, false, Long.MAX_VALUE))
        assertFalse(p.shouldRecover(false, true, false, false, false, Long.MAX_VALUE))
        assertFalse(p.shouldRecover(true, true, false, true, false, Long.MAX_VALUE))
        assertFalse(p.shouldRecover(true, true, false, false, true, Long.MAX_VALUE))
        assertEquals(p.queuePlan(false, true, true, false), NativeShizukuLifecycle.QueuePlan.PAUSED)
        assertEquals(p.queuePlan(false, true, false, true), NativeShizukuLifecycle.QueuePlan.BUSY)
        assertTrue(p.keepPending(true, false))
        assertFalse(p.keepPending(false, false))
        assertFalse(p.keepPending(true, true))
        assertFalse(p.binderVerified(true, 0, 13))
        assertFalse(p.binderVerified(true, 102000, 13))
        assertFalse(p.binderVerified(false, 2000, 13))
        assertFalse(p.binderVerified(true, 2000, 12))
        assertTrue(p.binderVerified(true, 2000, 13))
        assertFalse(p.sameAndroidUser(10_000, 110_000))
        assertFalse(p.sameAndroidUser(-1, 10_000))
        assertTrue(p.sameAndroidUser(110_000, 110_001))
        assertFalse(p.permitAdbRetry(true, true))
        assertTrue(p.permitAdbRetry(false, true))
        assertEquals(60_000L, p.healthPace(Long.MAX_VALUE, true))
        requireNativeWhenProvisioned()
    }

    @Test fun existingAndroidAuthorityAndQuitGatesRemainInTheRealController() {
        val path = listOf(File("src/main/java/dev/n2k02/localadb"),
            File("app/src/main/java/dev/n2k02/localadb")).first { it.isDirectory }
        val controller = path.resolve("NativeShizukuManager.kt").readText()
        val binder = controller.substringAfter("private fun binderReady(").substringBefore("fun refresh(")
        assertTrue(binder.indexOf("ensureValidOwnership(context)") < binder.indexOf("Shizuku.pingBinder()"))
        assertTrue(binder.contains("uid == Process.SHELL_UID && version >= 13 &&"))
        assertTrue(binder.contains("NativeShizukuLifecycle.binderVerified"))
        val start = controller.substringAfter("private suspend fun startLocked(").substringBefore("private suspend fun readFailureDiagnostics")
        assertTrue(start.indexOf("ensureValidOwnership(app)") < start.indexOf("AdbTransport.exec(\"id -u\", 3_000)"))
        assertTrue(start.indexOf("AdbTransport.exec(\"id -u\", 3_000)") in 0 until start.indexOf("ShizukuSupervisorPlan.prepareDirectories"))
        assertTrue(start.contains("SERVER_SHA256"))
        assertTrue(start.contains("if (binderReady(app))"))
        val grant = controller.substringAfter("suspend fun changeGrant(").substringBefore("fun resumeAfterQuit(")
        assertTrue(grant.indexOf("ensureValidOwnership(context)") < grant.indexOf("authority.service.updateFlagsForUid"))
        assertTrue(grant.indexOf("require(target.stillMatches(context))") < grant.indexOf("authority.service.updateFlagsForUid"))
        assertTrue(grant.contains("check(verified == expected)"))
        assertTrue(grant.contains("authority.service.getFlagsForUid(target.uid, MASK_PERMISSION)"))
        assertTrue(grant.contains("require(authorityCurrent(context, authority))"))
        val quit = controller.substringAfter("suspend fun shutdown(")
        assertTrue(quit.indexOf("pendingStart = false") < quit.indexOf("launch.also"))
        assertFalse(path.resolve("NativeShizukuLifecycle.kt").readText().contains("AdbTransport.exec"))
    }

    @Test fun permissionObservationsAreExactAndEveryTargetProofRequired() {
        val p = NativeShizukuLifecycle
        assertEquals(p.permissionReadback(0), NativeShizukuLifecycle.PermissionReadback.ASK)
        assertEquals(p.permissionReadback(2), NativeShizukuLifecycle.PermissionReadback.ALLOWED)
        assertEquals(p.permissionReadback(4), NativeShizukuLifecycle.PermissionReadback.DENIED)
        for (raw in listOf(-1, 1, 3, 5, 6, 7, Int.MAX_VALUE)) {
            assertEquals(p.permissionReadback(raw), NativeShizukuLifecycle.PermissionReadback.UNKNOWN)
        }
        for (f in 0..127) {
            assertEquals(if (f == 127) 1L else 0L, p.evaluateForTesting(p.PERMISSION_TARGET, f, 10001, 10002))
            assertEquals(0L, p.evaluateForTesting(p.PERMISSION_TARGET, f, 110001, 10002))
        }
        assertEquals(Long.MIN_VALUE, p.evaluateForTesting(p.PERMISSION_TARGET, 127, -1, 10002))
        assertEquals(Long.MIN_VALUE, p.evaluateForTesting(p.PERMISSION_TARGET, 128, 10001, 10002))
        requireNativeWhenProvisioned()
    }

    @Test fun protectedPermissionUiCannotReuseOldBinderOrAppIdentity() {
        val path = listOf(File("src/main/java/dev/n2k02/localadb"),
            File("app/src/main/java/dev/n2k02/localadb")).first { it.isDirectory }
        val manager = path.resolve("NativeShizukuManager.kt").readText()
        val target = path.resolve("ShizukuPermissionTarget.kt").readText()
        val prompt = path.resolve("ShizukuApprovalActivity.kt").readText()
        val ui = path.resolve("AppsPage.kt").readText()
        assertTrue(target.contains("pm.getPackagesForUid(uid)?.distinct() == listOf(packageName)"))
        assertTrue(target.contains("info.packageName == packageName && application.uid == uid"))
        assertTrue(target.contains("GET_SIGNING_CERTIFICATES"))
        assertTrue(target.contains("info.firstInstallTime"))
        assertTrue(target.contains("info.lastUpdateTime"))
        assertTrue(target.contains("capture(context, packageName, uid).sameIdentity(this)"))
        assertTrue(manager.contains("IShizukuService.Stub.asInterface(binder)"))
        assertTrue(manager.contains("val uid = service.getUid()"))
        assertTrue(manager.contains("val version = service.getVersion()"))
        assertTrue(manager.contains("Shizuku.getBinder() === authority.binder"))
        assertTrue(manager.contains("authority.epoch == permissionEpoch.get()"))
        assertTrue(manager.contains("permissionMutex.withLock"))
        assertTrue(manager.contains("PermissionSelection(target, authority)"))
        assertTrue(manager.contains("val authority = selection.authority"))
        assertTrue(manager.contains("if (authorityCurrent(context, authority)) result else emptyMap()"))
        assertTrue(manager.contains("val safeAllow = allow && claim == ShizukuConsentTicket.Claim.FRESH"))
        assertTrue(manager.contains("target.stillMatches(context) && permissionRunning(context)"))
        assertTrue(manager.contains("ticket.stillFresh(SystemClock.elapsedRealtime())"))
        assertTrue(prompt.contains("savedInstanceState != null && retained == null"))
        assertTrue(prompt.contains("retained.answered"))
        assertTrue(prompt.contains("retained.target.stillMatches(this)"))
        assertTrue(prompt.contains("request.answered = true"))
        assertTrue(ui.contains("capturePermissionTarget("))
        assertTrue(ui.contains("context, request.selection, request.grant"))
        assertFalse(prompt.contains("Shizuku.updateFlagsForUid"))
    }

    @Test fun sameInputHostTimingIsEvidenceNotAThreshold() {
        val p = NativeShizukuLifecycle
        fun batch(native: Boolean): Pair<Long, Long> {
            var sum = 0L
            val start = System.nanoTime()
            for (n in 0 until 100_000) {
                val elapsed = n.toLong() * 100
                sum += if (native) p.evaluateForTesting(p.RECOVER, n and 31, elapsed)
                    else p.fallback(p.RECOVER, n and 31, elapsed)
            }
            return (System.nanoTime() - start) to sum
        }
        repeat(3) { batch(false); batch(true) }
        val kotlin = batch(false)
        val staged = batch(true)
        assertEquals(kotlin.second, staged.second)
        println("Shizuku lifecycle 100000 synthetic decisions Kotlin ns=${kotlin.first}; shadow-protected ${p.backendLabel} ns=${staged.first}. Not device or battery evidence.")
        requireNativeWhenProvisioned()
    }
}
