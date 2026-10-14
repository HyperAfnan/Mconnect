package dev.desx.pairing

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class PairedDeck(
    val daemonId: String,
    val deviceName: String,
    val lastKnownEndpoint: String,
    val authToken: String,
    val pairedAtMs: Long = System.currentTimeMillis()
)

class PairingManager(context: Context) {

    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }

    private val _pairedDaemonIds = MutableStateFlow<Set<String>>(emptySet())
    val pairedDaemonIds: StateFlow<Set<String>> = _pairedDaemonIds.asStateFlow()
    private var cachedDecks: List<PairedDeck>? = null

    init {
        loadCachedDecks()
    }

    private fun loadCachedDecks(): List<PairedDeck> {
        val raw = prefs.getString(KEY_PAIRED_DECKS, null)
        val list = if (raw != null) {
            try {
                json.decodeFromString<List<PairedDeck>>(raw)
            } catch (e: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        cachedDecks = list
        _pairedDaemonIds.value = list.map { it.daemonId }.toSet()
        return list
    }

    companion object {
        private const val PREFS_NAME = "desx_pairing_prefs"
        private const val KEY_PAIRED_DECKS = "paired_decks"
        private const val KEY_CLIENT_DEVICE_ID = "client_device_id"
    }

    val clientDeviceId: String
        get() {
            var id = prefs.getString(KEY_CLIENT_DEVICE_ID, null)
            if (id == null) {
                id = UUID.randomUUID().toString()
                prefs.edit().putString(KEY_CLIENT_DEVICE_ID, id).apply()
            }
            return id
        }

    fun getPairedDecks(): List<PairedDeck> {
        return cachedDecks ?: loadCachedDecks()
    }

    fun getPairedDaemonIds(): Set<String> {
        return _pairedDaemonIds.value
    }

    fun savePairing(payload: QrPayload, permanentToken: String = payload.pairingToken) {
        val current = getPairedDecks().toMutableList()
        current.removeAll { it.daemonId == payload.daemonId }
        current.add(
            PairedDeck(
                daemonId = payload.daemonId,
                deviceName = payload.deviceName,
                lastKnownEndpoint = payload.endpoint,
                authToken = permanentToken
            )
        )
        cachedDecks = current
        _pairedDaemonIds.value = current.map { it.daemonId }.toSet()
        val serialized = json.encodeToString(current)
        prefs.edit().putString(KEY_PAIRED_DECKS, serialized).apply()
    }

    fun updatePairedDeck(deck: PairedDeck) {
        val current = getPairedDecks().toMutableList()
        current.removeAll { it.daemonId == deck.daemonId }
        current.add(deck)
        cachedDecks = current
        _pairedDaemonIds.value = current.map { it.daemonId }.toSet()
        val serialized = json.encodeToString(current)
        prefs.edit().putString(KEY_PAIRED_DECKS, serialized).apply()
    }

    fun isPaired(daemonId: String): Boolean {
        return daemonId in _pairedDaemonIds.value
    }

    fun removePairing(daemonId: String) {
        val current = getPairedDecks().filterNot { it.daemonId == daemonId }
        cachedDecks = current
        _pairedDaemonIds.value = current.map { it.daemonId }.toSet()
        val serialized = json.encodeToString(current)
        prefs.edit().putString(KEY_PAIRED_DECKS, serialized).apply()
    }
}
