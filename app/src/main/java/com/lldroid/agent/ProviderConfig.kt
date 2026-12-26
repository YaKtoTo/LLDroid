package com.lldroid.agent

import org.json.JSONObject

enum class ProviderKind {
    OPENAI,
    DEEPSEEK,
    NVIDIA,
    CLAUDE,
    GEMINI,
    CUSTOM_OPENAI,
}

/**
 * A provider shown in Settings. Built-ins come from [LlmProvider]; custom ones
 * are stored in SharedPreferences and talk the OpenAI-compatible protocol.
 * Model IDs are not hardcoded: they are fetched from the provider API and
 * cached by [SettingsManager].
 */
data class ProviderConfig(
    val id: String,
    val label: String,
    val kind: ProviderKind,
    val baseUrl: String = "",
    val vision: Boolean = true,
    val builtIn: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        put("baseUrl", baseUrl)
        put("vision", vision)
    }

    companion object {
        fun builtIn(provider: LlmProvider): ProviderConfig = ProviderConfig(
            id = provider.id,
            label = provider.label,
            kind = when (provider) {
                LlmProvider.OPENAI -> ProviderKind.OPENAI
                LlmProvider.DEEPSEEK -> ProviderKind.DEEPSEEK
                LlmProvider.NVIDIA -> ProviderKind.NVIDIA
                LlmProvider.CLAUDE -> ProviderKind.CLAUDE
                LlmProvider.GEMINI -> ProviderKind.GEMINI
                // OpenCode Zen — OpenAI-совместимый шлюз: используем тот же
                // транспорт, что и кастомные провайдеры, но с baseUrl ниже.
                LlmProvider.OPENCODE -> ProviderKind.CUSTOM_OPENAI
            },
            baseUrl = when (provider) {
                LlmProvider.OPENCODE -> OpenCodeProvider.BASE_URL
                else -> ""
            },
            builtIn = true,
        )

        fun custom(
            id: String,
            label: String,
            baseUrl: String,
            vision: Boolean,
        ): ProviderConfig = ProviderConfig(
            id = id,
            label = label,
            kind = ProviderKind.CUSTOM_OPENAI,
            baseUrl = baseUrl.trim(),
            vision = vision,
            builtIn = false,
        )

        fun fromJson(o: JSONObject): ProviderConfig? {
            val id = o.optString("id").trim()
            val label = o.optString("label").trim()
            val baseUrl = o.optString("baseUrl").trim()
            if (id.isBlank() || label.isBlank() || baseUrl.isBlank()) return null
            return ProviderConfig(
                id = id,
                label = label,
                kind = ProviderKind.CUSTOM_OPENAI,
                baseUrl = baseUrl,
                vision = o.optBoolean("vision", true),
                builtIn = false,
            )
        }
    }
}

