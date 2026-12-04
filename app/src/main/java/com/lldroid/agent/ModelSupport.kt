package com.lldroid.agent

/**
 * Model capabilities that APIs do not always expose. Model IDs themselves are
 * never hardcoded: the app fetches them from the provider's /models endpoint.
 */
internal object ModelSupport {
    /**
     * Custom providers declare vision support explicitly. DeepSeek exposes it
     * only on the Flash family, so unknown IDs fall back to a name heuristic.
     * OpenAI, Claude and Gemini models accept images.
     */
    fun supportsVision(provider: ProviderConfig, model: String): Boolean {
        if (!provider.builtIn) return provider.vision
        return when (provider.kind) {
            ProviderKind.DEEPSEEK -> model.contains("flash", ignoreCase = true) ||
                model.contains("vision", ignoreCase = true)
            ProviderKind.OPENAI,
            ProviderKind.CLAUDE,
            ProviderKind.GEMINI,
            -> true
            ProviderKind.CUSTOM_OPENAI -> provider.vision
        }
    }

    fun supportsVision(provider: LlmProvider, model: String): Boolean =
        supportsVision(ProviderConfig.builtIn(provider), model)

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

