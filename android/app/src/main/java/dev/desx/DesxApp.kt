package dev.desx

import android.app.Application
import dev.desx.service.DeckService
import dev.desx.service.ReconnectWorker
import dev.desx.service.UpdateCheckWorker
import dev.desx.session.DeckSession
import dev.desx.update.UpdateCheckTrigger
import dev.desx.update.UpdateNotifier
import dev.desx.widget.DeckActionsWidgetProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class DesxApp : Application() {

    lateinit var session: DeckSession
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = DeckSession(this)
        DeckService.createChannel(this)
        UpdateNotifier.createChannel(this)
        DeckActionsWidgetProvider.startObserving(this, session)
        if (session.updateManager.autoCheck.value) {
            UpdateCheckWorker.schedule(this)
        }
        appScope.launch {
            session.updateManager.checkForUpdate(UpdateCheckTrigger.STARTUP)
        }
        appScope.launch {
            if (session.pairingManager.awaitLoaded().pairedDecks.isNotEmpty()) {
                ReconnectWorker.schedule(this@DesxApp)
            }
        }
    }

    companion object {
        var instance: DesxApp? = null
            private set
    }
}
