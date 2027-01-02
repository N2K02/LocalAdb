package dev.n2k02.localadb

import java.util.UUID

/** Pure installation decisions, independently unit-tested without Android framework stubs. */
internal object ApkInstallPolicy {
    const val MAX_APK_BYTES = 512L * 1024 * 1024
    private val sessionPattern =
        Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

    fun validSession(value: String): Boolean =
        sessionPattern.matches(value) &&
            runCatching { UUID.fromString(value).toString() == value }.getOrDefault(false)

    fun validLength(bytes: Long): Boolean = bytes in 1..MAX_APK_BYTES

    const val NATIVE_INSTALL_TIMEOUT_MS = 10 * 60_000L
    const val ABANDONED_APK_AGE_MS = 30 * 60_000L
    fun expiredTemporaryFile(modified: Long, now: Long, active: Boolean): Boolean =
        !active && modified > 0 && modified <= now && now - modified >= ABANDONED_APK_AGE_MS

    /** Only UUID-named installer artifacts; never follow a supplied path or delete arbitrary cache files. */
    fun temporarySession(name: String, allowPartial: Boolean): String? {
        val suffix = when {
            name.endsWith(".apk") -> ".apk"
            allowPartial && name.endsWith(".partial") -> ".partial"
            else -> return null
        }
        return name.removeSuffix(suffix).takeIf(::validSession)
    }

    /** A pending attempt can be removed only after the abandoned-session window. */
    fun canDeleteHistory(finished: Boolean, started: Long, now: Long, active: Boolean): Boolean =
        !active && (finished || expiredTemporaryFile(started, now, false))

    /** Only callers owning a fixed private cache path may invoke this. */
    fun deleteTemporaryFile(file: java.io.File): Boolean = !file.exists() || file.delete() || !file.exists()

    fun canReselect(error: Boolean, abandoned: Boolean): Boolean = error && !abandoned

    /** Never expose provider URIs or raw provider exception text in the popup. */
    fun stagingError(denied: Boolean, unavailable: Boolean, detail: String?): String = when {
        denied -> "Android did not grant LocalADB access to this APK. Choose the same file from Downloads using Files."
        unavailable -> "The APK is missing or cannot be read. Choose the file again from Files."
        detail == "APK exceeds 512 MB" || detail == "APK is empty" || detail == "Invalid APK or unsupported split APK" -> detail
        else -> "Unable to read or validate the selected APK. Choose a valid APK from Files."
    }

    fun installedChanged(previousVersion: Long?, previousUpdate: Long?,
        currentVersion: Long?, currentUpdate: Long?): Boolean {
        if (currentVersion == null || currentUpdate == null) return false
        return previousVersion == null || previousUpdate == null ||
            previousVersion != currentVersion || previousUpdate != currentUpdate
    }

    fun verifiedTarget(previousVersion: Long?, previousUpdate: Long?,
        currentVersion: Long?, currentUpdate: Long?, targetVersion: Long?): Boolean =
        targetVersion != null && currentVersion == targetVersion &&
            installedChanged(previousVersion, previousUpdate, currentVersion, currentUpdate)

    fun result(successResult: Boolean, changed: Boolean, cancelled: Boolean): String =
        when {
            cancelled -> "Installation cancelled"
            successResult && changed -> "Installation completed"
            successResult -> "Installation reported success; version not verified"
            else -> "Installation was not confirmed"
        }
}
