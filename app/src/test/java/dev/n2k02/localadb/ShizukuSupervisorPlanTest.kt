package dev.n2k02.localadb

import org.junit.Assert.*
import org.junit.Test

class ShizukuSupervisorPlanTest {
    private val plan = ShizukuSupervisorPlan
    private val digest = "a".repeat(64)
    private val manifest = listOf("supervisor", "base", "starter", "rish").joinToString("\n", postfix="\n") { "$it=$digest" }

    @Test fun allFourExactFixedPayloadPathsAndShellOwnedExtraction() {
        val pins = plan.parsePins(manifest)
        for ((abiName, short) in mapOf("arm64-v8a" to "arm64", "armeabi-v7a" to "arm", "x86" to "x86", "x86_64" to "x86_64")) {
            val abi = ShizukuNativeLibraries.select(listOf(abiName))
            assertEquals(plan.ROOT+"/lib/$short/librish.so", plan.destination(ShizukuSupervisorPlan.Payload.RISH, abi))
            assertEquals(plan.BINARY, plan.destination(ShizukuSupervisorPlan.Payload.SUPERVISOR, abi))
            val dirs = plan.prepareDirectories(abi)
            assertTrue(dirs.contains("d=${plan.ROOT}; test ! -L"))
            assertTrue(dirs.contains("stat -c %u"))
            assertTrue(dirs.length <= AdbConsoleProtocol.MAX_COMMAND_CHARS)
            assertTrue(dirs.contains("= 2000"))
            for (payload in ShizukuSupervisorPlan.Payload.entries) {
                val command = plan.extract(payload, abi, pins)
                assertTrue(command.contains("content://dev.n2k02.localadb.embedded-shizuku/${payload.endpoint}"))
                assertTrue(command.contains("mktemp"))
                assertTrue(command.indexOf("sha256sum") in 0 until command.indexOf("mv -f"))
                assertTrue(command.contains("stat -c %h"))
                assertTrue(command.contains("test ! -L " + plan.destination(payload, abi)))
                assertTrue(command.contains("chmod ${payload.mode}"))
            }
        }
    }

    @Test fun repairsOnlyExactOwnedDirectoryAndReportsBoundedFailures() {
        val abi = ShizukuNativeLibraries.select(listOf("arm64-v8a"))
        val dirs = plan.prepareDirectories(abi)
        assertTrue(dirs.contains("mkdir -m 700"))
        assertTrue(dirs.indexOf("stat -c %u") in 0 until dirs.indexOf("chmod 700"))
        assertFalse(dirs.contains("chmod -R"))
        assertFalse(dirs.contains("chmod 700 /data/local/tmp;"))
        assertFalse(plan.repairExistingRoot().contains("mkdir "))
        assertTrue(dirs.contains("localadb_dir:root:wrong_owner"))
        assertTrue(dirs.contains("localadb_dir:abi:access_denied"))
        assertEquals("root: wrong owner", plan.directoryFailure("localadb_dir:root:wrong_owner",1,false))
        assertEquals("abi: chmod failed", plan.directoryFailure("localadb_dir:abi:chmod_failed",1,false))
        assertEquals("directory response truncated", plan.directoryFailure("localadb_dir:root:symlink",1,true))
        assertEquals("directory check returned exit 1 without a valid failure marker",plan.directoryFailure("unknown raw shell output",1,false))
    }

    @Test fun manifestRejectsMalformedOrInjectedValuesAndWrongAbi() {
        assertEquals(digest, plan.parsePins(manifest).supervisor)
        for (bad in listOf("", manifest + "unexpected=$digest\n", manifest + "\n", manifest.replace("starter=", "base="),
                manifest.replace(digest, "$(bad)"), manifest.replace(digest, digest.uppercase()), manifest.replace(digest,"a"))) {
            assertThrows(IllegalArgumentException::class.java) { plan.parsePins(bad) }
        }
        assertThrows(IllegalArgumentException::class.java) {
            plan.prepareDirectories(ShizukuNativeLibraries.Target("x86_64", "../other"))
        }
    }

    @Test fun onlyFixedGenerationScopedManagementCommands() {
        val generation="a".repeat(32)
        assertEquals(plan.BINARY+" --prepare "+generation, plan.command(ShizukuSupervisorPlan.Operation.PREPARE,generation))
        assertEquals(plan.BINARY+" --launch "+generation, plan.command(ShizukuSupervisorPlan.Operation.LAUNCH,generation))
        assertEquals(plan.BINARY+" --cancel "+generation, plan.command(ShizukuSupervisorPlan.Operation.CANCEL,generation))
        for (bad in listOf("", "../other", "a".repeat(31), generation+" ; false", generation.uppercase()))
            assertThrows(IllegalArgumentException::class.java) { plan.command(ShizukuSupervisorPlan.Operation.CANCEL,bad) }
        assertTrue(plan.acknowledged(ShizukuSupervisorPlan.Operation.CANCEL,0,"localadb_supervisor:cancel_acknowledged_idle",false))
        assertFalse(plan.acknowledged(ShizukuSupervisorPlan.Operation.CANCEL,1,"localadb_supervisor:cancel_acknowledged_idle",false))
        assertFalse(plan.acknowledged(ShizukuSupervisorPlan.Operation.CANCEL,0,"localadb_supervisor:starter_finished",false))
    }

    @Test fun oldBootIsRecognizedOnlyWithKnownIncreasingBootCount() {
        assertTrue(plan.priorBoot(10,11))
        assertFalse(plan.priorBoot(10,10))
        assertFalse(plan.priorBoot(-1,11))
        assertFalse(plan.priorBoot(10,-1))
        assertFalse(plan.priorBoot(11,10))
    }
    @Test fun cancellationAckDoesNotClaimDetachedServerStopped() {
        val proof=ShizukuSupervisorPlan.CancelProof.MAY_HAVE_STARTED
        assertEquals(proof,plan.cancelProof(0,"localadb_supervisor:cancel_acknowledged_started",false))
        assertEquals(ShizukuSupervisorPlan.CancelProof.IDLE,plan.cancelProof(0,"localadb_supervisor:cancel_acknowledged_idle",false))
        assertEquals(ShizukuSupervisorPlan.CancelProof.UNCONFIRMED,plan.cancelProof(1,"localadb_supervisor:cancel_acknowledged_started",false))
        assertFalse(plan.stoppedProof(proof,false,false,10,10,false))
        assertTrue(plan.stoppedProof(proof,false,false,10,11,false))
        assertTrue(plan.stoppedProof(proof,true,false,10,10,false))
        assertTrue(plan.stoppedProof(proof,false,false,10,10,true))
        assertFalse(plan.stoppedProof(proof,true,true,10,11,true))
        assertFalse(plan.stoppedProof(ShizukuSupervisorPlan.CancelProof.UNCONFIRMED,true,false,10,11,true))
    }

    @Test fun ownershipStageIsBoundedAndNeverAcceptsSuccessfulFailureMarker() {
        val marker = "localadb_supervisor:ownership:server_log"
        assertEquals("server_log", plan.ownershipStage(marker))
        assertEquals(ShizukuSupervisorPlan.Outcome.OWNERSHIP, plan.outcome(1, marker, false))
        assertEquals(ShizukuSupervisorPlan.Outcome.UNCERTAIN, plan.outcome(0, marker, false))
        assertEquals(ShizukuSupervisorPlan.Outcome.UNCERTAIN, plan.outcome(1, marker, true))
        assertNull(plan.ownershipStage("localadb_supervisor:ownership:foreign/path"))
        assertNull(plan.ownershipStage(marker + "\n" + marker))
    }
    @Test fun completionRequiresExactMarkerAndRealExitStatus() {
        val fin = "localadb_supervisor:starter_finished"
        assertEquals(ShizukuSupervisorPlan.Outcome.FINISHED, plan.outcome(0, fin, false))
        assertEquals(ShizukuSupervisorPlan.Outcome.UNCERTAIN, plan.outcome(1, fin, false))
        assertEquals(ShizukuSupervisorPlan.Outcome.UNCERTAIN, plan.outcome(0, fin, true))
        assertEquals(ShizukuSupervisorPlan.Outcome.UNCERTAIN, plan.outcome(0, "$fin\n$fin", false))
        assertEquals(ShizukuSupervisorPlan.Outcome.UNCERTAIN, plan.outcome(0, "prefix$fin", false))
        assertEquals(ShizukuSupervisorPlan.Outcome.INTEGRITY, plan.outcome(1, "localadb_supervisor:integrity", false))
        assertEquals(ShizukuSupervisorPlan.Outcome.OWNERSHIP, plan.outcome(1, "localadb_supervisor:ownership", false))
        for (error in listOf("timeout", "busy", "unsupported", "io", "child_failed"))
            assertEquals(ShizukuSupervisorPlan.Outcome.UNCERTAIN, plan.outcome(1, "localadb_supervisor:$error", false))
    }
}
