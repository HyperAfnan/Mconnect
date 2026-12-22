package dev.desx.pairing

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import dev.desx.model.DiscoveredDeck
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
    val pairedAtMs: Long = System.currentTimeMillis(),
    val certFingerprintSha256: String? = null
)

class PairingManager(context: Context) {

    companion object {
        private const val TAG = "PairingManager"
        private const val LEGACY_PREFS_NAME = "desx_pairing_prefs"
        private const val SECURE_PREFS_NAME = "desx_secure_pairing_prefs"
        private const val KEY_PAIRED_DECKS = "paired_decks"
        private const val KEY_CLIENT_DEVICE_ID = "client_device_id"
    }

    private val prefs: SharedPreferences = createEncryptedPrefs(context)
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
        val withCert = list.filter { !it.certFingerprintSha256.isNullOrBlank() }
        var sanitizedEndpoints = 0
        val valid = withCert.map { deck ->
            if (deck.lastKnownEndpoint.isNotBlank() && !DiscoveredDeck.isValidEndpoint(deck.lastKnownEndpoint)) {
                sanitizedEndpoints++
                deck.copy(lastKnownEndpoint = "")
            } else {
                deck
            }
        }
        if (withCert.size != list.size || sanitizedEndpoints > 0) {
            if (withCert.size != list.size) {
                Log.w(TAG, "Purged ${list.size - withCert.size} legacy paired decks missing certificate fingerprints")
            }
            if (sanitizedEndpoints > 0) {
                Log.w(TAG, "Cleared $sanitizedEndpoints malformed stored endpoints; will refresh via discovery")
            }
            val serialized = json.encodeToString(valid)
            prefs.edit().putString(KEY_PAIRED_DECKS, serialized).apply()
        }
        cachedDecks = valid
        _pairedDaemonIds.value = valid.map { it.daemonId }.toSet()
        return valid
    }

    private fun createEncryptedPrefs(context: Context): SharedPreferences {
        return try {
            initEncryptedSharedPreferences(context)
        } catch (e: Exception) {
            Log.w(TAG, "Hardware Keystore / EncryptedSharedPreferences error; attempting self-healing recovery", e)
            try {
                // Delete corrupted or unreadable preferences file and retry
                deleteCorruptedSecurePrefs(context)
                initEncryptedSharedPreferences(context)
            } catch (recoveryException: Exception) {
                Log.e(TAG, "Critical: Secure Keystore unavailable. Refusing to store pairing tokens in plaintext.", recoveryException)
                throw SecurityException("Hardware Keystore is unavailable or corrupted; refusing plaintext credential fallback", recoveryException)
            }
        }
    }

    private fun initEncryptedSharedPreferences(context: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(context)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        val secure = EncryptedSharedPreferences.create(
            context,
            SECURE_PREFS_NAME,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
        )
        migrateLegacyPrefsIfPresent(context, secure)
        return secure
    }

    private fun deleteCorruptedSecurePrefs(context: Context) {
        try {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.N) {
                context.deleteSharedPreferences(SECURE_PREFS_NAME)
            } else {
                context.getSharedPreferences(SECURE_PREFS_NAME, Context.MODE_PRIVATE).edit().clear().commit()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to delete corrupted secure shared preferences file", e)
        }
    }

    private fun migrateLegacyPrefsIfPresent(context: Context, securePrefs: SharedPreferences) {
        try {
            val legacy = context.getSharedPreferences(LEGACY_PREFS_NAME, Context.MODE_PRIVATE)
            val legacyDecks = legacy.getString(KEY_PAIRED_DECKS, null)
            val legacyClientId = legacy.getString(KEY_CLIENT_DEVICE_ID, null)

            if (legacyDecks != null && !securePrefs.contains(KEY_PAIRED_DECKS)) {
                securePrefs.edit().putString(KEY_PAIRED_DECKS, legacyDecks).apply()
            }
            if (legacyClientId != null && !securePrefs.contains(KEY_CLIENT_DEVICE_ID)) {
                securePrefs.edit().putString(KEY_CLIENT_DEVICE_ID, legacyClientId).apply()
            }
            if (legacy.all.isNotEmpty()) {
                legacy.edit().clear().apply()
                Log.i(TAG, "Successfully migrated legacy plaintext pairing tokens to EncryptedSharedPreferences and wiped plaintext prefs")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to migrate legacy prefs", e)
        }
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
                authToken = permanentToken,
                certFingerprintSha256 = payload.certFingerprintSha256
            )
        )
        cachedDecks = current
        _pairedDaemonIds.value = current.map { it.daemonId }.toSet()
        val serialized = json.encodeToString(current)
        prefs.edit().putString(KEY_PAIRED_DECKS, serialized).apply()
    }

    fun updatePairedDeck(deck: PairedDeck) {
        val sanitizedDeck = if (deck.lastKnownEndpoint.isNotBlank() && !DiscoveredDeck.isValidEndpoint(deck.lastKnownEndpoint)) {
            Log.w(TAG, "Refusing to store invalid endpoint '${deck.lastKnownEndpoint}' for ${deck.deviceName}")
            return
        } else {
            deck
        }
        val current = getPairedDecks().toMutableList()
        current.removeAll { it.daemonId == sanitizedDeck.daemonId }
        current.add(sanitizedDeck)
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
