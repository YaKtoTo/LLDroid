package com.lldroid.agent.connector

import org.json.JSONArray
import org.json.JSONObject

/** Чистые helpers для нового handshake: без Android-зависимостей. */
object ConnectorAuthPayload {
    /** Старый host-initiated hello с секретом в параметрах больше не принимается. */
    fun isLegacyHello(params: JSONObject): Boolean =
        params.has("deviceToken") || params.has("pairingCode")

    fun buildAuth(pairingCode: String, deviceToken: String): JSONObject = JSONObject().apply {
        if (pairingCode.isNotBlank()) put("pairingCode", pairingCode)
        if (deviceToken.isNotBlank()) put("deviceToken", deviceToken)
    }

    fun initialTokenRequired(
        wasAuthorized: Boolean,
        hadToken: Boolean,
        token: String,
    ): Boolean = !wasAuthorized && !hadToken && token.isBlank()

    fun hasScope(scopes: Set<String>, scope: String): Boolean = scope in scopes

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
