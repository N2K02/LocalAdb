package dev.n2k02.localadb

import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.PermissionInfo
import android.net.Uri
import android.os.Process
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * A Shizuku permission is controlled by the registered Shizuku manager's server binder.
 * Android developer permissions can be changed by our own live, authorized ADB shell.
 * Never represent one as the other.
 */
internal data class AppAccess(
    val packageName: String,
    val label: String,
    val uid: Int,
    val system: Boolean,
    val enabled: Boolean,
    val shizukuClient: Boolean,
    val declaredAdbPermissions: List<String>,
    val grantedAdbPermissions: Set<String>,
    val shizukuV3: Boolean = false,
    val grantableAdbPermissions: Set<String> = emptySet(),
    val hasLauncher: Boolean = true,
)

internal object AppAccessPolicy {
    const val SHIZUKU_PERMISSION = "moe.shizuku.manager.permission.API_V23"
    const val SHIZUKU_V3_META = "moe.shizuku.client.V3_SUPPORT"
    private val packagePattern = Regex("[A-Za-z0-9_]+(?:\\.[A-Za-z0-9_]+)+")
    // Only developer permissions in this explicit allowlist are even candidates.
    val supportedAdbPermissions = setOf(
        "android.permission.WRITE_SECURE_SETTINGS",
        "android.permission.DUMP",
        "android.permission.READ_LOGS",
        "android.permission.BATTERY_STATS",
        "android.permission.READ_DEVICE_CONFIG",
    )
    val shizukuManagers = listOf("moe.shizuku.privileged.api", "moe.shizuku.manager")

    fun validTarget(packageName: String, permission: String): Boolean =
        packagePattern.matches(packageName) && permission in supportedAdbPermissions

    fun onlyRequested(requested: Collection<String>): List<String> =
        requested.distinct().filter { it in supportedAdbPermissions }.sorted()

    // The declared API permission is the detection signal. V3 metadata distinguishes modern
    // Shizuku clients from older/legacy clients, not whether the user granted access.
    @Suppress("UNUSED_PARAMETER")
    fun isShizukuClient(requested: Collection<String>, supportsV3: Boolean): Boolean =
        SHIZUKU_PERMISSION in requested

    fun isDeveloperPermission(protectionLevel: Int): Boolean =
        protectionLevel and PermissionInfo.PROTECTION_FLAG_DEVELOPMENT != 0

    fun sameUser(appUid: Int, targetUid: Int): Boolean =
        appUid >= 0 && targetUid >= 0 && appUid / 100_000 == targetUid / 100_000

    fun preferredManager(installed: Collection<String>): String? =
        shizukuManagers.firstOrNull { it in installed }

    fun filter(
        apps: List<AppAccess>, search: String, kind: String,
        shizukuOnly: Boolean, grantedOnly: Boolean?,
    ): List<AppAccess> {
        val phrase = search.trim()
        return apps.filter { app ->
            (phrase.isEmpty() || app.label.contains(phrase, ignoreCase = true) ||
                app.packageName.contains(phrase, ignoreCase = true)) &&
                when (kind) {
                    "User" -> !app.system
                    "System" -> app.system
                    "Disabled" -> !app.enabled
                    "Hidden" -> !app.hasLauncher
                    else -> true
                } &&
                (!shizukuOnly || app.shizukuClient) &&
                when (grantedOnly) {
                    true -> app.grantedAdbPermissions.isNotEmpty()
                    false -> app.declaredAdbPermissions.any { it !in app.grantedAdbPermissions }
                    null -> true
                }
        }.sortedWith(compareBy<AppAccess> { it.label.lowercase(java.util.Locale.ROOT) }
            .thenBy { it.packageName }.thenBy { it.uid })
    }
    /**
     * Fast in-memory filtering for the compact multi-select app list.
     * Multiple options within a group match ANY selected option, while
     * type and access groups combine with AND. Empty group means All.
     */
    fun filterSelection(
        apps: List<AppAccess>,
        search: String,
        types: Set<String>,
        accesses: Set<String>,
        descending: Boolean = false,
    ): List<AppAccess> {
        val term = search.trim()
        val filtered = apps.asSequence().filter { app ->
            (term.isEmpty() || app.label.contains(term, ignoreCase = true) ||
                app.packageName.contains(term, ignoreCase = true)) &&
                (types.isEmpty() || types.any { type -> when (type) {
                    "User" -> !app.system
                    "System" -> app.system
                    "Disabled" -> !app.enabled
                    "Hidden" -> !app.hasLauncher
                    else -> false
                } }) &&
                (accesses.isEmpty() || accesses.any { access -> when (access) {
                    "Shizuku" -> app.shizukuClient
                    "Android granted" -> app.grantedAdbPermissions.isNotEmpty()
                    "Android revoked" -> app.declaredAdbPermissions.any {
                        it !in app.grantedAdbPermissions
                    }
                    else -> false
                } })
        }.sortedWith(compareBy<AppAccess> { it.label.lowercase(java.util.Locale.ROOT) }
            .thenBy { it.packageName }.thenBy { it.uid }).toList()
        return if (descending) filtered.asReversed() else filtered
    }
}

internal object AppAccessRepository {
    private val homeCounts = FreshSummaryCache<Pair<Int, Int>>(5_000L)
    fun invalidateDashboardCounts() = homeCounts.invalidate()

    /**
     * Current Android user only. QUERY_ALL_PACKAGES makes eligible installed apps visible.
     * Shizuku authorization is intentionally UNKNOWN here: PackageManager does not expose
     * the manager's server-side authorization flags.
     *
     * Do not swallow PackageManager failures: the UI must distinguish a failed scan from
     * a genuinely empty list.
     */
    private data class EligiblePackage(
        val packageName: String,
        val application: ApplicationInfo,
        val candidates: List<String>,
        val shizuku: Boolean,
        val supportsV3: Boolean,
    )

    /** Shared eligibility rules for both Home counters and the full Apps list. */
    private suspend fun eligiblePackages(context: Context): List<EligiblePackage> {
        val pm = context.packageManager
        val flags = PackageManager.GET_PERMISSIONS or PackageManager.GET_META_DATA
        @Suppress("DEPRECATION")
        val installed = pm.getInstalledPackages(flags)
        val result = ArrayList<EligiblePackage>()
        val seen = HashSet<Pair<String, Int>>()
        val coroutine = currentCoroutineContext()
        for (pkg in installed) {
            coroutine.ensureActive()
            val ai = pkg.applicationInfo ?: continue
            if (pkg.packageName == context.packageName ||
                !AppAccessPolicy.sameUser(Process.myUid(), ai.uid)) continue
            val requested = pkg.requestedPermissions?.toList().orEmpty()
            val candidates = AppAccessPolicy.onlyRequested(requested)
            val v3 = ai.metaData?.getBoolean(AppAccessPolicy.SHIZUKU_V3_META) == true
            val shizuku = AppAccessPolicy.isShizukuClient(requested, v3)
            if (!shizuku && candidates.isEmpty()) continue
            if (seen.add(pkg.packageName to ai.uid)) {
                result += EligiblePackage(pkg.packageName, ai, candidates, shizuku, v3)
            }
        }
        return result
    }

    /** No labels, launch intents or grantability metadata needed on Home.
     * Counts still come from the same eligible packages and live Android readback. */
    suspend fun dashboardCounts(context: Context): Pair<Int, Int> = withContext(Dispatchers.IO) {
        homeCounts.read(SystemClock.elapsedRealtime())?.let { return@withContext it }
        val generation = homeCounts.generation()
        val pm = context.packageManager
        var clients = 0
        var grants = 0
        for (pkg in eligiblePackages(context)) {
            ensureActive()
            if (pkg.shizuku) clients++
            grants += pkg.candidates.count {
                pm.checkPermission(it, pkg.packageName) == PackageManager.PERMISSION_GRANTED
            }
        }
        val counts = clients to grants
        homeCounts.publish(generation, SystemClock.elapsedRealtime(), counts)
        counts
    }

    suspend fun list(context: Context): List<AppAccess> = withContext(Dispatchers.IO) {
        val pm = context.packageManager
        // Permission protection metadata is identical for every app in this scan.
        val grantable = HashMap<String, Boolean>()
        eligiblePackages(context).map { pkg ->
            ensureActive()
            val ai = pkg.application
            AppAccess(
                packageName = pkg.packageName,
                label = runCatching { ai.loadLabel(pm).toString() }.getOrDefault(pkg.packageName),
                uid = ai.uid,
                system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0,
                enabled = ai.enabled,
                shizukuClient = pkg.shizuku,
                declaredAdbPermissions = pkg.candidates,
                grantedAdbPermissions = pkg.candidates.filterTo(mutableSetOf()) {
                    pm.checkPermission(it, pkg.packageName) == PackageManager.PERMISSION_GRANTED
                },
                shizukuV3 = pkg.shizuku && pkg.supportsV3,
                grantableAdbPermissions = pkg.candidates.filterTo(mutableSetOf()) { permission ->
                    grantable.getOrPut(permission) { isGrantable(pm, permission) }
                },
                hasLauncher = pm.getLaunchIntentForPackage(pkg.packageName) != null,
            )
        }
    }

    @Suppress("DEPRECATION")
    private fun isGrantable(pm: PackageManager, permission: String): Boolean =
        runCatching {
            val info = pm.getPermissionInfo(permission, 0)
            AppAccessPolicy.isDeveloperPermission(info.protectionLevel)
        }.getOrDefault(false)

    private val mutationMutex = Mutex()

    /**
     * Explicit, individually confirmed user request ONLY. No bulk auto-grants.
     * The live shell UID is rechecked immediately before every command; Android's
     * PackageManager readback is the only success signal.
     */
    suspend fun changeAndroidGrant(
        context: Context, packageName: String, permission: String, grant: Boolean,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        mutationMutex.withLock {
            invalidateDashboardCounts()
            try {
                Result.success(changeOne(context.applicationContext, packageName, permission, grant))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Result.failure(error)
            } finally {
                invalidateDashboardCounts()
            }
        }
    }

    private suspend fun changeOne(
        context: Context, packageName: String, permission: String, grant: Boolean,
    ) {
        require(AppAccessPolicy.validTarget(packageName, permission)) {
            "Unsupported Android permission or package name"
        }
        require(packageName != context.packageName) {
            "LocalAdb's own permissions are managed automatically after UID 2000 verification"
        }
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val pkg = pm.getPackageInfo(packageName, PackageManager.GET_PERMISSIONS)
        val targetUid = pkg.applicationInfo?.uid ?: error("Application record unavailable")
        require(AppAccessPolicy.sameUser(Process.myUid(), targetUid)) {
            "Cross-profile permission changes are not supported"
        }
        require(pkg.requestedPermissions?.contains(permission) == true) {
            "The target app has not declared this Android permission"
        }
        check(isGrantable(pm, permission)) {
            "Android does not classify this permission as ADB-grantable"
        }
        check(AdbEngine.status.value.connected && AdbTransport.isConnected &&
            AdbTransport.exec("id -u", timeoutMs = 3_000).getOrNull()?.trim() == "2000") {
            "A live, authorized ADB shell UID 2000 is required"
        }
        val expected = if (grant) PackageManager.PERMISSION_GRANTED
                       else PackageManager.PERMISSION_DENIED
        val previous = pm.checkPermission(permission, packageName)
        if (previous == expected) return

        val userId = targetUid / 100_000
        val command = "pm " + (if (grant) "grant" else "revoke") +
            " --user " + userId + " " + packageName + " " + permission
        // ADB command failure is not proof of success; likewise shell output alone
        // is never proof of the resulting Android permission state.
        AdbTransport.exec(command, timeoutMs = 10_000).getOrThrow()
        repeat(5) {
            if (pm.checkPermission(permission, packageName) == expected) return
            delay(200)
        }
        error("Android did not confirm the permission change; the displayed state was not updated")
    }

    fun installedManager(context: Context): String? {
        val pm = context.packageManager
        val found = AppAccessPolicy.shizukuManagers.filter { pkg ->
            runCatching {
                val ai = pm.getApplicationInfo(pkg, 0)
                ai.enabled && pm.getLaunchIntentForPackage(pkg) != null
            }.getOrDefault(false)
        }
        return AppAccessPolicy.preferredManager(found)
    }

    /** The installed manager has the right UID; no undocumented exported component intents. */
    fun openShizukuManager(context: Context): Boolean {
        val name = installedManager(context) ?: return false
        val launch = context.packageManager.getLaunchIntentForPackage(name) ?: return false
        return runCatching {
            context.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        }.getOrDefault(false)
    }

    fun openProject(context: Context): Boolean = runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/rushiranpise/Shizuku-Next"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        true
    }.getOrDefault(false)
}
