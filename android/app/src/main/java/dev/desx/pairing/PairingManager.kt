package dev.desx.pairing

import android.content.Context
import android.os.Build
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.core.DataStoreFactory
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.dataStoreFile
import dev.desx.model.DiscoveredDeck
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.util.UUID

@Serializable
data class PairedDeck(
    val daemonId: String,
    val deviceName: String,
    val lastKnownEndpoint: String,
    val pairedAtMs: Long = System.currentTimeMillis(),
    val certFingerprintSha256: String? = null,
    val clientCertFingerprintSha256: String? = null
)

class PairingManager(context: Context) {

    companion object {
        private const val TAG = "PairingManager"
        private const val LEGACY_PREFS_NAME = "desx_pairing_prefs"
        private const val LEGACY_SECURE_PREFS_NAME = "desx_secure_pairing_prefs"
        private const val DATASTORE_FILE_NAME = TinkAeadManager.DEFAULT_DATASTORE_FILE

        private val storeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        @Volatile
        private var sharedDataStore: DataStore<PairingStoreState>? = null

        @Volatile
        private var sharedAeadManager: TinkAeadManager? = null

        private fun getOrCreateDataStore(appContext: Context): DataStore<PairingStoreState> {
            sharedDataStore?.let { return it }
            synchronized(this) {
                sharedDataStore?.let { return it }
                val aeadManager = TinkAeadManager(appContext, DATASTORE_FILE_NAME)
                sharedAeadManager = aeadManager
                val created = DataStoreFactory.create(
                    serializer = EncryptedPairingSerializer(
                        aeadProvider = { aeadManager.getOrCreateAead() }
                    ),
                    corruptionHandler = ReplaceFileCorruptionHandler { ex ->
                        Log.w(TAG, "Pairing DataStore corrupted; resetting encrypted store", ex)
                        aeadManager.resetCorruptedKeysetAndStore()
                        PairingStoreState()
                    },
                    scope = storeScope,
                    produceFile = { appContext.dataStoreFile(DATASTORE_FILE_NAME) }
                )
                sharedDataStore = created
                return created
            }
        }
    }

    private val appContext: Context = context.applicationContext
    private val dataStore: DataStore<PairingStoreState> = getOrCreateDataStore(appContext)

    private val _storeState = MutableStateFlow(PairingStoreState())
    val storeState: StateFlow<PairingStoreState> = _storeState.asStateFlow()

    private val _pairedDaemonIds = MutableStateFlow<Set<String>>(emptySet())
    val pairedDaemonIds: StateFlow<Set<String>> = _pairedDaemonIds.asStateFlow()

    private val _isLoaded = MutableStateFlow(false)
    val isLoaded: StateFlow<Boolean> = _isLoaded.asStateFlow()

    private val loadedDeferred = CompletableDeferred<PairingStoreState>()

    @Volatile
    private var optimisticClientDeviceId: String? = null

    init {
        storeScope.launch {
            loadAndSanitizeInitialState()
        }
    }

    private suspend fun loadAndSanitizeInitialState() {
        try {
            deleteLegacySharedPrefsIfPresent()
            val raw = dataStore.data.first()
            val sanitized = sanitizePairingState(raw)
            if (sanitized.purgedMissingCertCount > 0) {
                Log.w(TAG, "Purged ${sanitized.purgedMissingCertCount} legacy paired decks missing certificate fingerprints")
            }
            if (sanitized.clearedInvalidEndpointCount > 0) {
                Log.w(TAG, "Cleared ${sanitized.clearedInvalidEndpointCount} malformed stored endpoints; will refresh via discovery")
            }

            var effective = sanitized.state
            val needsPersist = sanitized.purgedMissingCertCount > 0 ||
                sanitized.clearedInvalidEndpointCount > 0 ||
                effective.clientDeviceId.isBlank()

            if (effective.clientDeviceId.isBlank()) {
                val generatedId = optimisticClientDeviceId ?: UUID.randomUUID().toString()
                optimisticClientDeviceId = generatedId
                effective = effective.copy(clientDeviceId = generatedId)
            }

            if (needsPersist) {
                val updated = dataStore.updateData { current ->
                    val curSanitized = sanitizePairingState(current).state
                    if (curSanitized.clientDeviceId.isBlank()) {
                        curSanitized.copy(clientDeviceId = effective.clientDeviceId)
                    } else {
                        curSanitized
                    }
                }
                effective = updated
            }

            applyState(effective)
            _isLoaded.value = true
            loadedDeferred.complete(effective)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize encrypted DataStore pairing state", e)
            val fallback = _storeState.value
            _isLoaded.value = true
            loadedDeferred.complete(fallback)
        }
    }

    private fun deleteLegacySharedPrefsIfPresent() {
        listOf(LEGACY_PREFS_NAME, LEGACY_SECURE_PREFS_NAME).forEach { name ->
            runCatching {
                val exists = appContext.getSharedPreferences(name, Context.MODE_PRIVATE).all.isNotEmpty()
                if (exists) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                        appContext.deleteSharedPreferences(name)
                    } else {
                        appContext.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
                    }
                    Log.i(TAG, "Removed legacy SharedPreferences '$name' after migrating to encrypted DataStore")
                }
            }.onFailure {
                Log.w(TAG, "Could not remove legacy SharedPreferences '$name'", it)
            }
        }
    }

    private fun applyState(state: PairingStoreState) {
        _storeState.value = state
        _pairedDaemonIds.value = state.pairedDecks.map { it.daemonId }.toSet()
    }

    /** Suspends until the initial encrypted DataStore load finishes on Dispatchers.IO. */
    suspend fun awaitLoaded(): PairingStoreState = loadedDeferred.await()

    val clientDeviceId: String
        get() {
            val current = _storeState.value.clientDeviceId
            if (current.isNotBlank()) return current
            val generated = optimisticClientDeviceId ?: synchronized(this) {
                optimisticClientDeviceId ?: UUID.randomUUID().toString().also {
                    optimisticClientDeviceId = it
                }
            }
            storeScope.launch {
                runCatching {
                    val persisted = dataStore.updateData { state ->
                        if (state.clientDeviceId.isNotBlank()) state
                        else state.copy(clientDeviceId = generated)
                    }
                    applyState(persisted)
                }.onFailure {
                    Log.e(TAG, "Failed to persist generated clientDeviceId", it)
                }
            }
            return generated
        }

    fun getPairedDecks(): List<PairedDeck> {
        return _storeState.value.pairedDecks
    }

    fun getPairedDaemonIds(): Set<String> {
        return _pairedDaemonIds.value
    }

    fun savePairing(payload: QrPayload, clientCertFingerprintSha256: String? = null) {
        val newDeck = PairedDeck(
            daemonId = payload.daemonId,
            deviceName = payload.deviceName,
            lastKnownEndpoint = payload.endpoint,
            certFingerprintSha256 = payload.certFingerprintSha256,
            clientCertFingerprintSha256 = clientCertFingerprintSha256
        )
        val optimistic = _storeState.value.pairedDecks.filterNot { it.daemonId == newDeck.daemonId } + newDeck
        applyState(_storeState.value.copy(pairedDecks = optimistic))
        storeScope.launch {
            runCatching {
                val updated = dataStore.updateData { state ->
                    val nextDecks = state.pairedDecks.filterNot { it.daemonId == newDeck.daemonId } + newDeck
                    state.copy(pairedDecks = nextDecks)
                }
                applyState(updated)
            }.onFailure {
                Log.e(TAG, "Failed to persist pairing for ${newDeck.deviceName}", it)
            }
        }
    }

    fun updatePairedDeck(deck: PairedDeck) {
        if (deck.lastKnownEndpoint.isNotBlank() && !DiscoveredDeck.isValidEndpoint(deck.lastKnownEndpoint)) {
            Log.w(TAG, "Refusing to store invalid endpoint '${deck.lastKnownEndpoint}' for ${deck.deviceName}")
            return
        }
        val optimistic = _storeState.value.pairedDecks.filterNot { it.daemonId == deck.daemonId } + deck
        applyState(_storeState.value.copy(pairedDecks = optimistic))
        storeScope.launch {
            runCatching {
                val updated = dataStore.updateData { state ->
                    val nextDecks = state.pairedDecks.filterNot { it.daemonId == deck.daemonId } + deck
                    state.copy(pairedDecks = nextDecks)
                }
                applyState(updated)
            }.onFailure {
                Log.e(TAG, "Failed to update paired deck ${deck.deviceName}", it)
            }
        }
    }

    fun isPaired(daemonId: String): Boolean {
        return daemonId in _pairedDaemonIds.value
    }

    fun removePairing(daemonId: String) {
        val optimistic = _storeState.value.pairedDecks.filterNot { it.daemonId == daemonId }
        applyState(_storeState.value.copy(pairedDecks = optimistic))
        storeScope.launch {
            runCatching {
                val updated = dataStore.updateData { state ->
                    state.copy(pairedDecks = state.pairedDecks.filterNot { it.daemonId == daemonId })
                }
                applyState(updated)
            }.onFailure {
                Log.e(TAG, "Failed to remove pairing for $daemonId", it)
            }
        }
    }
}
