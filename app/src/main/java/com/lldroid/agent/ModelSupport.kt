package com.lldroid.agent

/**
 * Model capabilities that APIs do not always expose. Model IDs themselves are
 * never hardcoded: the app fetches them from the provider's /models endpoint.
 */
internal object ModelSupport {
    /**
     * Custom providers declare vision support explicitly. DeepSeek exposes it
     * only on the Flash family; NVIDIA NIM models are text-only unless the ID
     * says vision/vl/llava/vila/multimodal. OpenAI, Claude and Gemini models
     * accept images.
     */
    fun supportsVision(provider: ProviderConfig, model: String): Boolean {
        if (!provider.builtIn) return provider.vision
        return when (provider.kind) {
            ProviderKind.DEEPSEEK -> model.contains("flash", ignoreCase = true) ||
                model.contains("vision", ignoreCase = true)
            ProviderKind.NVIDIA -> model.contains("vision", ignoreCase = true) ||
                model.contains("llava", ignoreCase = true) ||
                model.contains("vila", ignoreCase = true) ||
                model.contains("multimodal", ignoreCase = true) ||
                model.contains("nvclip", ignoreCase = true) ||
                model.contains("paligemma", ignoreCase = true) ||
                model.contains("fuyu", ignoreCase = true) ||
                model.contains("kosmos", ignoreCase = true) ||
                model.contains("cosmos", ignoreCase = true) ||
                model.contains("omni", ignoreCase = true) ||
                model.contains("video", ignoreCase = true) ||
                model.contains("vl", ignoreCase = true)
            ProviderKind.OPENAI,
            ProviderKind.CLAUDE,
            ProviderKind.GEMINI,
            -> true
            ProviderKind.CUSTOM_OPENAI -> provider.vision
        }
    }

    fun supportsVision(provider: LlmProvider, model: String): Boolean =
        supportsVision(ProviderConfig.builtIn(provider), model)

    /**
     * Эвристика: API не отдаёт флаг reasoning. Показываем управление только
     * для семейств, где это точно/вероятно поддерживается.
     */
    fun supportsReasoning(provider: ProviderConfig, model: String): Boolean {
        val id = model.lowercase().substringAfterLast('/')
        if (id.isBlank()) return false
        if (listOf("embedding", "embed", "tts", "whisper", "audio", "rerank", "guard")
                .any { id.contains(it) }
        ) {
            return false
        }
        return when (provider.kind) {
            ProviderKind.OPENAI -> when {
                id.startsWith("o1-mini") || id.startsWith("o1-preview") -> false
                id.contains("-codex") || id.contains("-pro") || id.contains("-chat") -> false
                id.matches(Regex("^o[134](-|$)")) -> true
                id.matches(Regex("^gpt-5(\\.\\d+)?(-|$)")) -> true
                else -> false
            }
            ProviderKind.CLAUDE -> id.startsWith("claude-3-7") ||
                id.matches(Regex("^claude-(opus|sonnet|haiku)-4(-|$)")) ||
                id.matches(Regex("^claude-(opus|sonnet|haiku)-5(-|$)")) ||
                id.contains("fable") || id.contains("mythos")
            ProviderKind.GEMINI -> id.matches(Regex("^gemini-2\\.5-(flash|flash-lite|pro)")) ||
                id.matches(Regex("^gemini-(3|4)(\\.\\d+)?-"))
            ProviderKind.DEEPSEEK -> id.startsWith("deepseek-") && !id.contains("chat")
            ProviderKind.NVIDIA -> listOf(
                "nemotron", "deepseek-v4", "gpt-oss", "magistral", "qwq", "r1",
            ).any { id.contains(it) }
            ProviderKind.CUSTOM_OPENAI -> listOf(
                "reason", "thinking", "r1", "qwq", "o1", "o3", "o4", "gpt-5",
            ).any { id.contains(it) }
        }
    }


    /** Legacy DeepSeek names that should be rewritten to the current Flash ID. */
    fun migrateDeepSeek(model: String): String = when (model) {
        "deepseek-chat",
        "deepseek-reasoner",
        "deepseek-v4-flash",
        "deepseek-v4-flash-vision-exp",
        -> "deepseek-flash"
        else -> model
    }
}

