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

    fun canReselect(error: Boolean, abandoned: Boolean): Boolean = error && !abandoned

    /** Only exact MediaStore Downloads rows; no guessing paths or latest files. */
    fun isDownloadUri(scheme: String?, authority: String?, parts: List<String>, extra: Boolean): Boolean =
        !extra && scheme == "content" && authority == "media" && parts.size == 3 &&
            (parts[0] == "external" || parts[0] == "external_primary" || parts[0].matches(Regex("[0-9a-fA-F]{4}-[0-9a-fA-F]{4}"))) &&
            parts[1] == "downloads" && parts[2].toLongOrNull()?.let { it > 0 && it.toString() == parts[2] } == true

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
