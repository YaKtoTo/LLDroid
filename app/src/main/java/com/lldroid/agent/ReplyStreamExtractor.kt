package com.lldroid.agent

/**
 * Достаёт текст финального `reply` из потока JSON по мере его генерации.
 *
 * Контент модели — JSON вида
 * `{"thinking":"…","action":"reply","params":{"text":"…"}}`. Пока текст ещё
 * дописывается, отдаём его частями; в конце AgentCore заменит черновик
 * каноническим значением из полностью разобранного JSON.
 */
class ReplyStreamExtractor {
    private val buffer = StringBuilder()
    private var state = State.SCAN_ACTION
    private var textStart = -1
    private var decodedLength = 0

    private enum class State { SCAN_ACTION, IN_TEXT, DONE }

    /** Возвращает только новые символы reply-текста (может быть пусто). */
    fun feed(delta: String): String {
        if (state == State.DONE) return ""
        buffer.append(delta)
        if (state == State.SCAN_ACTION) {
            val actionIdx = buffer.indexOf("\"action\"")
            if (actionIdx < 0) return ""
            val colon = buffer.indexOf(':', actionIdx + 8)
            if (colon < 0) return ""
            val start = skipSpace(colon + 1)
            if (start >= buffer.length) return ""
            if (buffer[start] != '"') {
                state = State.DONE
                return ""
            }
            val end = findStringEnd(start + 1)
            if (end < 0) return ""
            val action = buffer.substring(start + 1, end)
            if (action != "reply") {
                state = State.DONE
                return ""
            }
            state = State.IN_TEXT
        }
        if (state == State.IN_TEXT) {
            if (textStart < 0) {
                val paramsIdx = buffer.indexOf("\"params\"")
                if (paramsIdx < 0) return ""
                val keyIdx = buffer.indexOf("\"text\"", paramsIdx)
                if (keyIdx < 0) return ""
                val colon = buffer.indexOf(':', keyIdx + 6)
                if (colon < 0) return ""
                val quote = skipSpace(colon + 1)
                if (quote >= buffer.length) return ""
                if (buffer[quote] != '"') {
                    state = State.DONE
                    return ""
                }
                textStart = quote + 1
            }
            val decoded = decodePartial(textStart)
            if (decoded.length <= decodedLength) return ""
            val fresh = decoded.substring(decodedLength)
            decodedLength = decoded.length
            return fresh
        }
        return ""
    }

    private fun skipSpace(from: Int): Int {
        var i = from
        while (i < buffer.length && buffer[i].isWhitespace()) i++
        return i
    }

    private fun findStringEnd(from: Int): Int {
        var escaped = false
        var i = from
        while (i < buffer.length) {
            val c = buffer[i]
            if (escaped) {
                escaped = false
            } else {
                when (c) {
                    '\\' -> escaped = true
                    '"' -> return i
                }
            }
            i++
        }
        return -1
    }

    private fun decodePartial(start: Int): String {
        val out = StringBuilder()
        var i = start
        while (i < buffer.length) {
            val c = buffer[i]
            if (c == '"') break
            if (c != '\\') {
                out.append(c)
                i++
                continue
            }
            if (i + 1 >= buffer.length) break
            when (val escape = buffer[i + 1]) {
                '"' -> { out.append('"'); i += 2 }
                '\\' -> { out.append('\\'); i += 2 }
                '/' -> { out.append('/'); i += 2 }
                'b' -> { out.append('\b'); i += 2 }
                'f' -> { out.append('\u000C'); i += 2 }
                'n' -> { out.append('\n'); i += 2 }
                'r' -> { out.append('\r'); i += 2 }
                't' -> { out.append('\t'); i += 2 }
                'u' -> {
                    if (i + 5 >= buffer.length) break
                    val hex = buffer.substring(i + 2, i + 6)
                    val code = hex.toIntOrNull(16)
                    if (code == null) {
                        out.append('u')
                        i += 2
                    } else {
                        out.append(code.toChar())
                        i += 6
                    }
                }
                else -> {
                    out.append(escape)
                    i += 2
                }
            }
        }
        return out.toString()
    }
}
