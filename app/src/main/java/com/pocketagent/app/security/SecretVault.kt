package com.pocketagent.app.security

import android.content.Context
import android.util.Base64
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.crypto.tink.Aead
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private val Context.secretDataStore by preferencesDataStore(name = "pocket_agent_vault")

/**
 * Stores user API keys in DataStore encrypted with Google Tink (AES-256-GCM)
 * and a master key kept in Android Keystore.
 */
class SecretVault(private val context: Context) {

    private val initMutex = Mutex()
    @Volatile private var cachedAead: Aead? = null

    private suspend fun getAead(): Aead {
        cachedAead?.let { return it }
        return initMutex.withLock {
            cachedAead?.let { return@withLock it }
            withContext(Dispatchers.IO) {
                AeadConfig.register()
                AndroidKeysetManager.Builder()
                    .withSharedPref(context, "pocket_agent_keyset", "pocket_agent_keyset_prefs")
                    .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
                    .withMasterKeyUri("android-keystore://pocket_agent_master_key")
                    .build()
                    .keysetHandle
                    .getPrimitive(Aead::class.java)
                    .also { cachedAead = it }
            }
        }
    }

    suspend fun saveSecret(name: String, plaintext: String) = withContext(Dispatchers.IO) {
        val trimmed = plaintext.trim()
        if (trimmed.isEmpty()) {
            clearSecret(name)
            return@withContext
        }
        val aead = getAead()
        val encrypted = aead.encrypt(trimmed.toByteArray(Charsets.UTF_8), name.toByteArray())
        val encoded = Base64.encodeToString(encrypted, Base64.NO_WRAP)
        context.secretDataStore.edit { prefs ->
            prefs[stringPreferencesKey(name)] = encoded
        }
    }

    suspend fun clearSecret(name: String) = withContext(Dispatchers.IO) {
        context.secretDataStore.edit { prefs ->
            prefs.remove(stringPreferencesKey(name))
        }
    }

    suspend fun getSecret(name: String): String? = withContext(Dispatchers.IO) {
        val encoded = context.secretDataStore.data
            .map { it[stringPreferencesKey(name)] }
            .first() ?: return@withContext null
        runCatching {
            val aead = getAead()
            val bytes = Base64.decode(encoded, Base64.NO_WRAP)
            String(aead.decrypt(bytes, name.toByteArray()), Charsets.UTF_8)
                .trim()
                .takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    suspend fun hasSecret(name: String): Boolean = !getSecret(name).isNullOrBlank()

    companion object {
        const val KEY_GEMINI = "gemini_api_key"
        const val KEY_OPENAI = "openai_api_key"
    }
}
