package dev.n2k02.localadb

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest

/** Generated exact immutable assets inside the signed LocalADB APK; provider
 * exposes them only through the existing read-only shell UID2000 path. */
internal object ShizukuSupervisorAssets {
    private fun directory(abi: ShizukuNativeLibraries.Target): String {
        require(ShizukuNativeLibraries.select(listOf(abi.apkAbi)) == abi)
        return "shizuku-supervisor/${abi.apkAbi}"
    }
    fun readPins(context: Context, abi: ShizukuNativeLibraries.Target): ShizukuSupervisorPlan.Pins {
        val buffer = ByteArray(513)
        var count = 0
        context.assets.open(directory(abi) + "/pins.txt").use { input ->
            while (count < buffer.size) {
                val n = input.read(buffer, count, buffer.size - count)
                if (n < 0) break
                check(n > 0) { "Supervisor pin read made no progress" }
                count += n
            }
        }
        check(count <= 512) { "Supervisor pin manifest is too large" }
        return ShizukuSupervisorPlan.parsePins(String(buffer, 0, count, Charsets.US_ASCII))
    }
    fun writeChecked(context: Context, abi: ShizukuNativeLibraries.Target, target: File) {
        val pins = readPins(context, abi)
        val temp = File.createTempFile("localadb-supervisor-", ".tmp", target.parentFile)
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            var bytes = 0L
            context.assets.open(directory(abi) + "/localadb-shizuku-supervisor").use { input ->
                FileOutputStream(temp).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        check(n > 0) { "Supervisor asset read made no progress" }
                        bytes += n
                        check(bytes <= 2L * 1024 * 1024) { "Supervisor asset too large" }
                        output.write(buffer, 0, n)
                        digest.update(buffer, 0, n)
                    }
                    output.fd.sync()
                }
            }
            check(bytes >= 64 && digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == pins.supervisor) {
                "Supervisor asset integrity verification failed"
            }
            check(temp.renameTo(target)) { "Could not stage verified supervisor" }
        } finally { temp.delete() }
    }
}
