package dev.n2k02.localadb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/** WorkManager persists a low-frequency recovery opportunity across process death. */
class AdbRecoveryWorker(context: Context, params: WorkerParameters): CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        if (inputData.getBoolean(AUTOMATION_KEY, false)) {
            // The user's own automation asked for Shizuku, whatever the background options say.
            if (!AdbSettings.stopped(app))
                UnattendedRecovery.run(app, AUTOMATION_WAIT_MS, askedByUser = true)
            return Result.success()
        }
        if (!AdbSettings.backgroundRecoveryAllowed(app)) return Result.success()
        val bootRequest = inputData.getBoolean(BOOT_KEY, false)
        if (bootRequest && !AdbSettings.get(app, AdbSettings.Option.START_ON_BOOT)) return Result.success()
        // Boot startup and periodic health monitoring are independent choices.
        if (!AdbWorkerStartPolicy.shouldStart(bootRequest,
                AdbSettings.get(app, AdbSettings.Option.WATCHDOG))) return Result.success()
        return if (bootRequest) afterRestart(app) else check(app)
    }

    private suspend fun afterRestart(app: Context): Result {
        // Give the Android debugging stack time to initialize after unlock.
        delay(3_000)
        val outcome = UnattendedRecovery.run(app, UnattendedRecovery.BUDGET_MS)
        Log.i(TAG, "Start on boot: $outcome, attempt ${runAttemptCount + 1}")
        val again = AdbWorkerStartPolicy.tryBootAgain(outcome, runAttemptCount)
        if (inputData.getBoolean(RESTARTED_KEY, false)) StartupReport.record(app, outcome, again)
        if (outcome == UnattendedRecovery.Outcome.READY) StartupReport.setMisses(app, 0)
        return if (again) Result.retry() else Result.success()
    }

    private suspend fun check(app: Context): Result {
        val misses = StartupReport.misses(app)
        val outcome = if (MissedRecovery.due(misses))
            UnattendedRecovery.run(app, UnattendedRecovery.CHECK_BUDGET_MS)
        else UnattendedRecovery.Outcome.GAVE_UP
        StartupReport.setMisses(app, AdbWorkerStartPolicy.missesAfter(outcome, misses))
        if (outcome == UnattendedRecovery.Outcome.READY) StartupReport.recordLateSuccess(app)
        else Log.i(TAG, "Background check: $outcome")
        return Result.success()
    }

    companion object {
        private const val TAG = "LocalAdbRecovery"
        private const val AUTOMATION = "localadb-automation-start"
        private const val AUTOMATION_KEY = "automation"
        private const val AUTOMATION_WAIT_MS = 60_000L
        private const val PERIODIC = "localadb-watchdog"
        private const val BOOT = "localadb-boot"
        private const val BOOT_KEY = "boot"
        private const val RESTARTED_KEY = "restarted"
        fun schedule(context: Context) {
            val manager = WorkManager.getInstance(context)
            if (AdbSettings.get(context, AdbSettings.Option.WATCHDOG) &&
                !AdbSettings.stopped(context)) {
                manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<AdbRecoveryWorker>(15, TimeUnit.MINUTES).build())
            } else manager.cancelUniqueWork(PERIODIC)
        }

        /**
         * After a restart ADB can only be reached through Wireless debugging, which needs Wi-Fi.
         * Android itself holds the work until Wi-Fi is there, however long that takes, so waiting
         * costs nothing. An app update leaves TCP/5555 running and can use any network.
         */
        fun onBoot(context: Context, restarted: Boolean) {
            val startOnBoot = AdbSettings.get(context, AdbSettings.Option.START_ON_BOOT)
            if (!AdbWorkerStartPolicy.bootStarts(startOnBoot, restarted, AdbSettings.stopped(context))) return
            if (restarted) AdbSettings.setStopped(context, false)
            schedule(context)
            StartupReport.setMisses(context, 0)
            if (restarted) StartupReport.waiting(context)
            val data = Data.Builder().putBoolean(BOOT_KEY, true)
                .putBoolean(RESTARTED_KEY, restarted).build()
            val request = OneTimeWorkRequestBuilder<AdbRecoveryWorker>().setInputData(data)
                .setConstraints(if (restarted) onWifi() else
                    Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, 30, TimeUnit.SECONDS)
            // Older versions would need a notification for expedited work.
            if (Build.VERSION.SDK_INT >= 31)
                request.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            WorkManager.getInstance(context)
                .enqueueUniqueWork(BOOT, ExistingWorkPolicy.REPLACE, request.build())
        }

        /** Wi-Fi, also when a VPN runs on top of it. */
        private fun onWifi(): Constraints = Constraints.Builder().setRequiredNetworkRequest(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN).build(),
            NetworkType.CONNECTED).build()

        fun onAutomationStart(context: Context) {
            if (AdbSettings.stopped(context)) return
            val data = Data.Builder().putBoolean(AUTOMATION_KEY, true).build()
            WorkManager.getInstance(context).enqueueUniqueWork(AUTOMATION, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<AdbRecoveryWorker>().setInputData(data).build())
        }
        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(AUTOMATION)
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
            WorkManager.getInstance(context).cancelUniqueWork(BOOT)
        }
    }
}

class AdbBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED ->
                AdbRecoveryWorker.onBoot(context.applicationContext, restarted = true)
            Intent.ACTION_MY_PACKAGE_REPLACED ->
                AdbRecoveryWorker.onBoot(context.applicationContext, restarted = false)
        }
    }
}

/** Pure policy: disabling periodic health monitoring must not disable boot startup. */
internal object AdbWorkerStartPolicy {
    const val BOOT_ATTEMPTS = 5

    fun shouldStart(bootRequest: Boolean, watchdogEnabled: Boolean): Boolean =
        bootRequest || watchdogEnabled

    /**
     * As in the other N2K02 apps, the switch opts back in after a restart, even after Quit.
     * An app update keeps things as they were: Quit stays Quit.
     */
    fun bootStarts(startOnBoot: Boolean, restarted: Boolean, quit: Boolean): Boolean =
        startOnBoot && (restarted || !quit)

    /** Only a run that ran out of time is worth repeating; the 15-minute check follows later. */
    fun tryBootAgain(outcome: UnattendedRecovery.Outcome, earlierAttempts: Int): Boolean =
        outcome == UnattendedRecovery.Outcome.GAVE_UP && earlierAttempts + 1 < BOOT_ATTEMPTS

    fun missesAfter(outcome: UnattendedRecovery.Outcome, misses: Int): Int = when (outcome) {
        UnattendedRecovery.Outcome.READY -> 0
        UnattendedRecovery.Outcome.GAVE_UP -> misses + 1
        // Ends at once, so it costs too little to slow down.
        UnattendedRecovery.Outcome.NO_ROUTE, UnattendedRecovery.Outcome.STOPPED -> misses
    }
}
