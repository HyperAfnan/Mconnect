package dev.desx.service

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dev.desx.DesxApp
import dev.desx.connection.ConnectionStatus
import java.util.concurrent.TimeUnit

class ReconnectWorker(
    appContext: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? DesxApp ?: return Result.success()
        val session = app.session

        if (session.pairingManager.awaitLoaded().pairedDecks.isEmpty()) {
            return Result.success()
        }
        if (session.connectionManager.isUserDisconnected) {
            return Result.success()
        }

        val status = session.connectionManager.status.value
        if (status == ConnectionStatus.DISCONNECTED || status == ConnectionStatus.RECONNECTING) {
            Log.i(TAG, "Triggering background reconnect (status=$status)")
            session.autoConnectCoordinator.attemptDirectReconnect(graceDelayMs = 0L)
            runCatching { DeckService.ensureStarted(applicationContext) }
                .onFailure { Log.w(TAG, "Foreground service start refused by OS during worker run", it) }
        }

        return Result.success()
    }

    companion object {
        private const val TAG = "ReconnectWorker"
        private const val PERIODIC_WORK_NAME = "mconnect_periodic_reconnect"
        private const val IMMEDIATE_WORK_NAME = "mconnect_immediate_reconnect"

        private val networkConstraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ReconnectWorker>(15, TimeUnit.MINUTES)
                .setConstraints(networkConstraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }

        fun enqueueNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<ReconnectWorker>()
                .setConstraints(networkConstraints)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                IMMEDIATE_WORK_NAME,
                ExistingWorkPolicy.REPLACE,
                request
            )
        }
    }
}
