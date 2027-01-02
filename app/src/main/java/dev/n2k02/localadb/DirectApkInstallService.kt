package dev.n2k02.localadb

import android.os.Binder
import android.os.ParcelFileDescriptor
import android.os.Process
import android.system.Os
import android.util.Log
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit

/**
 * Shizuku UserService following the upstream AIDL Stub pattern.
 * Only the LocalADB UID may request a verified APK session; no generic shell endpoint.
 * Runs as shell UID, with pm installation sessions for structured results.
 */
class DirectApkInstallService : IDirectApkInstallService.Stub() {
    override fun destroy() {
        // Shizuku's reserved lifecycle method.
        kotlin.system.exitProcess(0)
    }

    override fun getServiceUid(): Int = Process.myUid()

    override fun installApk(
        apk: ParcelFileDescriptor?, length: Long, installerPackageName: String?,
        targetPackage: String?, stopBeforeCommit: Boolean, callback: IInstallProgressCallback?
    ): String {
        check(Process.myUid() == Process.SHELL_UID) { "Direct Shizuku install requires Android shell UID" }
        requireNotNull(apk) { "APK descriptor missing" }
        require(length in 1..ApkInstallPolicy.MAX_APK_BYTES) { "Invalid APK size" }
        check(Os.fstat(apk.fileDescriptor).st_size == length) { "APK size changed" }

        // Binder is directly exposed to the authorized LocalADB process by Shizuku.
        // Fence the new package-specific operation to the primary-user LocalADB UID.
        val callerUid = Binder.getCallingUid()
        val target = requireNotNull(targetPackage)
        require(DirectInstallRestartPolicy.validPackage(target)) { "Invalid APK package" }
        val createArgs = DirectInstallAttribution.sessionCreateArgs(
            installerPackageName?.ifBlank { null }
        ) + listOf("--pkg", target)
        fun stage(value: String) {
            runCatching { callback?.onStage(value) }
            Log.i(TAG, value)
        }
        var session: String? = null
        try {
            if (stopBeforeCommit) {
                stage("Checking package update eligibility")
                check(DirectInstallRestartPolicy.primaryAppUid(callerUid)) {
                    "Package-update stop is restricted to the primary user"
                }
                val callerPackages = runCommand(listOf("list", "packages", "--user", "0",
                    "--uid", callerUid.toString()))
                check(DirectInstallRestartPolicy.trustedCaller(callerPackages, callerUid)) {
                    "Package-update stop requires the exclusive LocalADB UID"
                }
                val thirdParty = runCommand(listOf("list", "packages", "-3", "--user", "0", target))
                check(DirectInstallRestartPolicy.canStopTarget(target, thirdParty)) {
                    "Package-update stop requires the selected installed third-party app"
                }
            }
            stage("pm install-create: starting")
            val created = runCommand(createArgs)
            val id = Regex("""\[(\d+)\]""").find(created)?.groupValues?.get(1)
                ?: error("Cannot determine package install session: ${created.take(200)}")
            session = id
            stage("pm install-create: completed")

            stage("pm install-write: 0% transferred")
            val process = ProcessBuilder(
                "/system/bin/pm", "install-write", "-S", length.toString(),
                id, "base.apk", "-"
            ).redirectErrorStream(true).start()
            try {
                val output = runBounded(process) {
                    var written = 0L
                    ParcelFileDescriptor.AutoCloseInputStream(ParcelFileDescriptor.dup(apk.fileDescriptor)).use { input ->
                    process.outputStream.use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (written < length) {
                        val count = input.read(buffer, 0,
                            minOf(buffer.size.toLong(), length - written).toInt())
                        check(count > 0) { "APK stream ended early" }
                        output.write(buffer, 0, count)
                        written += count

                    }
                    output.flush()
                    }
                    }
                }
                check(output.contains("Success", ignoreCase = true)) {
                    "APK transfer failed: ${output.take(300)}"
                }
            } finally {
                if (process.isAlive) process.destroyForcibly()
            }
            stage("pm install-write: 100% transferred")
            stage("pm install-write: completed")
            if (stopBeforeCommit) {
                // Android 17 can restore a task when its app is killed by package replacement.
                // Stop it only after the APK transfer succeeds, before the replacement starts.
                stage("Closing app before package update")
                runCommand(DirectInstallRestartPolicy.stopArgs(target), "/system/bin/am")
                stage("App closed before package update")
            }
            stage("pm install-commit: starting")
            val outcome = runCommand(listOf("install-commit", id))
            check(outcome.contains("Success", ignoreCase = true)) {
                "Package manager: ${outcome.take(300)}"
            }
            stage("pm install-commit: completed")
            session = null
            return "Success"
        } catch (failure: Exception) {
            Log.w(TAG, "Direct APK installation failed: ${failure.javaClass.simpleName}", failure)
            throw failure
        } finally {
            session?.let { id ->
                runCatching { runCommand(listOf("install-abandon", id)) }
                stage("pm install-abandon: failed session cleanup")
            }
            apk.close()
        }
    }

    private fun runCommand(args: List<String>, executable: String = "/system/bin/pm"): String {
        val process = ProcessBuilder(listOf(executable) + args)
            .redirectErrorStream(true).start()
        return try { runBounded(process) { process.outputStream.close() } } finally {
            if (process.isAlive) process.destroyForcibly()
        }
    }

    /** Drain output concurrently and enforce a deadline even while writing stdin. */
    private fun runBounded(process: java.lang.Process, write: () -> Unit): String {
        val timedOut = AtomicBoolean(false)
        val output = ByteArrayOutputStream()
        val reader = Thread {
            runCatching {
                process.inputStream.use { input ->
                    val buffer = ByteArray(4096)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        val remaining = 4096 - output.size()
                        if (remaining > 0) output.write(buffer, 0, minOf(count, remaining))
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        val scheduler = Executors.newSingleThreadScheduledExecutor()
        val timeout = scheduler.schedule({
            timedOut.set(true)
            process.destroyForcibly()
        }, 180, TimeUnit.SECONDS)
        try {
            try {
                write()
            } catch (failure: Exception) {
                if (timedOut.get()) error("Package manager timed out")
                throw failure
            }
            check(process.waitFor(180, TimeUnit.SECONDS) && !timedOut.get()) { "Package manager timed out" }
            reader.join(2_000)
            check(!reader.isAlive) { "Package manager output did not close" }
            val text = output.toString(Charsets.UTF_8.name())
            check(process.exitValue() == 0) {
                "Package manager returned ${process.exitValue()}: ${text.take(400)}"
            }
            return text.trim()
        } finally {
            timeout.cancel(false)
            scheduler.shutdownNow()
            if (process.isAlive) process.destroyForcibly()
            runCatching { process.inputStream.close() }
        }
    }

    companion object {
        private const val TAG = "LocalAdbDirectInstall"
    }
}
