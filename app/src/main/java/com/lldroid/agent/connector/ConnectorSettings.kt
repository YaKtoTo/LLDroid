package com.lldroid.agent.connector

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import android.util.Log
import java.security.KeyStore
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * Настройки коннектора. Device token хранится не в открытом виде, а в
 * Android Keystore (AES/GCM), в prefs лежит только зашифрованный конверт.
 */
object ConnectorSettings {
    private const val PREFS = "lldroid_connector"
    private const val KEY_URL = "host_url"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_ALLOW_INPUT = "allow_input"
    private const val KEY_ALLOW_SHELL = "allow_shell"
    private const val KEY_ALLOW_WHILE_LOCKED = "allow_while_locked"
    private const val KEY_INPUT_BLOCKED = "input_blocked_packages"
    private const val KEY_TOKEN = "device_token_enc"
    private const val KEY_TOKEN_VERSION = "token_version"
    private const val KEY_TOKEN_EXPIRES = "token_expires_at"
    private const val KEY_TOKEN_SCOPES = "token_scopes"
    private const val KEY_PAIRING = "pairing_code"
    private const val KEY_PAIRING_ENC = "pairing_code_enc"
    private const val KEY_PAIRING_UNTIL = "pairing_until"
    private const val KEY_DEVICE_ID = "device_id"
    private const val KEY_DEVICE_NAME = "device_name"
    private const val KEYSTORE_ALIAS = "lldroid_connector_token_v1"
    private const val PAIRING_TTL_MS = 5 * 60 * 1000L

    private lateinit var prefs: SharedPreferences
    private val random = SecureRandom()

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (!prefs.contains(KEY_DEVICE_ID)) {
                prefs.edit().putString(KEY_DEVICE_ID, UUID.randomUUID().toString()).apply()
            }
        }
    }

    val isInitialized: Boolean get() = ::prefs.isInitialized

    var hostUrl: String
        get() = prefs.getString(KEY_URL, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_URL, value.trim()).apply()
        }

    var enabled: Boolean
        get() = prefs.getBoolean(KEY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ENABLED, value).apply()
        }

    var allowInput: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_INPUT, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ALLOW_INPUT, value).apply()
        }

    var allowShell: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_SHELL, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ALLOW_SHELL, value).apply()
        }

    /** Разрешить чтение/shell при заблокированном экране. По умолчанию выключено. */
    var allowWhileLocked: Boolean
        get() = prefs.getBoolean(KEY_ALLOW_WHILE_LOCKED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_ALLOW_WHILE_LOCKED, value).apply()
        }

    /** Пакеты, которым запрещены input-действия. Пустой set — разрешены все. */
    var inputBlockedPackages: Set<String>
        get() = prefs.getStringSet(KEY_INPUT_BLOCKED, ConnectorInputPolicy.DEFAULT_BLOCKED)
            ?.toSet()
            ?: ConnectorInputPolicy.DEFAULT_BLOCKED
        set(value) {
            prefs.edit().putStringSet(KEY_INPUT_BLOCKED, value).apply()
        }

    val deviceId: String
        get() = prefs.getString(KEY_DEVICE_ID, "") ?: ""

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, "").orEmpty().ifBlank {
            listOf(Build.MANUFACTURER, Build.MODEL)
                .filter { it.isNotBlank() }
                .joinToString(" ")
        }
        set(value) {
            prefs.edit().putString(KEY_DEVICE_NAME, value.trim()).apply()
        }

    /** Одноразовый код для сопряжения; живёт 5 минут и хранится зашифрованным. */
    fun generatePairingCode(): String {
        val code = (100000 + random.nextInt(900000)).toString()
        prefs.edit()
            .putString(KEY_PAIRING_ENC, encrypt(code))
            .remove(KEY_PAIRING)
            .putLong(KEY_PAIRING_UNTIL, System.currentTimeMillis() + PAIRING_TTL_MS)
            .apply()
        return code
    }

    fun currentPairingCode(): String {
        val legacy = prefs.getString(KEY_PAIRING, "") ?: ""
        if (legacy.isNotBlank()) {
            prefs.edit()
                .putString(KEY_PAIRING_ENC, encrypt(legacy))
                .remove(KEY_PAIRING)
                .putLong(KEY_PAIRING_UNTIL, System.currentTimeMillis() + PAIRING_TTL_MS)
                .apply()
        }
        val envelope = prefs.getString(KEY_PAIRING_ENC, "") ?: ""
        if (envelope.isBlank()) return ""
        val until = prefs.getLong(KEY_PAIRING_UNTIL, 0L)
        if (until <= System.currentTimeMillis()) {
            clearPairingCode()
            return ""
        }
        return try {
            decrypt(envelope)
        } catch (e: Exception) {
            Log.w("LLDroid", "connector pairing code decrypt failed: ${e.message}")
            clearPairingCode()
            ""
        }
    }

    fun clearPairingCode() {
        prefs.edit()
            .remove(KEY_PAIRING)
            .remove(KEY_PAIRING_ENC)
            .remove(KEY_PAIRING_UNTIL)
            .apply()
    }

    val hasToken: Boolean get() = token.isNotBlank()

    /** Растёт при выпуске и отзыве токена: активная сессия сразу видит отзыв. */
    val tokenVersion: Int get() = prefs.getInt(KEY_TOKEN_VERSION, 0)

    /** ISO-8601 срок действия host-issued токена; enforcement — на хосте. */
    var tokenExpiresAt: String
        get() = prefs.getString(KEY_TOKEN_EXPIRES, "") ?: ""
        set(value) {
            prefs.edit().putString(KEY_TOKEN_EXPIRES, value.trim()).apply()
        }

    /** Скоупы host-issued токена: read/input/shell. Пусто — обратная совместимость. */
    var tokenScopes: Set<String>
        get() = prefs.getStringSet(KEY_TOKEN_SCOPES, emptySet())?.toSet() ?: emptySet()
        set(value) {
            prefs.edit().putStringSet(KEY_TOKEN_SCOPES, value).apply()
        }

    /** Атомарно сохранить host-issued токен и его метаданные. */
    fun storeToken(token: String, expiresAt: String, scopes: Set<String>) {
        if (token.isBlank()) {
            prefs.edit()
                .remove(KEY_TOKEN)
                .remove(KEY_TOKEN_EXPIRES)
                .remove(KEY_TOKEN_SCOPES)
                .putInt(KEY_TOKEN_VERSION, tokenVersion + 1)
                .apply()
            return
        }
        prefs.edit()
            .putString(KEY_TOKEN, encrypt(token))
            .putString(KEY_TOKEN_EXPIRES, expiresAt.trim())
            .putStringSet(KEY_TOKEN_SCOPES, scopes)
            .putInt(KEY_TOKEN_VERSION, tokenVersion + 1)
            .apply()
    }

    fun updateTokenMeta(expiresAt: String, scopes: Set<String>) {
        prefs.edit()
            .putString(KEY_TOKEN_EXPIRES, expiresAt.trim())
            .putStringSet(KEY_TOKEN_SCOPES, scopes)
            .apply()
    }

    var token: String
        get() {
            val envelope = prefs.getString(KEY_TOKEN, "") ?: ""
            if (envelope.isBlank()) return ""
            return try {
                decrypt(envelope)
            } catch (e: Exception) {
                Log.w("LLDroid", "connector token decrypt failed: ${e.message}")
                ""
            }
        }
        set(value) {
            val nextVersion = tokenVersion + 1
            if (value.isBlank()) {
                prefs.edit()
                    .remove(KEY_TOKEN)
                    .putInt(KEY_TOKEN_VERSION, nextVersion)
                    .apply()
            } else {
                prefs.edit()
                    .putString(KEY_TOKEN, encrypt(value))
                    .putInt(KEY_TOKEN_VERSION, nextVersion)
                    .apply()
            }
        }

    fun revoke() {
        clearPairingCode()
        ConnectorApprovals.cancelAll()
        prefs.edit()
            .remove(KEY_TOKEN)
            .remove(KEY_TOKEN_EXPIRES)
            .remove(KEY_TOKEN_SCOPES)
            .putInt(KEY_TOKEN_VERSION, tokenVersion + 1)
            .putBoolean(KEY_ENABLED, false)
            .apply()
    }

    private fun encrypt(value: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        val iv = cipher.iv
        val envelope = ByteArray(iv.size + encrypted.size)
        System.arraycopy(iv, 0, envelope, 0, iv.size)
        System.arraycopy(encrypted, 0, envelope, iv.size, encrypted.size)
        return Base64.encodeToString(envelope, Base64.NO_WRAP)
    }

    private fun decrypt(envelope: String): String {
        val bytes = Base64.decode(envelope, Base64.NO_WRAP)
        if (bytes.size < 13) return ""
        val iv = bytes.copyOfRange(0, 12)
        val payload = bytes.copyOfRange(12, bytes.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), javax.crypto.spec.GCMParameterSpec(128, iv))
        return cipher.doFinal(payload).toString(Charsets.UTF_8)
    }

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getEntry(KEYSTORE_ALIAS, null) as? KeyStore.SecretKeyEntry)
            ?.secretKey
            ?.let { return it }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            "AndroidKeyStore",
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEYSTORE_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true)
                .build(),
        )
        return generator.generateKey()
    }
}
