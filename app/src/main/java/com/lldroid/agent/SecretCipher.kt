package com.lldroid.agent

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Шифрование секретов (API-ключей провайдеров и веб-поиска) ключом из
 * Android Keystore (AES/GCM/NoPadding, случайный IV на каждое значение).
 * В SharedPreferences пишется только `enc1:<base64(iv|ciphertext|tag)>`.
 * Keystore-ключ не экспортируется и не попадает в резервные копии (allowBackup=false).
 */
object SecretCipher {
    private const val TAG = "LLDroid"
    private const val PREFIX = "enc1:"
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "lldroid_settings_secrets_v1"
    private const val GCM_TAG_BITS = 128
    private const val IV_SIZE = 12
    private const val AAD = "lldroid-settings-v1"

    fun isEncrypted(stored: String?): Boolean =
        stored != null && stored.startsWith(PREFIX)

    /** Зашифровать строку; пустая строка остаётся пустой. */
    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
        val encrypted = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        val envelope = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, envelope, 0, iv.size)
        System.arraycopy(encrypted, 0, envelope, iv.size, encrypted.size)
        return PREFIX + Base64.encodeToString(envelope, Base64.NO_WRAP)
    }

    /** Расшифровать `enc1:...`; при ошибке вернуть null (ключ невалиден/повреждён). */
    fun decrypt(stored: String): String? {
        if (!isEncrypted(stored)) return null
        val bytes: ByteArray? = try {
            Base64.decode(stored.removePrefix(PREFIX), Base64.NO_WRAP)
        } catch (_: Exception) {
            return null
        }
        if (bytes == null || bytes.size < IV_SIZE + 16) return null
        return try {
            val iv = bytes.copyOfRange(0, IV_SIZE)
            val payload = bytes.copyOfRange(IV_SIZE, bytes.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(GCM_TAG_BITS, iv))
            cipher.updateAAD(AAD.toByteArray(Charsets.UTF_8))
            cipher.doFinal(payload).toString(Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "secret decrypt failed: ${e.javaClass.simpleName}")
            null
        }
    }

    /** `enc1:` есть, но расшифровать не удалось (повреждён/другой Keystore-ключ). */
    fun isCorrupted(stored: String?): Boolean =
        stored != null && isEncrypted(stored) && decrypt(stored) == null

    /** Прочитать значение из prefs: расшифровать enc1 или вернуть legacy-плейнтекст. */
    fun readSecret(stored: String): String = when {
        stored.isEmpty() -> ""
        isEncrypted(stored) -> decrypt(stored) ?: ""
        else -> stored
    }

    /** Зашифровать для записи в prefs; при сбое Keystore — fallback на плейнтекст. */
    fun storeSecret(plain: String): String {
        if (plain.isEmpty()) return ""
        return try {
            encrypt(plain)
        } catch (e: Exception) {
            Log.w(TAG, "secret encrypt failed: ${e.message}")
            plain
        }
    }

    @Synchronized
    private fun key(): SecretKey {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (store.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.secretKey
            ?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            KEYSTORE,
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .setKeySize(256)
                .build(),
        )
        return generator.generateKey()
    }
}
