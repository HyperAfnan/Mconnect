package dev.desx

import android.app.Application
import dev.desx.service.DeckService
import dev.desx.service.ReconnectWorker
import dev.desx.session.DeckSession
import dev.desx.widget.DeckActionsWidgetProvider

class DesxApp : Application() {

    lateinit var session: DeckSession
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        session = DeckSession(this)
        DeckService.createChannel(this)
        DeckActionsWidgetProvider.startObserving(this, session)
        if (session.pairingManager.getPairedDecks().isNotEmpty()) {
            ReconnectWorker.schedule(this)
        }
    }

    companion object {
        var instance: DesxApp? = null
            private set
    }
}
