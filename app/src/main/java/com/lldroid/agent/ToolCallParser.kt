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
        parseDsml(raw)?.let { return it }
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        if (start !in 0 until end) return null
        return try {
            JSONObject(raw.substring(start, end + 1))
        } catch (_: Exception) {
            null
        }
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
                """<[^>]*parameter\s+name\s*=\s*"([^"]+)"[^>]*>(.*?)(?=</|<)""",
                flags,
            )
            val params = JSONObject()
            var action: String? = null
            for (param in looseParamRegex.findAll(text)) {
                val name = param.groupValues[1].trim()
                val value = param.groupValues[2].trim()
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

    private fun decodeScalar(raw: String): Any {
        val value = raw.trim()
        return when {
            value.equals("true", ignoreCase = true) -> true
            value.equals("false", ignoreCase = true) -> false
            value.toLongOrNull() != null -> value.toLong()
            value.toDoubleOrNull() != null -> value.toDouble()
            value.length >= 2 && value.startsWith('"') && value.endsWith('"') ->
                value.substring(1, value.length - 1)
            else -> value
        }
    }
}
