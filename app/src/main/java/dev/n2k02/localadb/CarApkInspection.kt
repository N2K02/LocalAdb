package dev.n2k02.localadb

import android.app.Activity
import android.content.Intent
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import org.xmlpull.v1.XmlPullParser
import java.io.File

/** Read-only archive inspection. A declaration is not a host approval decision. */
internal object CarApkInspection {
    const val HOST_PACKAGE = "com.google.android.projection.gearhead"
    private const val DECLARATION = "com.google.android.gms.car.application"
    private const val SETTINGS_ACTION = "com.android.settings.action.IA_SETTINGS"

    enum class Declaration { ABSENT, UNREADABLE, DECLARED }
    data class Report(
        val declaration: Declaration,
        val capabilities: List<String> = emptyList(),
        val minSdk: Int? = null,
        val targetSdk: Int? = null,
        val signed: Boolean = false,
        val hostVersion: String? = null,
    ) {
        val summary: String get() = when (declaration) {
            Declaration.ABSENT -> "No standard Android Auto declaration found."
            Declaration.UNREADABLE -> "Android Auto declaration could not be read."
            Declaration.DECLARED -> if (capabilities.isEmpty())
                "Android Auto declaration found; capabilities not identified."
                else "Declared car capabilities: " + capabilities.joinToString(", ")
        }
        val sdkSupported: Boolean get() = minSdk == null || minSdk <= Build.VERSION.SDK_INT
    }

    /** Prefer the already authorized Shizuku service; otherwise use Android's
     * ordinary confirmation flow. Never choose the silent direct installer here. */
    fun automaticPath(shellReady: Boolean): AndroidAutoInstallPolicy.Path =
        if (shellReady) AndroidAutoInstallPolicy.Path.SHELL else AndroidAutoInstallPolicy.Path.APP

    fun requiresInstallApproval(path: AndroidAutoInstallPolicy.Path, sdk: Int): Boolean =
        path == AndroidAutoInstallPolicy.Path.APP || sdk <= 34

    fun declarationSummary(present: Boolean, parsed: Boolean): Declaration = when {
        !present -> Declaration.ABSENT
        !parsed -> Declaration.UNREADABLE
        else -> Declaration.DECLARED
    }

    fun normalizeCapabilities(values: List<String>): List<String> =
        values.map { it.trim() }.filter { it.matches(Regex("[A-Za-z0-9_-]{1,40}")) }
            .distinct().sorted().take(16)

    @Suppress("DEPRECATION")
    fun hostVersion(context: Context): String? = try {
        context.packageManager.getPackageInfo(HOST_PACKAGE, 0).versionName ?: "Version unavailable"
    } catch (_: Exception) { null }

    @Suppress("DEPRECATION")
    fun inspect(context: Context, file: File, signed: Boolean): Report {
        val pm = context.packageManager
        val info = runCatching { pm.getPackageArchiveInfo(file.absolutePath, PackageManager.GET_META_DATA) }
            .getOrNull()?.applicationInfo
        val host = hostVersion(context)
        if (info == null) return Report(Declaration.UNREADABLE, signed = signed, hostVersion = host)
        val metadata = info.metaData
        val present = metadata?.containsKey(DECLARATION) == true
        var parsed = false
        val capabilities = mutableListOf<String>()
        if (present) {
            runCatching {
                val id = metadata?.getInt(DECLARATION, 0) ?: 0
                check(id != 0)
                val archiveInfo = ApplicationInfo(info).apply {
                    sourceDir = file.absolutePath
                    publicSourceDir = file.absolutePath
                }
                pm.getResourcesForApplication(archiveInfo).getXml(id).use { xml ->
                    var root = false
                    var event = xml.eventType
                    var steps = 0
                    while (event != XmlPullParser.END_DOCUMENT && steps++ < 4096) {
                        if (event == XmlPullParser.START_TAG) {
                            if (xml.depth == 1) root = xml.name == "automotiveApp"
                            if (root && xml.depth == 2 && xml.name == "uses") {
                                xml.getAttributeValue(null, "name")?.let { capabilities.add(it) }
                            }
                        }
                        event = xml.next()
                    }
                    parsed = root && event == XmlPullParser.END_DOCUMENT
                }
            }
        }
        return Report(declarationSummary(present, parsed),
            if (parsed) normalizeCapabilities(capabilities) else emptyList(),
            if (Build.VERSION.SDK_INT >= 24) info.minSdkVersion else null,
            info.targetSdkVersion, signed, host)
    }

    /** Use the settings activity published by the installed host; no private actions. */
    fun openSettings(activity: Activity): Boolean {
        val intent = Intent(SETTINGS_ACTION).setPackage(HOST_PACKAGE)
        if (runCatching {
                check(intent.resolveActivity(activity.packageManager) != null)
                activity.startActivity(intent)
            }.isSuccess) return true
        return runCatching {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:" + HOST_PACKAGE)))
        }.isSuccess
    }
}
