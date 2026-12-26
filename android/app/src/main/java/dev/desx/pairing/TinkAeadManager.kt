package dev.desx.pairing

import android.content.Context
import android.os.Build
import android.util.Log
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import java.io.File
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.KeyStore

/**
 * Manages a Hardware/TEE-backed AES-256-GCM Tink AEAD primitive for encrypting
 * Jetpack DataStore files.
 *
 * Self-heals on OEM Keystore invalidation or corrupted keysets by wiping the
 * unreadable keyset + DataStore file and regenerating a fresh master key.
 * Never falls back to plaintext storage.
 */
class TinkAeadManager(
    private val context: Context,
    private val dataStoreFileName: String = DEFAULT_DATASTORE_FILE
) {
    @Volatile
    private var cachedAead: Aead? = null

    fun getOrCreateAead(): Aead {
        cachedAead?.let { return it }
        synchronized(this) {
            cachedAead?.let { return it }
            val aead = try {
                buildAead()
            } catch (e: Exception) {
                if (e !is GeneralSecurityException && e !is IOException && e !is RuntimeException) {
                    throw e
                }
                Log.w(TAG, "Tink keyset / Keystore error; wiping unreadable store and regenerating key", e)
                resetCorruptedKeysetAndStore()
                try {
                    buildAead()
                } catch (recovery: Exception) {
                    Log.e(TAG, "Hardware Keystore unavailable after recovery; refusing plaintext fallback", recovery)
                    throw SecurityException(
                        "Hardware Keystore is unavailable or corrupted; refusing plaintext credential fallback",
                        recovery
                    )
                }
            }
            cachedAead = aead
            return aead
        }
    }

    fun resetCorruptedKeysetAndStore() {
        synchronized(this) {
            cachedAead = null
            deleteSharedPrefs(KEYSET_PREFS_NAME)
            runCatching {
                val storeFile = File(context.filesDir, "datastore/$dataStoreFileName")
                if (storeFile.exists()) {
                    storeFile.delete()
                }
            }.onFailure {
                Log.w(TAG, "Failed to delete corrupted DataStore file", it)
            }
            runCatching {
                val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE)
                keyStore.load(null)
                if (keyStore.containsAlias(MASTER_KEY_ALIAS)) {
                    keyStore.deleteEntry(MASTER_KEY_ALIAS)
                }
            }.onFailure {
                Log.w(TAG, "Failed to delete corrupted Keystore master key alias", it)
            }
        }
    }

    private fun buildAead(): Aead {
        AeadConfig.register()
        val keysetHandle = AndroidKeysetManager.Builder()
            .withSharedPref(context, KEYSET_NAME, KEYSET_PREFS_NAME)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
            .keysetHandle
        return keysetHandle.getPrimitive(Aead::class.java)
    }

    private fun deleteSharedPrefs(name: String) {
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                context.deleteSharedPreferences(name)
            } else {
                context.getSharedPreferences(name, Context.MODE_PRIVATE).edit().clear().commit()
            }
        }.onFailure {
            Log.w(TAG, "Failed to delete shared prefs '$name'", it)
        }
    }

    companion object {
        private const val TAG = "TinkAeadManager"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "desx_master_key_v1"
        private const val MASTER_KEY_URI = "android-keystore://$MASTER_KEY_ALIAS"
        private const val KEYSET_NAME = "desx_pairing_keyset"
        private const val KEYSET_PREFS_NAME = "desx_tink_keyset"
        const val DEFAULT_DATASTORE_FILE = "desx_pairing.pb"
    }
}
