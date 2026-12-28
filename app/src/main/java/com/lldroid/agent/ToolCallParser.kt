package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * Разбирает ответ модели в action.
 *
 * Основной формат — JSON. DeepSeek иногда вместо JSON отдаёт нативный
 * DSML/XML tool-call; его тоже понимаем, иначе каждый такой ответ стоил бы
 * лишнего round-trip.
 */
object ToolCallParser {
    fun parse(text: String): JSONObject? {
        val raw = text.trim()
        val dsml = try {
            parseDsml(raw)
        } catch (_: Exception) {
            null
        }
        if (dsml != null) return dsml
        var start = raw.indexOf('{')
        var fallback: JSONObject? = null
        var preferred: JSONObject? = null
        while (start >= 0) {
            val end = matchingBrace(raw, start)
            if (end > start) {
                try {
                    val parsed = JSONObject(raw.substring(start, end + 1))
                    fallback = parsed
                    if (parsed.has("action") || parsed.has("actions")) preferred = parsed
                } catch (_: Exception) {
                    // Не JSON (например, пример в преамбуле) - пробуем следующий объект.
                }
            }
            start = raw.indexOf('{', start + 1)
        }
        return preferred ?: fallback
    }

    /** Индекс закрывающей скобки на верхнем уровне (с учётом строк и экранирования). */
    private fun matchingBrace(text: String, open: Int): Int {
        var depth = 0
        var inString = false
        var escaped = false
        for (i in open until text.length) {
            val c = text[i]
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
        }
        return -1
    }

    fun parseDsml(text: String): JSONObject? {
        if (!text.contains("DSML", ignoreCase = true)) return null
        val flags = setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)
        val invokeRegex = Regex(
            """<[^>]*invoke\s+name\s*=\s*"([^"]+)"[^>]*>(.*?)</[^>]*invoke>""",
            flags,
        )
        val invokes = invokeRegex.findAll(text).toList()
        if (invokes.isEmpty()) {
            // Иногда модель теряет обёртку invoke и оставляет только parameters.
            // Закрывающий тег при этом тоже может быть урезан до </｜｜DSML｜｜>.
            val looseParamRegex = Regex(
                """<[^>]*parameter\s+name\s*=\s*"([^"]+)"[^>]*>(.*?)(?=<[^>]*parameter|$)""",
                flags,
            )
            val looseClosing = Regex("""(?is)\s*</[^>]*>\s*$""")
            val params = JSONObject()
            var action: String? = null
            for (param in looseParamRegex.findAll(text)) {
                val name = param.groupValues[1].trim()
                val value = param.groupValues[2].replace(looseClosing, "").trim()
                if (name == "action") {
                    action = decodeScalar(value).toString()
                } else if (name == "params" && value.startsWith("{")) {
                    val nested = try {
                        JSONObject(value)
                    } catch (_: Exception) {
                        null
                    }
                    if (nested != null) {
                        for (key in nested.keys()) params.put(key, nested.get(key))
                    }
                } else if (name != "action") {
                    params.put(name, decodeScalar(value))
                }
            }
            if (action.isNullOrBlank()) return null
            return JSONObject().put("action", action).put("params", params)
        }
        val actions = JSONArray()
        val paramOpen = Regex(
            """<[^>]*parameter\s+name\s*=\s*"([^"]+)"([^>]*)>""",
            flags,
        )
        val stringAttr = Regex("""string\s*=\s*"true"""", RegexOption.IGNORE_CASE)
        val closingTail = Regex("""(?is)\s*</[^>]*parameter[^>]*>\s*$""")
        val closingTailUnterminated = Regex("""(?is)\s*</[^>]*parameter\s*$""")
        for (invoke in invokes) {
            val action = invoke.groupValues[1].trim()
            if (action.isBlank()) continue
            val params = JSONObject()
            val body = invoke.groupValues[2]
            val opens = paramOpen.findAll(body).toList()
            for (idx in opens.indices) {
                val open = opens[idx]
                val name = open.groupValues[1].trim()
                val isString = stringAttr.containsMatchIn(open.groupValues[2])
                val valueStart = open.range.last + 1
                val valueEnd = if (idx + 1 < opens.size) {
                    opens[idx + 1].range.first
                } else {
                    body.length
                }
                if (valueStart > valueEnd) continue
                // Модель иногда теряет `>`/`<` на границе параметров:
                // хвостовой закрывающий тег срезаем, остальное — значение.
                val value = body.substring(valueStart, valueEnd)
                    .replace(closingTail, "")
                    .replace(closingTailUnterminated, "")
                    .trim()
                if (name == "params" && value.startsWith("{")) {
                    val nested = try {
                        JSONObject(value)
                    } catch (_: Exception) {
                        null
                    }
                    if (nested != null) {
                        for (key in nested.keys()) params.put(key, nested.get(key))
                        continue
                    }
                }
                val parsed: Any = when {
                    !isString && value.startsWith("[") ->
                        runCatching { JSONArray(value) }.getOrNull() ?: decodeScalar(value)
                    !isString && value.startsWith("{") ->
                        runCatching { JSONObject(value) }.getOrNull() ?: decodeScalar(value)
                    else -> decodeScalar(value)
                }
                params.put(name, parsed)
            }
            actions.put(JSONObject().put("action", action).put("params", params))
        }
        if (actions.length() == 0) return null
        return if (actions.length() == 1) {
            actions.optJSONObject(0)
        } else {
            JSONObject().put("actions", actions)
        }
    }

    private val JSON_NUMBER = Regex("""-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?""")

    private fun decodeScalar(raw: String): Any {
        val value = raw.trim()
        return when {
            value.equals("true", ignoreCase = true) -> true
            value.equals("false", ignoreCase = true) -> false
            value.length >= 2 && value.startsWith('"') && value.endsWith('"') -> {
                // Полноценный JSON-unescape (\n, \", \uXXXX и т.п.).
                try {
                    JSONArray("[" + value + "]").optString(0)
                } catch (_: Exception) {
                    value.substring(1, value.length - 1)
                }
            }
            JSON_NUMBER.matches(value) -> {
                val long = value.toLongOrNull()
                if (long != null) long else value.toDoubleOrNull()?.takeIf { it.isFinite() } ?: value
            }
            else -> value
        }
    }
}
