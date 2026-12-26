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
) {
    GEMINI("gemini", "Gemini"),
    CLAUDE("claude", "Claude"),
    OPENAI("openai", "OpenAI"),
    DEEPSEEK("deepseek", "DeepSeek"),
    NVIDIA("nvidia", "NVIDIA"),
    OPENCODE(OpenCodeProvider.ID, OpenCodeProvider.LABEL),
    ;

    companion object {
        fun fromId(id: String?): LlmProvider =
            entries.firstOrNull { it.id == id } ?: DEEPSEEK
    }
}

