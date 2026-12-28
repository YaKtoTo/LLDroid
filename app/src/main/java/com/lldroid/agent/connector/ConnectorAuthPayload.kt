package com.lldroid.agent.connector

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant

/** Чистые helpers для нового handshake: без Android-зависимостей. */
object ConnectorAuthPayload {
    /** Старый host-initiated hello с секретом в параметрах больше не принимается. */
    fun isLegacyHello(params: JSONObject): Boolean =
        params.has("deviceToken") || params.has("pairingCode")

    fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun hmacSha256Hex(key: String, message: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        mac.init(javax.crypto.spec.SecretKeySpec(key.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    fun helloMessage(nonce: String, deviceId: String): String =
        "lacp-hello:$nonce:$deviceId"

    fun authenticatedMessage(
        nonce: String,
        deviceId: String,
        expiresAt: String,
        scopes: Collection<String>,
    ): String = "lacp-authenticated:$nonce:$deviceId:$expiresAt:" +
        scopes.sorted().joinToString(",")

    /**
     * Доказательства знания секретов для connector.hello. Сами pairing code и
     * device token по сети не передаются: только HMAC от nonce/deviceId.
     * Ключ для токена — sha256(token), тот же хеш хранит хост.
     */
    fun buildAuth(
        pairingCode: String,
        deviceToken: String,
        nonce: String,
        deviceId: String,
    ): JSONObject = JSONObject().apply {
        val message = helloMessage(nonce, deviceId)
        if (pairingCode.isNotBlank()) {
            put("pairingCodeProof", hmacSha256Hex(pairingCode, message))
        }
        if (deviceToken.isNotBlank()) {
            put("deviceTokenProof", hmacSha256Hex(sha256Hex(deviceToken), message))
        }
    }

    fun hostProof(secretKey: String, nonce: String, deviceId: String,
                  expiresAt: String, scopes: Collection<String>): String =
        hmacSha256Hex(secretKey, authenticatedMessage(nonce, deviceId, expiresAt, scopes))

    fun initialTokenRequired(
        wasAuthorized: Boolean,
        hadToken: Boolean,
        token: String,
    ): Boolean = !wasAuthorized && !hadToken && token.isBlank()

    fun hasScope(scopes: Set<String>, scope: String): Boolean = scope in scopes

    /** Пустая строка — срок не задан (legacy); невалидный — считаем истёкшим. */
    fun isExpired(expiresAt: String, now: Instant = Instant.now()): Boolean {
        if (expiresAt.isBlank()) return false
        return try {
            !Instant.parse(expiresAt).isAfter(now)
        } catch (_: Exception) {
            true
        }
    }

    /** Ключ grant'а привязан к точной команде/пакету, не ко всему методу. */
    fun grantKey(method: String, value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return method + ":" + digest.joinToString("") { "%02x".format(it) }
    }

    fun parseScopes(scopes: JSONArray?): Set<String> {
        if (scopes == null) return emptySet()
        val result = linkedSetOf<String>()
        for (index in 0 until scopes.length()) {
            val value = scopes.optString(index, "").trim()
            if (value.isNotEmpty()) result += value
        }
        return result
    }
}
