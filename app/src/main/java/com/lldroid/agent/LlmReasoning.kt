package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/** Ответ модели: видимый контент и отдельные рассуждения. */
data class LlmReplyText(
    val content: String,
    val reasoning: String,
    /** prompt_tokens/input_tokens из usage, 0 — провайдер не сообщил. */
    val promptTokens: Int = 0,
    /** finish_reason/stop_reason провайдера (length/max_tokens = ответ обрезан). */
    val finishReason: String = "",
) {
    val isTruncated: Boolean
        get() = finishReason.equals("length", ignoreCase = true) ||
            finishReason.equals("max_tokens", ignoreCase = true) ||
            finishReason.equals("MAX_TOKENS", ignoreCase = true)
}

/**
 * Разбор рассуждений из ответов разных провайдеров.
 *
 * OpenAI-совместимые кладут их в `reasoning_content`/`reasoning`, Claude — в
 * блок `thinking`, Gemini — в part с `thought: true`. Локальные модели и
 * некоторые шлюзы пишут их прямо в контент тегами ` thinking…</think>`.
 */
object LlmReasoning {
    private val thinkTag = Regex(
        "(?is)<(think|thinking|reasoning)>(.*?)</\\1>",
    )
    private val openThink = Regex("(?is)<(think|thinking|reasoning)>")

    /** Вырезает ` thinking…</think>` из текста, возвращая (контент, рассуждения). */
    fun splitThinkTags(text: String): Pair<String, String> {
        if (text.indexOf('<') < 0) return text to ""
        val reasoning = StringBuilder()
        val content = StringBuilder()
        var last = 0
        for (match in thinkTag.findAll(text)) {
            if (insideFence(text, match.range.first)) continue
            content.append(text, last, match.range.first)
            val body = match.groupValues[2].trim()
            if (body.isNotEmpty()) reasoning.append(body).append('\n')
            last = match.range.last + 1
        }
        content.append(text, last, text.length)
        var clean = content.toString()
        // Незакрытый тег reasoning: только вне fenced-блока кода.
        val open = openThink.findAll(clean).firstOrNull { !insideFence(clean, it.range.first) }
        if (open != null) {
            val body = clean.substring(open.range.last + 1).trim()
            if (body.isNotEmpty()) reasoning.append(body).append('\n')
            clean = clean.substring(0, open.range.first)
        }
        return clean.trim() to reasoning.toString().trim()
    }

    private fun insideFence(text: String, index: Int): Boolean {
        var count = 0
        var pos = text.indexOf("```")
        while (pos >= 0 && pos < index) {
            count++
            pos = text.indexOf("```", pos + 3)
        }
        return count % 2 == 1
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
                        buildList {
                            for (j in 0 until summary.length()) {
                                val part = summary.optJSONObject(j) ?: continue
                                val value = part.optString("text")
                                if (value.isNotBlank()) add(value.trim())
                            }
                        }.joinToString("\n")
                    }
                    if (text.isNotBlank()) sb.append(text.trim()).append('\n')
                }
            }
        }
    }

    fun openAi(body: String): LlmReplyText {
        val root = JSONObject(body)
        val promptTokens = root.optJSONObject("usage")?.let { usage ->
            usage.optInt("prompt_tokens", usage.optInt("input_tokens", 0))
        } ?: 0
        val choices = root.optJSONArray("choices")
            ?: return LlmReplyText("", "", promptTokens)
        if (choices.length() == 0) return LlmReplyText("", "", promptTokens)
        val choice = choices.optJSONObject(0)
            ?: return LlmReplyText("", "", promptTokens)
        val finishRaw = choice.optString("finish_reason", "")
        val finishReason = if (finishRaw == "null") "" else finishRaw
        val message = choice.optJSONObject("message")
            ?: return LlmReplyText("", "", promptTokens, finishReason)
        val content = when (val value = message.opt("content")) {
            is String -> value
            is JSONArray -> buildList {
                for (i in 0 until value.length()) {
                    when (val item = value.opt(i)) {
                        is JSONObject -> {
                            val text = item.optString("text")
                            if (text.isNotBlank()) add(text)
                        }
                        is String -> if (item.isNotBlank()) add(item)
                    }
                }
            }.joinToString("\n")
            else -> ""
        }
        val (clean, tagReasoning) = splitThinkTags(content)
        val reasoning = listOf(messageReasoning(message), tagReasoning)
            .filter { it.isNotBlank() }
            .joinToString("\n\n")
        return LlmReplyText(clean, reasoning, promptTokens, finishReason)
    }

    fun claude(body: String): LlmReplyText {
        val root = JSONObject(body)
        val promptTokens = root.optJSONObject("usage")?.optInt("input_tokens", 0) ?: 0
        val finishReason = root.optString("stop_reason", "")
        val blocks = root.optJSONArray("content")
            ?: return LlmReplyText("", "", promptTokens, finishReason)
        val content = ArrayList<String>()
        val reasoning = StringBuilder()
        for (i in 0 until blocks.length()) {
            val block = blocks.optJSONObject(i) ?: continue
            when (block.optString("type")) {
                "text" -> {
                    val text = block.optString("text")
                    if (text.isNotBlank()) content += text
                }
                "thinking" -> {
                    val text = block.optString("thinking")
                    if (text.isNotBlank()) reasoning.append(text.trim()).append('\n')
                }
            }
        }
        return LlmReplyText(
            content.joinToString("\n").trim(),
            reasoning.toString().trim(),
            promptTokens,
            finishReason,
        )
    }

    fun gemini(body: String): LlmReplyText {
        val root = JSONObject(body)
        val promptTokens = root.optJSONObject("usageMetadata")
            ?.optInt("promptTokenCount", 0) ?: 0
        val candidates = root.optJSONArray("candidates")
            ?: return LlmReplyText("", "", promptTokens)
        if (candidates.length() == 0) return LlmReplyText("", "", promptTokens)
        val candidate = candidates.optJSONObject(0)
            ?: return LlmReplyText("", "", promptTokens)
        val finishReason = candidate.optString("finishReason", "")
        val parts = candidate
            .optJSONObject("content")
            ?.optJSONArray("parts")
            ?: return LlmReplyText("", "", promptTokens, finishReason)
        val content = ArrayList<String>()
        val reasoning = StringBuilder()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            val text = part.optString("text")
            if (text.isBlank()) continue
            if (part.optBoolean("thought", false)) {
                reasoning.append(text.trim()).append('\n')
            } else {
                content += text
            }
        }
        return LlmReplyText(
            content.joinToString("\n").trim(),
            reasoning.toString().trim(),
            promptTokens,
            finishReason,
        )
    }
}
