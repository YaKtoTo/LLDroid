package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/**
 * Короткое имя чата по первой задаче и ответу агента.
 * Ошибки/отсутствие ключа не должны мешать основному сценарию.
 */
object TitleGenerator {
    private const val MAX_TITLE = 60

    suspend fun generate(task: String, reply: String): String? {
        val provider = SettingsManager.activeProvider()
        return generate(
            task = task,
            reply = reply,
            provider = provider,
            apiKey = SettingsManager.apiKey(provider),
            model = SettingsManager.model(provider),
        )
    }

    /**
     * Версия со снимком провайдера/ключа/модели: вызывающий может передать
     * параметры того run, которому принадлежит чат, не завися от переключения
     * провайдера пользователем во время генерации.
     */
    suspend fun generate(
        task: String,
        reply: String,
        provider: ProviderConfig,
        apiKey: String,
        model: String,
    ): String? {
        if (apiKey.isBlank() && provider.builtIn) return null
        if (model.isBlank()) return null

        val prompt = """
            Task: ${task.take(1200)}
            Answer: ${reply.take(1600)}

            Give the chat a short title in the same language as the task.
            Rules: 2-5 words, no quotes, no trailing period, no "Chat about".
            Reply with the title only.
        """.trimIndent()
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "You name chat sessions."))
            .put(JSONObject().put("role", "user").put("content", prompt))
        val raw = try {
            LlmApi.complete(
                provider,
                apiKey,
                model,
                messages,
                256,
                reasoningLevel = ReasoningLevel.OFF,
            )
        } catch (e: Exception) {
            android.util.Log.d("LLDroid", "TITLE failed: ${e.javaClass.simpleName}")
            return null
        }
        val cleaned = cleanTitle(raw)
        android.util.Log.d("LLDroid", "TITLE generated: ${cleaned != null}")
        return cleaned
    }

    /** Чистит ответ модели: кавычки, markdown, префиксы, переводы строк. */
    fun cleanTitle(raw: String): String? {
        var text = raw.trim()
        if (text.isEmpty()) return null
        text = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
        text = text
            .removePrefix("Title:")
            .removePrefix("Название:")
            .removePrefix("Here is a title:")
            .removePrefix("Here's a title:")
            .trim()
        text = text.trim('"', '\'', '`', '*', '«', '»', '“', '”', '‘', '’')
        text = text.replace(Regex("""\s+"""), " ").trim()
        if (text.isEmpty()) return null
        if (text.length > MAX_TITLE) {
            text = text.take(MAX_TITLE).trimEnd()
        }
        return text.ifBlank { null }
    }
}
