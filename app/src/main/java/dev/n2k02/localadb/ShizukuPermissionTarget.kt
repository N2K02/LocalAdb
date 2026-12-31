package dev.n2k02.localadb

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import java.security.MessageDigest

/**
 * Short-lived managed-side identity snapshot for an explicit UI permission
 * decision. PackageManager is authoritative; no package/certificate data is
 * stored in native memory or logged. Shizuku permission flags belong to a UID,
 * so a shared/ambiguous UID cannot safely be changed from a single-app prompt.
 */
internal class ShizukuPermissionTarget private constructor(
    val packageName: String,
    val uid: Int,
    val label: String,
    private val firstInstalled: Long,
    private val lastUpdated: Long,
    private val version: Long,
    private val signerDigests: List<String>,
) {
    companion object {
        fun capture(context: Context, packageName: String, uid: Int): ShizukuPermissionTarget {
            require(uid >= 0 && uid / 100_000 == Process.myUid() / 100_000 &&
                NativeShizukuLifecycle.sameAndroidUser(uid, Process.myUid())) {
                "Shizuku access is only editable for the current Android user."
            }
            val pm = context.packageManager
            fun singleOwner(): Boolean =
                pm.getPackagesForUid(uid)?.distinct() == listOf(packageName)
            require(singleOwner()) {
                "Shizuku grants apply to the entire UID; this app's UID is shared or unavailable."
            }
            @Suppress("DEPRECATION")
            val info = pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS or
                (if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
                else PackageManager.GET_SIGNATURES))
            val application = checkNotNull(info.applicationInfo) { "App is no longer installed." }
            require(info.packageName == packageName && application.uid == uid) {
                "App identity changed. Refresh the app list."
            }
            require(info.requestedPermissions?.contains(NativeShizukuManager.SHIZUKU_API_PERMISSION) == true) {
                "App does not declare the Shizuku API permission."
            }
            @Suppress("DEPRECATION")
            val signatures = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners
                else info.signatures
            require(signatures != null && signatures.size in 1..16 &&
                info.firstInstallTime > 0 && info.lastUpdateTime >= info.firstInstallTime) {
                "App signing or installation identity is unavailable."
            }
            val signers = signatures.map { signature ->
                val bytes = signature.toByteArray()
                require(bytes.size in 1..65_536) { "App signing certificate is unavailable." }
                MessageDigest.getInstance("SHA-256").digest(bytes)
                    .joinToString("") { "%02x".format(it) }
            }.sorted()
            @Suppress("DEPRECATION")
            val version = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
            require(singleOwner()) { "App identity changed. Refresh the app list." }
            return ShizukuPermissionTarget(packageName, uid,
                application.loadLabel(pm).toString().take(200), info.firstInstallTime, info.lastUpdateTime,
                version, signers)
        }
    }

    override fun toString(): String = "ShizukuPermissionTarget(verified)"

    private fun sameIdentity(other: ShizukuPermissionTarget): Boolean =
        packageName == other.packageName && uid == other.uid && label == other.label &&
            firstInstalled == other.firstInstalled && lastUpdated == other.lastUpdated &&
            version == other.version && signerDigests == other.signerDigests

    fun stillMatches(context: Context): Boolean =
        runCatching { capture(context, packageName, uid).sameIdentity(this) }.getOrDefault(false)
}
