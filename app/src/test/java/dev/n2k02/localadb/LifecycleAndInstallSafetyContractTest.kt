package dev.n2k02.localadb

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LifecycleAndInstallSafetyContractTest {
    private fun source(name: String): String = listOf(
        File("src/main/java/dev/n2k02/localadb/$name.kt"),
        File("app/src/main/java/dev/n2k02/localadb/$name.kt")
    ).first { it.isFile }.readText()

    @Test fun liveBinderCheckedBeforeTransportAndQuitIsSticky() {
        val server = source("NativeShizukuManager")
        val start = server.substringAfter("fun start(context:").substringBefore("fun maybeRecover")
        assertTrue(start.indexOf("if (binderReady(app))") < start.indexOf("if (!AdbEngine.status.value.connected"))
        assertTrue(start.contains("previous?.join()"))
        assertTrue(start.contains("AdbSettings.stopped(app)"))
        assertTrue(server.contains("Quit: Shizuku shutdown could not be confirmed."))
    }

    @Test fun quitStopsInstallerAndRecoveryBeforeDisconnectingAdb() {
        val quit = source("MainActivity").substringAfter("private fun quit()")
        assertTrue(quit.indexOf("AdbSettings.setStopped") < quit.indexOf("NativeShizukuManager.shutdown"))
        assertTrue(quit.indexOf("stopService(Intent") < quit.indexOf("NativeShizukuManager.shutdown"))
        assertTrue(quit.indexOf("NativeShizukuManager.shutdown") < quit.indexOf("AdbEngine.shutdown"))
        val recovery = source("Resilience")
        assertTrue(recovery.contains("getBoolean(KEEP_PAIRED, false)"))
        assertTrue(recovery.contains("getBoolean(SHIELD, false)"))
    }

    @Test fun consoleRetainsJobUntilCancellationCompletesAndIgnoresStaleResults() {
        val console = source("AdbConsole")
        assertTrue(console.contains("current?.isCompleted == false"))
        assertTrue(console.contains("if (id == generation)"))
        assertTrue(console.contains("generation++"))
        assertTrue(console.contains("job.invokeOnCompletion"))
    }

    @Test fun installerSerializesDirectServiceAndReplaysMissedResults() {
        val home = source("AndroidAutoPackageInstaller")
        assertTrue(home.contains("directInstallMutex.tryLock()"))
        assertTrue(home.contains("directInstallMutex.unlock()"))
        val service = source("ApkInstallForegroundService")
        assertTrue(service.contains("if (activeSession == session)"))
        assertTrue(service.contains("publishResult(session, false, message)"))
        assertTrue(service.contains("ApkInstallPolicy.verifiedTarget"))
        assertTrue(source("ApkInstallActivity").contains("model.restoreDirectInstallResult()"))
        assertTrue(source("DirectApkInstallService").contains("scheduler.schedule("))
    }

    @Test fun permissionRotationAndRestoreDoNotReportFalseSuccess() {
        assertTrue(source("ShizukuApprovalActivity").contains("!isChangingConfigurations && !answered"))
        val back = PairingTimeout.giveBackCommand()
        assertTrue(back.contains("|| exit 1"))
        assertTrue(back.indexOf("|| exit 1") < back.indexOf("rm -f"))
        assertTrue(source("LocalHelperDiagnostics").contains("NativeShizukuManager.serving(context)"))
    }
}
