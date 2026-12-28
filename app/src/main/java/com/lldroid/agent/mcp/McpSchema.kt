package com.lldroid.agent.mcp

import org.json.JSONArray
import org.json.JSONObject

/**
 * Строгий валидатор подмножества JSON Schema, которое используется в
 * `inputSchema` MCP-инструментов: object/string/integer/number/boolean/array,
 * required, additionalProperties=false, enum, pattern, min/max, minLength/maxLength.
 */
object McpSchemaValidator {
    data class Violation(
        val path: String,
        val reason: String,
        val hint: String = "Check the tool inputSchema and fix the argument.",
    )

    fun validate(schema: JSONObject, value: Any?): Violation? {
        val result = ArrayList<String>()
        validateValue(schema, value, "arguments", result)
        if (result.isEmpty()) return null
        val reason = result.first()
        return Violation(path = pathOf(reason), reason = reason)
    }

    private fun pathOf(reason: String): String {
        val after = reason.substringAfter("'", "").substringBefore("'", "")
        return after
    }

    private fun validateValue(schema: JSONObject, value: Any?, path: String, errors: MutableList<String>) {
        if (errors.isNotEmpty()) return
        val type = schema.optString("type", "")
        if (value == null || value == JSONObject.NULL) {
            errors += "parameter '$path' must not be null (expected $type)"
            return
        }
        when (type) {
            "object" -> validateObject(schema, value, path, errors)
            "string" -> validateString(schema, value, path, errors)
            "integer" -> validateInteger(schema, value, path, errors)
            "number" -> validateNumber(schema, value, path, errors)
            "boolean" -> {
                if (value !is Boolean) {
                    errors += "parameter '$path' must be a boolean"
                    return
                }
                validateEnum(schema, value, path, errors)
            }
            "array" -> validateArray(schema, value, path, errors)
            "" -> validateEnum(schema, value, path, errors)
            else -> errors += "unsupported schema type '$type' for parameter '$path'"
        }
    }

    private fun validateObject(
        schema: JSONObject,
        value: Any?,
        path: String,
        errors: MutableList<String>,
    ) {
        if (value !is JSONObject) {
            errors += "parameter '$path' must be an object"
            return
        }
        val properties = schema.optJSONObject("properties") ?: JSONObject()
        val required = schema.optJSONArray("required") ?: JSONArray()
        for (i in 0 until required.length()) {
            val key = required.optString(i, "")
            if (key.isBlank()) continue
            if (!value.has(key) || value.opt(key) == null || value.opt(key) == JSONObject.NULL) {
                errors += "missing required parameter '$path.$key'"
                return
            }
        }
        if (schema.has("additionalProperties") &&
            schema.opt("additionalProperties") == false
        ) {
            val keys = value.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                if (!properties.has(key)) {
                    val display = if (path == "arguments") key else "$path.$key"
                    errors += "unknown parameter '$display'"
                    return
                }
            }
        }
        val keys = value.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val propertySchema = properties.optJSONObject(key) ?: continue
            val childPath = if (path == "arguments") key else "$path.$key"
            validateValue(propertySchema, value.opt(key), childPath, errors)
            if (errors.isNotEmpty()) return
        }
    }

    private fun validateString(
        schema: JSONObject,
        value: Any?,
        path: String,
        errors: MutableList<String>,
    ) {
        if (value !is String) {
            errors += "parameter '$path' must be a string"
            return
        }
        val minLength = schema.optInt("minLength", -1)
        if (minLength >= 0 && value.length < minLength) {
            errors += "parameter '$path' must be at least $minLength characters"
            return
        }
        val maxLength = schema.optInt("maxLength", -1)
        if (maxLength >= 0 && value.length > maxLength) {
            errors += "parameter '$path' must be at most $maxLength characters"
            return
        }
        val pattern = schema.optString("pattern", "")
        if (pattern.isNotBlank() && !Regex(pattern).containsMatchIn(value)) {
            errors += "parameter '$path' does not match the required pattern"
            return
        }
        validateEnum(schema, value, path, errors)
    }

    private fun validateEnum(
        schema: JSONObject,
        value: Any?,
        path: String,
        errors: MutableList<String>,
    ) {
        val allowed = schema.optJSONArray("enum") ?: return
        var matched = false
        for (i in 0 until allowed.length()) {
            if (allowed.opt(i) == value) {
                matched = true
                break
            }
        }
        if (!matched) {
            val options = (0 until allowed.length()).joinToString(", ") { allowed.optString(it) }
            errors += "parameter '$path' must be one of: $options"
        }
    }

    private fun isIntegerValue(value: Any?): Boolean = when (value) {
        is Int, is Long, is Short, is Byte -> true
        // JSON-клиенты (JS/Python) иногда присылают целые как Double (1.0).
        is Double -> value.isFinite() &&
            value == Math.rint(value) &&
            value >= Long.MIN_VALUE.toDouble() &&
            value <= Long.MAX_VALUE.toDouble()
        is Float -> value.isFinite() &&
            value.toDouble() == Math.rint(value.toDouble()) &&
            value >= Long.MIN_VALUE.toFloat() &&
            value <= Long.MAX_VALUE.toFloat()
        else -> false
    }

    private fun validateInteger(
        schema: JSONObject,
        value: Any?,
        path: String,
        errors: MutableList<String>,
    ) {
        if (!isIntegerValue(value)) {
            errors += "parameter '$path' must be an integer"
            return
        }
        val number = (value as Number).toLong()
        if (schema.has("minimum")) {
            val minimum = schema.optLong("minimum")
            if (number < minimum) {
                errors += "parameter '$path' must be >= $minimum"
                return
            }
        }
        if (schema.has("maximum")) {
            val maximum = schema.optLong("maximum")
            if (number > maximum) {
                errors += "parameter '$path' must be <= $maximum"
                return
            }
        }
        validateEnum(schema, value, path, errors)
    }

    private fun validateNumber(
        schema: JSONObject,
        value: Any?,
        path: String,
        errors: MutableList<String>,
    ) {
        if (value !is Number) {
            errors += "parameter '$path' must be a number"
            return
        }
        val number = value.toDouble()
        if (schema.has("minimum") && number < schema.optDouble("minimum")) {
            errors += "parameter '$path' must be >= ${schema.optDouble("minimum")}"
            return
        }
        if (schema.has("maximum") && number > schema.optDouble("maximum")) {
            errors += "parameter '$path' must be <= ${schema.optDouble("maximum")}"
            return
        }
        validateEnum(schema, value, path, errors)
    }

    private fun validateArray(
        schema: JSONObject,
        value: Any?,
        path: String,
        errors: MutableList<String>,
    ) {
        if (value !is JSONArray) {
            errors += "parameter '$path' must be an array"
            return
        }
        val minItems = schema.optInt("minItems", -1)
        if (minItems >= 0 && value.length() < minItems) {
            errors += "parameter '$path' must contain at least $minItems items"
            return
        }
        val maxItems = schema.optInt("maxItems", -1)
        if (maxItems >= 0 && value.length() > maxItems) {
            errors += "parameter '$path' must contain at most $maxItems items"
            return
        }
        val items = schema.optJSONObject("items") ?: return
        for (i in 0 until value.length()) {
            validateValue(items, value.opt(i), "$path[$i]", errors)
            if (errors.isNotEmpty()) return
        }
    }
}
