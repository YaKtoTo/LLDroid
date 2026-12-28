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
        val raw = text.trim().trim('\uFEFF', '\u200B', '\u200C', '\u200D')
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
            val candidate = if (end > start) {
                raw.substring(start, end + 1)
            } else {
                // Ответ мог оборваться по лимиту токенов: пробуем починить
                // только структурные скобки вне строки (см. repairJson).
                raw.substring(start)
            }
            val parsed = parseJsonObject(candidate)
            if (parsed != null) {
                fallback = parsed
                if (parsed.has("action") || parsed.has("actions")) preferred = parsed
            }
            start = raw.indexOf('{', start + 1)
        }
        return preferred ?: fallback
    }

    private fun parseJsonObject(candidate: String): JSONObject? {
        try {
            return JSONObject(candidate)
        } catch (_: Exception) {
            // Ниже — мягкий ремонт типичных ошибок моделей в JSON.
        }
        val repaired = repairJson(candidate) ?: return null
        return try {
            JSONObject(repaired)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Чинит частые дефекты JSON от LLM: литеральные переводы строк/табы внутри
     * строк, невалидные escape-последовательности, комментарии, висячие запятые
     * и отсутствующие закрывающие скобки (если обрыв не внутри строки).
     * Обрыв внутри строки не угадываем: частичный shell/input_text опаснее ошибки.
     */
    private fun repairJson(input: String): String? {
        val out = StringBuilder(input.length + 16)
        val stack = ArrayDeque<Char>()
        var inString = false
        var escaped = false
        var i = 0
        while (i < input.length) {
            val c = input[i]
            val next = input.getOrNull(i + 1)
            if (inString) {
                if (escaped) {
                    val valid = when (c) {
                        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> true
                        'u' -> i + 4 < input.length &&
                            (1..4).all { j -> input[i + j].isHexDigit() }
                        else -> false
                    }
                    if (valid) {
                        out.append(c)
                    } else if (c == '\n') {
                        out.append("\\n")
                    } else if (c == '\r') {
                        out.append("\\r")
                    } else if (c == '\t') {
                        out.append("\\t")
                    } else {
                        out.append('\\').append(c)
                    }
                    escaped = false
                    i++
                    continue
                }
                when (c) {
                    '\\' -> {
                        out.append(c)
                        escaped = true
                    }
                    '"' -> {
                        out.append(c)
                        inString = false
                    }
                    '\n' -> out.append("\\n")
                    '\r' -> out.append("\\r")
                    '\t' -> out.append("\\t")
                    else -> {
                        if (c < ' ') out.append("\\u%04x".format(c.code)) else out.append(c)
                    }
                }
                i++
                continue
            }
            if (c == '/' && next == '/') {
                i += 2
                while (i < input.length && input[i] != '\n') i++
                continue
            }
            if (c == '/' && next == '*') {
                i += 2
                while (i + 1 < input.length && !(input[i] == '*' && input[i + 1] == '/')) i++
                i = if (i + 1 < input.length) i + 2 else input.length
                continue
            }
            when (c) {
                '"' -> {
                    inString = true
                    out.append(c)
                }
                '{' -> {
                    stack.addLast('}')
                    out.append(c)
                }
                '[' -> {
                    stack.addLast(']')
                    out.append(c)
                }
                '}', ']' -> {
                    if (stack.isNotEmpty() && stack.last() == c) stack.removeLast()
                    out.append(c)
                }
                else -> out.append(c)
            }
            i++
        }
        if (inString) return null
        var text = stripTrailingCommas(out.toString().trimEnd())
        if (text.endsWith(",")) text = text.dropLast(1).trimEnd()
        if (text.isEmpty()) return null
        while (stack.isNotEmpty()) text += stack.removeLast()
        return text
    }

    private fun stripTrailingCommas(text: String): String {
        val out = StringBuilder(text.length)
        var inString = false
        var escaped = false
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (inString) {
                out.append(c)
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                i++
                continue
            }
            if (c == '"') {
                inString = true
                out.append(c)
                i++
                continue
            }
            if (c == ',') {
                var j = i + 1
                while (j < text.length && text[j].isWhitespace()) j++
                if (j < text.length && (text[j] == '}' || text[j] == ']')) {
                    i++
                    continue
                }
            }
            out.append(c)
            i++
        }
        return out.toString()
    }

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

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
