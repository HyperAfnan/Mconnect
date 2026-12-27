package dev.desx.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.desx.DesxApp
import dev.desx.pairing.PairingManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val appContext = context.applicationContext
        val pendingResult = goAsync()
        receiverScope.launch {
            try {
                if (action == Intent.ACTION_MY_PACKAGE_REPLACED) {
                    runCatching { (appContext as? DesxApp)?.session?.updateManager?.onPackageReplaced() }
                        .onFailure { Log.w(TAG, "Failed to reset updater state after package replace", it) }
                }
                val pairingManager = (appContext as? DesxApp)?.session?.pairingManager
                    ?: PairingManager(appContext)
                val hasPairedDecks = runCatching {
                    pairingManager.awaitLoaded().pairedDecks.isNotEmpty()
                }.getOrDefault(false)

                if (!hasPairedDecks) {
                    Log.d(TAG, "No paired decks found on $action; skipping auto-connect")
                    return@launch
                }

                Log.i(TAG, "Received $action; scheduling background reconnect worker")
                ReconnectWorker.schedule(appContext)
                ReconnectWorker.enqueueNow(appContext)
                runCatching { DeckService.ensureStarted(appContext) }
                    .onFailure { Log.w(TAG, "Foreground service start refused on $action", it) }
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "BootReceiver"
        private val receiverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
