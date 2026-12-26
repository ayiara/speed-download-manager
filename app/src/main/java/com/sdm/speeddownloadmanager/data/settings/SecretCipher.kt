package com.sdm.speeddownloadmanager.data.settings

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.sdm.speeddownloadmanager.util.AppLog
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Encrypts and decrypts sensitive settings values (such as proxy passwords) at rest using
 * an Android Keystore hardware-backed AES-256-GCM key.
 *
 * - Ciphertext format: `"enc:v1:<base64(iv)>:<base64(ciphertext+tag)>"`.
 * - Legacy unencrypted values stored prior to encryption are returned transparently on [decrypt]
 *   so existing user configurations keep working seamlessly without data loss.
 * - On pure JVM / Robolectric environments where `AndroidKeyStore` is unavailable, [encrypt]
 *   degrades gracefully without crashing tests.
 */
object SecretCipher {

    private const val TAG = "SDM_SECRET_CIPHER"
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "sdm_settings_aes_gcm_v1"
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val GCM_TAG_BITS = 128
    internal const val ENCRYPTED_PREFIX = "enc:v1:"

    private val keyLock = Any()

    fun encrypt(plaintext: String, secretKeyProvider: () -> SecretKey? = ::getOrCreateKeystoreKey): String {
        if (plaintext.isEmpty()) return ""
        if (plaintext.startsWith(ENCRYPTED_PREFIX)) return plaintext
        val key = secretKeyProvider() ?: return plaintext
        return runCatching {
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.getEncoder().encodeToString(iv)
            val dataB64 = Base64.getEncoder().encodeToString(encrypted)
            "$ENCRYPTED_PREFIX$ivB64:$dataB64"
        }.onFailure { err ->
            runCatching { AppLog.w(TAG, "Gagal mengenkripsi rahasia pengaturan", err) }
        }.getOrDefault(plaintext)
    }

    fun decrypt(storedValue: String, secretKeyProvider: () -> SecretKey? = ::getOrCreateKeystoreKey): String {
        if (storedValue.isEmpty()) return ""
        if (!storedValue.startsWith(ENCRYPTED_PREFIX)) {
            // Transparent backward compatibility with legacy plaintext entries
            return storedValue
        }
        val payload = storedValue.removePrefix(ENCRYPTED_PREFIX)
        val sep = payload.indexOf(':')
        if (sep <= 0 || sep >= payload.length - 1) return ""
        val key = secretKeyProvider() ?: return ""
        return runCatching {
            val iv = Base64.getDecoder().decode(payload.substring(0, sep))
            val ciphertext = Base64.getDecoder().decode(payload.substring(sep + 1))
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        }.onFailure { err ->
            runCatching { AppLog.w(TAG, "Gagal mendekripsi rahasia pengaturan; mengembalikan string kosong", err) }
        }.getOrDefault("")
    }

    private fun getOrCreateKeystoreKey(): SecretKey? = synchronized(keyLock) {
        runCatching {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
            val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
            if (existing != null) return@runCatching existing

            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE
            )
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
}
