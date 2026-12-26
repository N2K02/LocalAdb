package dev.n2k02.localadb

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.WorkManager
import dev.n2k02.adb.core.AdbNetworkAccess
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/** WorkManager persists a low-frequency recovery opportunity across process death. */
class AdbRecoveryWorker(context: Context, params: WorkerParameters): CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        if (inputData.getBoolean(AUTOMATION_KEY, false)) return startForAutomation(app)
        if (!AdbSettings.backgroundRecoveryAllowed(app)) return Result.success()
        val bootRequest = inputData.getBoolean("boot", false)
        if (bootRequest) {
            if (!AdbSettings.get(app, AdbSettings.Option.START_ON_BOOT)) return Result.success()
            // Give the Android debugging stack time to initialize after unlock.
            delay(3_000)
            AdbEngine.restoreAfterReboot(app)
        }
        // Boot startup and periodic health monitoring are independent choices.
        if (AdbWorkerStartPolicy.shouldStart(bootRequest,
                AdbSettings.get(app, AdbSettings.Option.WATCHDOG)))
            AdbEngine.start(app)
        return Result.success()
    }

    /** The user's own automation asked for Shizuku: bring ADB up, then wait briefly for the server. */
    private suspend fun startForAutomation(app: Context): Result {
        if (AdbSettings.stopped(app) || !AdbNetworkAccess.granted(app)) return Result.success()
        AdbEngine.start(app)
        withTimeoutOrNull(AUTOMATION_WAIT_MS) {
            while (!NativeShizukuManager.serving(app)) delay(1_000)
        }
        return Result.success()
    }

    companion object {
        private const val AUTOMATION = "localadb-automation-start"
        private const val AUTOMATION_KEY = "automation"
        private const val AUTOMATION_WAIT_MS = 60_000L
        private const val PERIODIC = "localadb-watchdog"
        private const val BOOT = "localadb-boot"
        fun schedule(context: Context) {
            val manager = WorkManager.getInstance(context)
            if (AdbSettings.get(context, AdbSettings.Option.WATCHDOG) &&
                !AdbSettings.stopped(context)) {
                manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
                    PeriodicWorkRequestBuilder<AdbRecoveryWorker>(15, TimeUnit.MINUTES).build())
            } else manager.cancelUniqueWork(PERIODIC)
        }
        fun onBoot(context: Context) {
            if (!AdbSettings.get(context, AdbSettings.Option.START_ON_BOOT) ||
                AdbSettings.stopped(context)) return
            val data = androidx.work.Data.Builder().putBoolean("boot", true).build()
            WorkManager.getInstance(context).enqueueUniqueWork(BOOT, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<AdbRecoveryWorker>().setInputData(data)
                    .setInitialDelay(15, TimeUnit.SECONDS).build())
        }
        fun onAutomationStart(context: Context) {
            if (AdbSettings.stopped(context)) return
            val data = androidx.work.Data.Builder().putBoolean(AUTOMATION_KEY, true).build()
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
        if (intent.action == Intent.ACTION_BOOT_COMPLETED ||
            intent.action == Intent.ACTION_MY_PACKAGE_REPLACED)
            AdbRecoveryWorker.onBoot(context.applicationContext)
    }
}

/** Pure policy: disabling periodic health monitoring must not disable boot startup. */
internal object AdbWorkerStartPolicy {
    fun shouldStart(bootRequest: Boolean, watchdogEnabled: Boolean): Boolean =
        bootRequest || watchdogEnabled
}
