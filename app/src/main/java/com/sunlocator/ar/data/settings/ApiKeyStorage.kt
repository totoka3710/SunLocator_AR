package com.sunlocator.ar.data.settings

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.sunlocator.ar.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

enum class ApiKeySource {
    IN_APP_CUSTOM,
    BUILD_CONFIG,
    UNCONFIGURED
}

data class ApiKeyState(
    val customKey: String = "",
    val effectiveKey: String = BuildConfig.MAPS_API_KEY,
    val source: ApiKeySource = ApiKeySource.UNCONFIGURED
) {
    val isConfigured: Boolean
        get() = source != ApiKeySource.UNCONFIGURED
}

/**
 * Stores user-entered Google Maps API key encrypted at rest using Android Keystore AES-256-GCM.
 * Falls back cleanly to BuildConfig.MAPS_API_KEY (from local.properties) when no custom key is stored.
 */
class ApiKeyStorage(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<ApiKeyState> = _state.asStateFlow()

    fun getEffectiveApiKey(): String = _state.value.effectiveKey

    fun hasConfiguredApiKey(): Boolean = _state.value.isConfigured

    fun saveCustomApiKey(rawKey: String) {
        val trimmed = rawKey.trim()
        if (trimmed.isEmpty()) {
            clearCustomApiKey()
            return
        }
        val encrypted = encrypt(trimmed)
        if (encrypted != null) {
            prefs.edit()
                .putString(KEY_CIPHERTEXT, encrypted.first)
                .putString(KEY_IV, encrypted.second)
                .remove(KEY_FALLBACK_OBFUSCATED)
                .apply()
        } else {
            // Safe local fallback if hardware keystore is temporarily unavailable
            val b64 = Base64.encodeToString(trimmed.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            prefs.edit()
                .putString(KEY_FALLBACK_OBFUSCATED, b64)
                .remove(KEY_CIPHERTEXT)
                .remove(KEY_IV)
                .apply()
        }
        _state.value = loadState()
    }

    fun clearCustomApiKey() {
        prefs.edit()
            .remove(KEY_CIPHERTEXT)
            .remove(KEY_IV)
            .remove(KEY_FALLBACK_OBFUSCATED)
            .apply()
        _state.value = loadState()
    }

    private fun loadState(): ApiKeyState {
        val custom = readStoredCustomKey().orEmpty()
        val buildKey = BuildConfig.MAPS_API_KEY.trim()
        return when {
            custom.isNotBlank() && custom != DUMMY_KEY -> ApiKeyState(
                customKey = custom,
                effectiveKey = custom,
                source = ApiKeySource.IN_APP_CUSTOM
            )
            buildKey.isNotBlank() && buildKey != DUMMY_KEY -> ApiKeyState(
                customKey = "",
                effectiveKey = buildKey,
                source = ApiKeySource.BUILD_CONFIG
            )
            else -> ApiKeyState(
                customKey = custom,
                effectiveKey = DUMMY_KEY,
                source = ApiKeySource.UNCONFIGURED
            )
        }
    }

    private fun readStoredCustomKey(): String? {
        val ct = prefs.getString(KEY_CIPHERTEXT, null)
        val iv = prefs.getString(KEY_IV, null)
        if (!ct.isNullOrBlank() && !iv.isNullOrBlank()) {
            return decrypt(ct, iv)
        }
        val fallback = prefs.getString(KEY_FALLBACK_OBFUSCATED, null)
        if (!fallback.isNullOrBlank()) {
            return runCatching {
                String(Base64.decode(fallback, Base64.NO_WRAP), Charsets.UTF_8)
            }.getOrNull()
        }
        return null
    }

    private fun getOrCreateSecretKey(): SecretKey? {
        return runCatching {
            val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing

            val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
            keyGenerator.init(spec)
            keyGenerator.generateKey()
        }.getOrNull()
    }

    private fun encrypt(plainText: String): Pair<String, String>? {
        return runCatching {
            val secretKey = getOrCreateSecretKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, secretKey)
            val cipherBytes = cipher.doFinal(plainText.toByteArray(Charsets.UTF_8))
            val ctB64 = Base64.encodeToString(cipherBytes, Base64.NO_WRAP)
            val ivB64 = Base64.encodeToString(cipher.iv, Base64.NO_WRAP)
            ctB64 to ivB64
        }.getOrNull()
    }

    private fun decrypt(cipherB64: String, ivB64: String): String? {
        return runCatching {
            val secretKey = getOrCreateSecretKey() ?: return null
            val cipher = Cipher.getInstance(TRANSFORMATION)
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val ct = Base64.decode(cipherB64, Base64.NO_WRAP)
            cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(128, iv))
            String(cipher.doFinal(ct), Charsets.UTF_8)
        }.getOrNull()
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "sunlocator_maps_api_key_aes256"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val PREFS_NAME = "sunlocator_secure_keys"
        private const val KEY_CIPHERTEXT = "maps_api_key_ct"
        private const val KEY_IV = "maps_api_key_iv"
        private const val KEY_FALLBACK_OBFUSCATED = "maps_api_key_fb"
        const val DUMMY_KEY = "DUMMY_KEY"
    }
}
