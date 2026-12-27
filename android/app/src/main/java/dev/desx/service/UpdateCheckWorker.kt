package dev.desx.service

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.desx.DesxApp
import dev.desx.update.UpdateCheckTrigger
import java.util.concurrent.TimeUnit

class UpdateCheckWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? DesxApp ?: return Result.success()
        val manager = app.session.updateManager
        if (!manager.autoCheck.value) return Result.success()
        runCatching { manager.checkForUpdate(UpdateCheckTrigger.PERIODIC) }
            .onFailure { Log.w(TAG, "Periodic update check failed", it) }
        return Result.success()
    }

    companion object {
        private const val TAG = "UpdateCheckWorker"
        private const val PERIODIC_WORK_NAME = "mconnect_update_check"
        private const val CHECK_INTERVAL_HOURS = 24L

        private val networkConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                CHECK_INTERVAL_HOURS,
                TimeUnit.HOURS
            )
                .setConstraints(networkConstraints)
                .setInitialDelay(CHECK_INTERVAL_HOURS, TimeUnit.HOURS)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.UPDATE,
                request
            )
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
        }
    }
}
