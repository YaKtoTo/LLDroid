package com.lldroid.agent

/**
 * Провайдеры LLM, доступные в приложении.
 *
 * [id] совпадает со значениями LLM_MODEL в Python-ядре, чтобы конфигурация
 * обеих частей проекта говорила на одном языке.
 */
enum class LlmProvider(
    val id: String,
    val label: String,
    val defaultModel: String,
) {
    GEMINI("gemini", "Gemini", "gemini-2.5-flash"),
    CLAUDE("claude", "Claude", "claude-sonnet-4-5"),
    OPENAI("openai", "OpenAI", "gpt-4o-mini"),
    DEEPSEEK("deepseek", "DeepSeek", "deepseek-chat"),
    ;

    companion object {
        fun fromId(id: String?): LlmProvider =
            entries.firstOrNull { it.id == id } ?: DEEPSEEK
    }
}
