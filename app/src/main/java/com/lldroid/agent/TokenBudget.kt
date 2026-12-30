package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * Оценка размера контекста в токенах.
 *
 * Харнесс не зависит от провайдерского токенайзера: считаем сами по весам
 * символов (латиница ~3.8 символа/токен, кириллица ~2.2, CJK ~1), а затем
 * калибруем коэффициент по `usage.prompt_tokens`, когда API его отдаёт.
 * Оценка намеренно чуть завышена: лучше сжать контекст раньше, чем получить
 * 400 «context length exceeded» посреди задачи.
 */
internal object TokenBudget {
    /** Накладные расходы на одно сообщение чата (role, разделители). */
    private const val MESSAGE_OVERHEAD = 5

    /** Сколько токенов резервировать под приложенное изображение. */
    const val IMAGE_TOKENS = 1_200

    private const val HUNDREDTHS = 100L

    /** Оценка текста в токенах без калибровки. */
    fun estimateText(text: String): Int {
        if (text.isEmpty()) return 0
        var units = 0L
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val chars = Character.charCount(cp)
            val weight = when {
                cp == '\n'.code || cp == '\r'.code -> 10L
                cp == '\t'.code || cp == ' '.code -> 12L
                cp < 0x80 -> when {
                    cp in '0'.code..'9'.code ||
                        cp in 'a'.code..'z'.code ||
                        cp in 'A'.code..'Z'.code -> 26L
                    else -> 30L
                }
                // Кириллица и большинство европейских алфавитов.
                cp in 0x0400..0x04FF -> 45L
                cp in 0x0530..0x058F || cp in 0x0370..0x03FF -> 45L
                // CJK, кана, хангыль: обычно один токен на символ.
                cp in 0x3040..0x30FF || cp in 0x3400..0x9FFF ||
                    cp in 0xAC00..0xD7AF || cp in 0xF900..0xFAFF -> 100L
                // Эмодзи и прочие суррогатные пары.
                cp > 0xFFFF -> 150L
                else -> 50L
            }
            units += weight * chars
            i += chars
        }
        return maxOf(1, ((units + HUNDREDTHS - 1) / HUNDREDTHS).toInt())
    }

    /** Сырая оценка (без калибровочного коэффициента). */
    fun rawEstimate(messages: JSONArray): Int {
        var total = 3
        for (i in 0 until messages.length()) {
            val message = messages.optJSONObject(i) ?: continue
            total += MESSAGE_OVERHEAD
            total += estimateText(message.optString("role"))
            total += estimateContent(message.opt("content"))
        }
        return total
    }

    /** Оценка с калибровкой и, при необходимости, изображением. */
    fun estimate(
        messages: JSONArray,
        ratio: Float = 1f,
        image: Boolean = false,
    ): Int {
        var total = rawEstimate(messages)
        if (image) total += IMAGE_TOKENS
        val safeRatio = ratio.coerceIn(0.5f, 3f)
        return maxOf(1, (total * safeRatio).toInt())
    }

    private fun estimateContent(content: Any?): Int = when (content) {
        null -> 0
        is String -> estimateText(content)
        is JSONArray -> {
            var total = 0
            for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                when (part.optString("type")) {
                    "text" -> total += estimateText(part.optString("text"))
                    "image_url" -> total += IMAGE_TOKENS
                    else -> total += estimateText(part.toString())
                }
            }
            total
        }
        is JSONObject -> estimateText(content.toString())
        else -> estimateText(content.toString())
    }

    /**
     * Порог сжатия: сколько токенов сообщений ещё можно отправить, оставив
     * место под ответ модели. Не больше 85% окна — даже если модель отдаёт
     * огромный max_output, не нужно забивать контекст целиком.
     */
    fun compactTrigger(contextWindow: Int, outputReserve: Int): Int {
        val window = contextWindow.coerceAtLeast(1_024)
        val reserved = minOf(maxOf(8_192, outputReserve + 2_048), window / 2)
        val byWindow = window - reserved
        val byShare = (window * 85L / 100L).toInt()
        return minOf(byWindow, byShare).coerceAtLeast(maxOf(512, window / 4))
    }

    /** Обновляет коэффициент оценка→факт по usage.prompt_tokens (EMA). */
    fun calibratedRatio(previous: Float, estimated: Int, actual: Int): Float {
        if (estimated <= 0 || actual <= 0) return previous
        val sample = actual.toFloat() / estimated.toFloat()
        val base = if (previous.isFinite() && previous > 0f) previous else 1f
        return (base * 0.7f + sample * 0.3f).coerceIn(0.5f, 3f)
    }
}
