package dev.n2k02.localadb

import java.util.Locale

/**
 * Only verified permission states are shown: never copy the mock's
 * placeholder Notifications/Storage/Phone permissions into LocalAdb.
 */
internal object DashboardPresentation {
    private val labels = mapOf(
        "android.permission.NEARBY_WIFI_DEVICES" to "Nearby Wi-Fi",
        "android.permission.ACCESS_LOCAL_NETWORK" to "Local network",
        "android.permission.WRITE_SECURE_SETTINGS" to "Secure settings",
        "android.permission.MANAGE_EXTERNAL_STORAGE" to "All files access",
    )

    /** Special app access is verified separately, never requested via pm grant. */
    fun withDownloadAccess(state: AdbPermissionBootstrap.State, supported: Boolean, granted: Boolean): AdbPermissionBootstrap.State {
        val key = "android.permission.MANAGE_EXTERNAL_STORAGE"
        if (!supported) return state.copy(granted = state.granted - key, unavailable = state.unavailable - key)
        return state.copy(granted = if (granted) state.granted + key else state.granted - key,
            unavailable = if (granted) state.unavailable - key else state.unavailable + key)
    }

    fun permissionName(permission: String): String {
        labels[permission]?.let { return it }
        return permission.substringAfterLast('.').split('_')
            .filter { it.isNotBlank() }
            .joinToString(" ") { word ->
                word.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
            }.ifBlank { permission }
    }

    fun permissionSummary(finished: Boolean, granted: Set<String>, unavailable: Set<String>): String =
        if (!finished) "Checking verified Android permissions…"
        else granted.size.toString() + " granted · " + unavailable.size + " unavailable"

    /** Installation controls reflect availability, not merely APK selection.
     * Privileged paths still revalidate live Binder and UID at execution time. */
    data class InstallerActions(
        val chooseEnabled: Boolean,
        val showMethods: Boolean,
        val systemEnabled: Boolean,
        val shizukuEnabled: Boolean,
    )

    fun installerActions(selected: Boolean, busy: Boolean, pending: Boolean,
                         activityAvailable: Boolean, shizukuReady: Boolean): InstallerActions {
        val idle = !busy && !pending
        val canInstall = selected && idle && activityAvailable
        return InstallerActions(idle, selected, canInstall, canInstall && shizukuReady)
    }

    enum class InstallerPrimaryAction { CHOOSE, INSTALL, NONE }

    fun installerPrimaryAction(selected: Boolean, busy: Boolean, pending: Boolean,
                               installed: Boolean): InstallerPrimaryAction = when {
        busy || pending -> InstallerPrimaryAction.NONE
        !selected || installed -> InstallerPrimaryAction.CHOOSE
        else -> InstallerPrimaryAction.INSTALL
    }

    fun permissionCoverage(finished: Boolean, grantedCount: Int, unavailableCount: Int): Float? {
        if (!finished || grantedCount < 0 || unavailableCount < 0) return null
        val total = grantedCount + unavailableCount
        return if (total > 0) grantedCount.toFloat() / total else null
    }
}
