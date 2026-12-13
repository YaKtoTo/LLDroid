package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/** Ответ модели: видимый контент и отдельные рассуждения. */
data class LlmReplyText(val content: String, val reasoning: String)

/**
 * Разбор рассуждений из ответов разных провайдеров.
 *
 * OpenAI-совместимые кладут их в `reasoning_content`/`reasoning`, Claude — в
 * блок `thinking`, Gemini — в part с `thought: true`. Локальные модели и
 * некоторые шлюзы пишут их прямо в контент тегами ` thinking…</think>`.
 */
object LlmReasoning {
    private val thinkTag = Regex(
        "(?is)<(think|thinking|reasoning)>(.*?)</(think|thinking|reasoning)>",
    )
    private val openThink = Regex("(?is)<(think|thinking|reasoning)>")

    /** Вырезает ` thinking…</think>` из текста, возвращая (контент, рассуждения). */
    fun splitThinkTags(text: String): Pair<String, String> {
        if (text.indexOf('<') < 0) return text to ""
        val reasoning = StringBuilder()
        val content = StringBuilder()
        var last = 0
        for (match in thinkTag.findAll(text)) {
            content.append(text, last, match.range.first)
            val open = match.groupValues[1]
            val close = match.groupValues[3]
            if (open.equals(close, ignoreCase = true)) {
                val body = match.groupValues[2].trim()
                if (body.isNotEmpty()) reasoning.append(body).append('\n')
            }
            last = match.range.last + 1
        }
        content.append(text, last, text.length)
        var clean = content.toString()
        // Незакрытый тег (ответ обрезан) считаем началом рассуждений.
        val open = openThink.find(clean)
        if (open != null) {
            val body = clean.substring(open.range.last + 1).trim()
            if (body.isNotEmpty()) reasoning.append(body).append('\n')
            clean = clean.substring(0, open.range.first)
        }
        return clean.trim() to reasoning.toString().trim()
    }

    /** Рассуждения из message/choice OpenAI-совместимого ответа. */
    fun messageReasoning(message: JSONObject): String {
        val sb = StringBuilder()
        for (key in listOf("reasoning_content", "reasoning", "thinking")) {
            when (val value = message.opt(key)) {
                is String -> if (value.isNotBlank()) sb.append(value.trim()).append('\n')
                is JSONObject -> {
                    val text = value.optString("text")
                    if (text.isNotBlank()) sb.append(text.trim()).append('\n')
                }
                is JSONArray -> appendReasoningArray(value, sb)
            }
        }
        return sb.toString().trim()
    }

    private fun appendReasoningArray(array: JSONArray, sb: StringBuilder) {
        for (i in 0 until array.length()) {
            when (val item = array.opt(i)) {
                is String -> if (item.isNotBlank()) sb.append(item.trim()).append('\n')
                is JSONObject -> {
                    val text = item.optString("text").ifBlank {
                        val summary = item.optJSONArray("summary") ?: return@ifBlank ""
                        buildString {
                            for (j in 0 until summary.length()) {
                                val part = summary.optJSONObject(j) ?: continue
                                val value = part.optString("text")
                                if (value.isNotBlank()) append(value)
                            }
                        }
                    }
                    if (text.isNotBlank()) sb.append(text.trim()).append('\n')
                }
            }
        }
    }

    fun openAi(body: String): LlmReplyText {
        val choices = JSONObject(body).optJSONArray("choices") ?: return LlmReplyText("", "")
        if (choices.length() == 0) return LlmReplyText("", "")
        val message = choices.getJSONObject(0).optJSONObject("message")
            ?: return LlmReplyText("", "")
        val content = when (val value = message.opt("content")) {
            is String -> value
            is JSONArray -> buildString {
                for (i in 0 until value.length()) {
                    val part = value.optJSONObject(i) ?: continue
                    val text = part.optString("text")
                    if (text.isNotBlank()) append(text)
                }
            }
            else -> ""
        }
        val (clean, tagReasoning) = splitThinkTags(content)
        val reasoning = listOf(messageReasoning(message), tagReasoning)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        return LlmReplyText(clean, reasoning)
    }

    fun claude(body: String): LlmReplyText {
        val blocks = JSONObject(body).optJSONArray("content") ?: return LlmReplyText("", "")
        val content = StringBuilder()
        val reasoning = StringBuilder()
        for (i in 0 until blocks.length()) {
            val block = blocks.optJSONObject(i) ?: continue
            when (block.optString("type")) {
                "text" -> content.append(block.optString("text"))
                "thinking" -> {
                    val text = block.optString("thinking")
                    if (text.isNotBlank()) reasoning.append(text.trim()).append('\n')
                }
            }
        }
        return LlmReplyText(content.toString().trim(), reasoning.toString().trim())
    }

    fun gemini(body: String): LlmReplyText {
        val candidates = JSONObject(body).optJSONArray("candidates")
            ?: return LlmReplyText("", "")
        if (candidates.length() == 0) return LlmReplyText("", "")
        val parts = candidates.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return LlmReplyText("", "")
        val content = StringBuilder()
        val reasoning = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val text = part.optString("text")
            if (text.isBlank()) continue
            if (part.optBoolean("thought", false)) {
                reasoning.append(text.trim()).append('\n')
            } else {
                content.append(text)
            }
        }
        return LlmReplyText(content.toString().trim(), reasoning.toString().trim())
    }
}
