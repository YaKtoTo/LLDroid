package com.lldroid.agent.connector

import org.json.JSONObject

/** Константы и ошибки протокола LACP 0.1. */
object ConnectorProtocol {
    const val VERSION = "0.1"
    const val MAX_FRAME_BYTES = 4 * 1024 * 1024

    /**
     * Симметричный лимит кадра: анонсируется хосту как `limits.maxFrameBytes`
     * и принимается на входящих фреймах. Раньше анонсировался 1 МиБ, а
     * исходящие снапшоты могли быть до 4 МиБ — хост отрезал валидные ответы.
     * OkHttp 4.12 всё равно аллоцирует фрейм до этой проверки — остаточный
     * риск, см. TODO (переход на стек с maxFrameSize).
     */
    const val MAX_INCOMING_FRAME_BYTES = MAX_FRAME_BYTES
    const val MAX_SCREENSHOT_BYTES = 8 * 1024 * 1024
    const val MAX_INLINE_SCREENSHOT_BYTES = 1 * 1024 * 1024
    const val MAX_ARTIFACT_CHUNK = 1024 * 1024
    const val REQUEST_TIMEOUT_MS = 60_000
}

class ConnectorException(
    val code: String,
    override val message: String,
    val retryable: Boolean = false,
    val details: JSONObject? = null,
) : Exception(message)

object ConnectorErrors {
    const val UNAUTHORIZED = "UNAUTHORIZED"
    const val FORBIDDEN = "FORBIDDEN"
    const val CAPABILITY_DISABLED = "CAPABILITY_DISABLED"
    const val ACCESSIBILITY_UNAVAILABLE = "ACCESSIBILITY_UNAVAILABLE"
    const val DEVICE_LOCKED = "DEVICE_LOCKED"
    const val BUSY = "BUSY"
    const val SNAPSHOT_STALE = "SNAPSHOT_STALE"
    const val INVALID_COORDINATES = "INVALID_COORDINATES"
    const val TIMEOUT = "TIMEOUT"
    const val CANCELLED = "CANCELLED"
    const val RATE_LIMITED = "RATE_LIMITED"
    const val ARTIFACT_TOO_LARGE = "ARTIFACT_TOO_LARGE"
    const val UNSUPPORTED = "UNSUPPORTED"
    const val INTERNAL = "INTERNAL"
    const val INVALID_PARAMS = "INVALID_PARAMS"
    const val METHOD_NOT_FOUND = "METHOD_NOT_FOUND"
    const val PARSE_ERROR = "PARSE_ERROR"
    const val INVALID_REQUEST = "INVALID_REQUEST"

    private fun numericCode(code: String): Int = when (code) {
        UNAUTHORIZED -> -32001
        FORBIDDEN -> -32002
        CAPABILITY_DISABLED -> -32003
        ACCESSIBILITY_UNAVAILABLE -> -32004
        DEVICE_LOCKED -> -32005
        BUSY -> -32006
        SNAPSHOT_STALE -> -32007
        INVALID_COORDINATES -> -32008
        TIMEOUT -> -32009
        CANCELLED -> -32010
        RATE_LIMITED -> -32011
        ARTIFACT_TOO_LARGE -> -32012
        UNSUPPORTED -> -32013
        INVALID_PARAMS -> -32602
        METHOD_NOT_FOUND -> -32601
        PARSE_ERROR -> -32700
        INVALID_REQUEST -> -32600
        else -> -32603
    }

    fun toJson(id: Any?, e: ConnectorException): JSONObject {
        val data = JSONObject().apply {
            put("code", e.code)
            put("retryable", e.retryable)
            e.details?.let { put("details", it) }
        }
        val error = JSONObject().apply {
            put("code", numericCode(e.code))
            put("message", e.message)
            put("data", data)
        }
        return JSONObject().apply {
            put("jsonrpc", "2.0")
            if (id != null) put("id", id) else put("id", JSONObject.NULL)
            put("error", error)
        }
    }

    fun internal(id: Any?, message: String): JSONObject =
        toJson(id, ConnectorException(INTERNAL, message))

    fun result(id: Any?, result: JSONObject): JSONObject = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id ?: JSONObject.NULL)
        put("result", result)
    }

    fun notification(method: String, params: JSONObject): JSONObject = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("method", method)
        put("params", params)
    }
}
