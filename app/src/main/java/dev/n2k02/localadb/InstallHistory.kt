package dev.n2k02.localadb

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.work.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal object InstallHistoryPolicy {
    const val RETENTION_MS = 3 * 24 * 60 * 60 * 1000L
    const val MAX_RECORDS = 200
    fun retained(start: Long, now: Long): Boolean = start > 0 && start <= now && now - start < RETENTION_MS
}

internal object InstallHistory {
    private fun file(c: Context) = android.util.AtomicFile(java.io.File(c.applicationContext.noBackupFilesDir, "apk_install_history.json"))
    val revision = MutableStateFlow(0L)
    fun filename(c: Context, uri: Uri): String = runCatching {
        c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0).orEmpty().substringAfterLast('/').take(180) else ""
        }.orEmpty()
    }.getOrDefault("")
    private fun load(c: Context): List<JSONObject> {
        val a = try { JSONArray(file(c).readFully().toString(Charsets.UTF_8)) } catch (_: java.io.FileNotFoundException) { JSONArray() }
        return (0 until a.length()).mapNotNull { a.optJSONObject(it) }
    }
    private fun prune(rows: List<JSONObject>): List<JSONObject> = rows.filter {
        InstallHistoryPolicy.retained(it.optLong("started"), System.currentTimeMillis())
    }.sortedByDescending { it.optLong("started") }.take(InstallHistoryPolicy.MAX_RECORDS)
    private fun write(c: Context, rows: List<JSONObject>) {
        val atomic = file(c)
        val output = atomic.startWrite()
        try { output.write(JSONArray(rows).toString().toByteArray(Charsets.UTF_8)); atomic.finishWrite(output) }
        catch (failure: Exception) { atomic.failWrite(output); throw failure }
        revision.value++
    }
    @Synchronized fun read(c: Context): List<JSONObject> {
        val old = load(c)
        val fresh = prune(old)
        if (fresh.size != old.size) write(c, fresh)
        return fresh
    }
    @Synchronized fun begin(c: Context, id: String, pkg: String, name: String, method: String,
        filename: String, previous: String, previousCode: Long?, target: String, targetCode: Long?) {
        runCatching {
            val row = JSONObject().put("id", id).put("package", pkg).put("name", name.take(180))
                .put("method", method).put("apk", filename.take(180))
                .put("previous", previous.take(120)).put("previous_code", previousCode ?: JSONObject.NULL)
                .put("target", target.take(120)).put("target_code", targetCode ?: JSONObject.NULL)
                .put("started", System.currentTimeMillis()).put("status", "Pending / not verified")
            write(c, prune(listOf(row) + load(c).filter { it.optString("id") != id }))
        }.onFailure { android.util.Log.w("LocalAdbHistory", "Could not record install", it) }
        scheduleCleanup(c)
    }
    @Synchronized fun finish(c: Context, id: String, status: String, message: String, stages: List<String> = emptyList()) {
        runCatching {
            val rows = read(c)
            val row = rows.firstOrNull { it.optString("id") == id } ?: return
            if (row.has("finished")) return
            row.put("status", status).put("finished", System.currentTimeMillis()).put("details", message.take(2000))
                .put("stages", JSONArray(stages.takeLast(80).map { it.take(220) }))
            write(c, rows)
        }.onFailure { android.util.Log.w("LocalAdbHistory", "Could not record result", it) }
    }
    data class DeleteResult(val removed: Int, val retained: Int, val cleanupFailures: Int,
        val abandonedFiles: Int = 0)

    /** Exact private session files only; never delete an original provider URI or installed app.
     * Pending attempts are fenced by age and live session ownership. Failed cleanup keeps the
     * record so the user can retry; a late result cannot recreate a removed record.
     */
    @Synchronized fun delete(c: Context, id: String?, homeBusy: Boolean,
        now: Long = System.currentTimeMillis()): DeleteResult {
        require(id == null || ApkInstallPolicy.validSession(id))
        val rows = load(c)
        var removed = 0
        var retained = 0
        var failures = 0
        val remaining = rows.filter { row ->
            val session = row.optString("id")
            if (id != null && session != id) return@filter true
            if (!ApkInstallPolicy.validSession(session)) {
                failures++
                return@filter true
            }
            val home = row.optString("method").startsWith("Home ·")
            val active = ApkInstallProvider.isSessionInUse(session) || (home && homeBusy)
            if (!ApkInstallPolicy.canDeleteHistory(row.has("finished"), row.optLong("started"), now, active)) {
                retained++
                return@filter true
            }
            val popup = ApkInstallProvider.file(c, session)
            val homeApk = AndroidAutoApkProvider.sessionFile(c, session)
            val paths = listOf(popup, java.io.File(popup.parentFile, "$session.partial"), homeApk)
            val grantsRevoked = listOf(ApkInstallProvider.uri(c, session), AndroidAutoApkProvider.uri(c, session))
                .map { uri -> runCatching { c.revokeUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }.isSuccess }
                .all { it }
            val filesRemoved = paths.map { path -> runCatching { ApkInstallPolicy.deleteTemporaryFile(path) }.getOrDefault(false) }
                .all { it }
            if (grantsRevoked && filesRemoved) {
                removed++
                false
            } else {
                failures++
                true
            }
        }
        if (removed > 0) write(c, remaining)
        // Bulk cleanup also removes expired unrecorded snapshots left by process death.
        // Recent files and all retained history IDs are protected.
        var abandonedFiles = 0
        if (id == null) {
            val protected = remaining.map { it.optString("id") }.toSet()
            for (home in listOf(false, true)) {
                if (home && homeBusy) continue
                val directory = java.io.File(c.cacheDir, if (home) "android_auto_installer" else "apk_install")
                val candidates = directory.listFiles() ?: emptyArray()
                for (candidate in candidates) {
                    val session = ApkInstallPolicy.temporarySession(candidate.name, allowPartial = !home) ?: continue
                    if (session in protected || !ApkInstallPolicy.expiredTemporaryFile(
                            candidate.lastModified(), now, ApkInstallProvider.isSessionInUse(session))) continue
                    val revoked = if (candidate.name.endsWith(".apk")) runCatching {
                        val uri = if (home) AndroidAutoApkProvider.uri(c, session) else ApkInstallProvider.uri(c, session)
                        c.revokeUriPermission(uri, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }.isSuccess else true
                    val deleted = runCatching { ApkInstallPolicy.deleteTemporaryFile(candidate) }.getOrDefault(false)
                    if (revoked && deleted) abandonedFiles++ else failures++
                }
            }
        }
        return DeleteResult(removed, retained, failures, abandonedFiles)
    }

    fun scheduleCleanup(c: Context) {
        runCatching { WorkManager.getInstance(c.applicationContext).enqueueUniquePeriodicWork(
            "localadb-install-history-expiry", ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<InstallHistoryCleanupWorker>(1, TimeUnit.HOURS).build()) }
    }
}
class InstallHistoryCleanupWorker(context: Context, params: WorkerParameters) : Worker(context, params) {
    override fun doWork(): Result = try {
        ApkInstallProvider.cleanupExpired(applicationContext)
        InstallHistory.read(applicationContext)
        Result.success()
    }
        catch (_: Exception) { Result.retry() }
}
