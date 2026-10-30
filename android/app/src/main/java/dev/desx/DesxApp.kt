package dev.desx

import android.app.Application
import dev.desx.service.DeckService
import dev.desx.session.DeckSession

class DesxApp : Application() {

    lateinit var session: DeckSession
        private set

    override fun onCreate() {
        super.onCreate()
        session = DeckSession(this)
        DeckService.createChannel(this)
    }
}
