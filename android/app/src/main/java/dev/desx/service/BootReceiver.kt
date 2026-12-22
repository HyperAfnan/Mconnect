package dev.desx.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import dev.desx.pairing.PairingManager

class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val hasPairedDecks = runCatching {
            PairingManager(context.applicationContext).getPairedDecks().isNotEmpty()
        }.getOrDefault(false)

        if (!hasPairedDecks) {
            Log.d(TAG, "No paired decks found on $action; skipping auto-connect")
            return
        }

        Log.i(TAG, "Received $action; scheduling background reconnect worker")
        ReconnectWorker.schedule(context.applicationContext)
        ReconnectWorker.enqueueNow(context.applicationContext)
        runCatching { DeckService.ensureStarted(context.applicationContext) }
            .onFailure { Log.w(TAG, "Foreground service start refused on $action", it) }
    }

    companion object {
        private const val TAG = "BootReceiver"
    }
}
