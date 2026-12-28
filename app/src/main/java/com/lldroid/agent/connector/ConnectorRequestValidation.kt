package com.lldroid.agent.connector

import org.json.JSONObject

/**
 * Явная проверка параметров LACP-запросов по `lacp-0.1.methods.json`:
 * обязательность полей, типы и диапазоны значений. Ошибки — INVALID_PARAMS.
 */
object ConnectorRequestValidation {
    fun rejectUnknown(params: JSONObject, allowed: Set<String>) {
        val keys = params.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            if (key !in allowed) {
                throw invalid("Unknown parameter: $key")
            }
        }
    }

    fun requireString(
        params: JSONObject,
        name: String,
        minLength: Int = 1,
        maxLength: Int = 4096,
    ): String {
        if (!params.has(name) || params.isNull(name)) {
            throw invalid("'$name' is required")
        }
        val value = params.opt(name) as? String
            ?: throw invalid("'$name' must be a string")
        if (value.length < minLength) {
            throw invalid("'$name' must be at least $minLength characters")
        }
        if (value.length > maxLength) {
            throw invalid("'$name' must be at most $maxLength characters")
        }
        return value
    }

    fun optionalString(
        params: JSONObject,
        name: String,
        maxLength: Int = 4096,
    ): String? {
        if (!params.has(name)) return null
        if (params.isNull(name)) throw invalid("'$name' must be a string")
        val value = params.opt(name) as? String
            ?: throw invalid("'$name' must be a string")
        if (value.length > maxLength) {
            throw invalid("'$name' must be at most $maxLength characters")
        }
        return value
    }

    fun requireInt(
        params: JSONObject,
        name: String,
        minimum: Int? = null,
        maximum: Int? = null,
    ): Int {
        val value = integral(params, name, required = true)
        if (minimum != null && value < minimum) {
            throw invalid("'$name' must be >= $minimum")
        }
        if (maximum != null && value > maximum) {
            throw invalid("'$name' must be <= $maximum")
        }
        if (value < Int.MIN_VALUE || value > Int.MAX_VALUE) {
            throw invalid("'$name' is out of range")
        }
        return value.toInt()
    }

    fun optionalInt(
        params: JSONObject,
        name: String,
        default: Int,
        minimum: Int? = null,
        maximum: Int? = null,
    ): Int {
        if (!params.has(name)) return default
        return requireInt(params, name, minimum, maximum)
    }

    fun requireLong(
        params: JSONObject,
        name: String,
        minimum: Long? = null,
        maximum: Long? = null,
    ): Long {
        val value = integral(params, name, required = true)
        if (minimum != null && value < minimum) {
            throw invalid("'$name' must be >= $minimum")
        }
        if (maximum != null && value > maximum) {
            throw invalid("'$name' must be <= $maximum")
        }
        return value
    }

    fun optionalBoolean(
        params: JSONObject,
        name: String,
        default: Boolean,
    ): Boolean {
        if (!params.has(name)) return default
        val value = params.opt(name)
        if (value !is Boolean) {
            throw invalid("'$name' must be a boolean")
        }
        return value
    }

    private fun integral(params: JSONObject, name: String, required: Boolean): Long {
        if (!params.has(name) || params.isNull(name)) {
            if (required) throw invalid("'$name' is required")
            throw invalid("'$name' must be an integer")
        }
        val raw = params.opt(name)
        val value = when (raw) {
            is Int -> raw.toLong()
            is Long -> raw
            is Short -> raw.toLong()
            is Byte -> raw.toLong()
            is Double -> {
                if (!raw.isFinite() || raw != Math.rint(raw) ||
                    raw < Long.MIN_VALUE.toDouble() || raw > Long.MAX_VALUE.toDouble()
                ) {
                    throw invalid("'$name' must be an integer")
                }
                raw.toLong()
            }
            is Float -> {
                val d = raw.toDouble()
                if (!raw.isFinite() || d != Math.rint(d) ||
                    d < Long.MIN_VALUE.toDouble() || d > Long.MAX_VALUE.toDouble()
                ) {
                    throw invalid("'$name' must be an integer")
                }
                d.toLong()
            }
            else -> throw invalid("'$name' must be an integer")
        }
        return value
    }

    private fun invalid(message: String): ConnectorException =
        ConnectorException(ConnectorErrors.INVALID_PARAMS, message)
}
