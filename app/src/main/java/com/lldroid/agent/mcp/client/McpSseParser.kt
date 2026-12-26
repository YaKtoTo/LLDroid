package com.lldroid.agent.mcp.client

/** Одно событие Server-Sent Events. */
data class McpSseEvent(
    val event: String = "message",
    val data: String,
    val id: String? = null,
    val retryMs: Long? = null,
)

/**
 * Инкрементальный парсер SSE (text/event-stream) по спецификации WHATWG:
 * поддерживает `\n`, `\r\n`, `\r`, комментарии `:`, многострочные `data:`,
 * поля `event:`, `id:`, `retry:`, пустую строку как разделитель событий.
 */
class McpSseParser(
    private val onEvent: (McpSseEvent) -> Unit,
) {
    private val lineBuffer = StringBuilder()
    private val dataBuffer = StringBuilder()
    private var hasData = false
    private var eventType = "message"
    private var lastId: String? = null
    private var lastRetry: Long? = null
    private var sawCr = false
    private var started = false

    fun reset() {
        lineBuffer.setLength(0)
        dataBuffer.setLength(0)
        hasData = false
        eventType = "message"
        lastId = null
        lastRetry = null
        sawCr = false
        started = false
    }

    /** Скармливает произвольный фрагмент текста (может разрезать строки и UTF-8). */
    fun feed(chunk: String) {
        for (ch in chunk) feedChar(ch)
    }

    fun feedChar(ch: Char) {
        if (sawCr) {
            sawCr = false
            if (ch == '\n') {
                // \r\n — уже обработали \r как конец строки.
                return
            }
        }
        when (ch) {
            '\r' -> {
                sawCr = true
                completeLine()
            }
            '\n' -> completeLine()
            else -> lineBuffer.append(ch)
        }
    }

    /** Строка без завершающего перевода строки (для readUtf8Line из OkHttp). */
    fun feedLine(line: String) {
        // Если предыдущий chunk закончился \r, а строка пришла отдельно — просто
        // обрабатываем строку как есть: буфер уже пуст.
        sawCr = false
        lineBuffer.setLength(0)
        processLine(line)
    }

    /** Конец потока: отдаёт незавершённое событие, если в нём были data-строки. */
    fun end() {
        if (lineBuffer.isNotEmpty()) {
            val line = lineBuffer.toString()
            lineBuffer.setLength(0)
            processLine(line)
        }
        dispatch()
        reset()
    }

    private fun completeLine() {
        val line = lineBuffer.toString()
        lineBuffer.setLength(0)
        processLine(line)
    }

    private fun processLine(line: String) {
        if (line.isEmpty()) {
            dispatch()
            return
        }
        if (line.startsWith(":")) return
        val colon = line.indexOf(':')
        val field: String
        var value: String
        if (colon < 0) {
            field = line
            value = ""
        } else {
            field = line.substring(0, colon)
            value = line.substring(colon + 1)
            if (value.startsWith(" ")) value = value.substring(1)
        }
        when (field) {
            "event" -> eventType = value.ifEmpty { "message" }
            "data" -> {
                if (hasData) dataBuffer.append('\n')
                dataBuffer.append(value)
                hasData = true
            }
            "id" -> if (!value.contains('\u0000')) lastId = value
            "retry" -> value.toLongOrNull()?.takeIf { it >= 0 }?.let { lastRetry = it }
            else -> Unit
        }
    }

    private fun dispatch() {
        if (!hasData) {
            eventType = "message"
            return
        }
        val event = McpSseEvent(
            event = eventType,
            data = dataBuffer.toString(),
            id = lastId,
            retryMs = lastRetry,
        )
        dataBuffer.setLength(0)
        hasData = false
        eventType = "message"
        onEvent(event)
    }

    companion object {
        fun parseAll(text: String): List<McpSseEvent> {
            val events = mutableListOf<McpSseEvent>()
            val parser = McpSseParser { events += it }
            parser.feed(text)
            parser.end()
            return events
        }
    }
}
