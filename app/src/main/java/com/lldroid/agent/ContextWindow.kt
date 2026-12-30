package com.lldroid.agent

import org.json.JSONObject

/**
 * Размер контекстного окна активной модели.
 *
 * Порядок источников:
 * 1. Значение, полученное из `/models` провайдера (`context_window`,
 *    `max_input_tokens`, `inputTokenLimit` и т.п.) и сохранённое SettingsManager.
 * 2. Семейная эвристика по известным моделям.
 *
 * Модели не хардкодятся в списках — ID по-прежнему приходят из API.
 */
internal object ContextWindow {
    const val MIN_TOKENS = 8_192
    /** Явно настроенный контекст сервера (llama.cpp n_ctx) может быть меньше 8k. */
    const val MIN_SERVER_TOKENS = 1_024
    const val MAX_TOKENS = 20_000_000
    const val DEFAULT_TOKENS = 131_072

    fun resolve(provider: ProviderConfig, model: String): Int = chooseWindow(
        saved = SettingsManager.contextWindow(provider.id, model),
        catalog = ModelsDevCatalog.contextFor(provider, model),
        fallback = heuristic(provider, model),
    )

    /**
     * Приоритет: окно, переданное провайдером (или из его overflow-ошибки) →
     * каталог models.dev → эвристика. Каталог — только фолбэк, когда провайдер
     * окно не сообщает.
     */
    internal fun chooseWindow(saved: Int, catalog: Int?, fallback: Int): Int = when {
        saved in MIN_SERVER_TOKENS..MAX_TOKENS -> saved
        catalog != null && catalog in MIN_TOKENS..MAX_TOKENS -> catalog
        else -> fallback
    }

    fun heuristic(provider: ProviderConfig, model: String): Int {
        val id = model.lowercase().substringAfterLast('/')
        return when (provider.kind) {
            ProviderKind.DEEPSEEK -> when {
                id.contains("v4") || id.contains("flash") || id.contains("pro") ->
                    1_048_576
                else -> 131_072
            }
            ProviderKind.GEMINI -> 1_048_576
            ProviderKind.CLAUDE -> if (id.contains("1m")) 1_000_000 else 200_000
            ProviderKind.OPENAI -> when {
                id.startsWith("gpt-5") && id.contains("chat") -> 128_000
                id.startsWith("gpt-5") -> 400_000
                id.startsWith("o3") || id.startsWith("o4") -> 400_000
                id.startsWith("o1") -> 200_000
                id.startsWith("gpt-4.1") -> 1_047_576
                id.startsWith("gpt-4o") || id.startsWith("gpt-4") -> 128_000
                else -> 128_000
            }
            ProviderKind.NVIDIA -> knownFamilyWindow(id) ?: 131_072
            ProviderKind.CUSTOM_OPENAI -> knownFamilyWindow(id) ?: 131_072
        }
    }

    /**
     * Размеры окон моделей, которые провайдер не сообщает в `/models`
     * (например, NVIDIA NIM отдаёт только id/owned_by). Значения — по
     * официальным карточкам моделей (Nemotron 3 / 3.5, Kimi K3, MiniMax M3,
     * GLM-5, Gemma 3). Неизвестные модели получают консервативный fallback.
     */
    private fun knownFamilyWindow(id: String): Int? = when {
        id.contains("nemotron-3-ultra") -> 1_000_000
        id.contains("nemotron-3-nano-omni") -> 256_000
        id.contains("nemotron-3.5-lightning") -> 262_144
        id.contains("nemotron-3.5-bolt") -> 65_536
        id.contains("nemotron-3.5-super") -> 1_048_576
        id.contains("riva-translate-4b") -> 8_192
        id.contains("nemotron-safety-guard") -> 8_192
        id.contains("nemotron-3") -> 1_000_000
        id.contains("ising-calibration") -> 131_072
        id.contains("inkling-2-small") || id.contains("inkling-2-mini") -> 1_048_576
        id.contains("laguna-xs-2.1") -> 262_144
        id.contains("kimi-k3") -> 1_048_576
        id.contains("kimi-k2") -> 262_144
        id.contains("minimax-m3.1") -> 262_144
        id.contains("minimax-m3") -> 1_000_000
        id.contains("minimax-m2") -> 204_800
        id.contains("glm-5.3") -> 1_000_000
        id.contains("glm-5") -> 1_048_576
        id.contains("glm-4") -> 131_072
        id.contains("mistral-large") -> 262_144
        id.contains("gemma-3") -> 131_072
        id.contains("step-5") -> 262_144
        else -> null
    }

    /**
     * Ошибка «промпт не влез в окно модели» (HTTP 400 от разных провайдеров).
     */
    fun isOverflowError(message: String): Boolean {
        val lower = message.lowercase()
        val markers = listOf(
            "context_length_exceeded",
            "context length",
            "context window",
            "available context size",
            "context size",
            "maximum context",
            "max context",
            "too many tokens",
            "prompt is too long",
            "input is too long",
            "reduce the length of the messages",
            "token limit",
            "exceeds context",
            "exceeds the maximum context",
        )
        return markers.any { lower.contains(it) }
    }

    /**
     * Достаёт настоящий лимит из текста ошибки переполнения
     * («maximum context length is 131072 tokens», «tokens > 200000 maximum»).
     */
    fun parseErrorLimit(message: String): Int? {
        val normalized = message.replace(",", "")
        val patterns = listOf(
            Regex("""maximum context length is (\d+)""", RegexOption.IGNORE_CASE),
            Regex("""tokens?\s*>\s*(\d+)""", RegexOption.IGNORE_CASE),
            Regex(
                """(?:maximum|max|limit)(?:\s+(?:context|input|prompt))?""" +
                    """(?:\s+(?:length|tokens?))?\s*(?:is|of|=|:)?\s*(\d+)""",
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                """context (?:length|window|limit)[^\d]{0,25}(\d+)""",
                RegexOption.IGNORE_CASE,
            ),
            Regex(
                """(?:available\s+)?context\s+size[^\d]{0,25}(\d+)""",
                RegexOption.IGNORE_CASE,
            ),
        )
        for (pattern in patterns) {
            val raw = pattern.find(normalized)?.groupValues?.get(1) ?: continue
            val value = raw.toLongOrNull() ?: continue
            normalize(value, min = MIN_SERVER_TOKENS)?.let { return it }
        }
        return null
    }

    /** Достаёт размер окна из объекта модели в ответе `/models`. */
    fun parseHint(model: JSONObject): Int? {
        // llama.cpp /v1/models отдаёт meta.n_ctx — реально настроенный на
        // сервере контекст. meta.n_ctx_train — тренировочный максимум модели,
        // его использовать нельзя (иначе 16k сервер считается 131k).
        val metaRaw = model.optJSONObject("meta")?.opt("n_ctx")
            ?.takeUnless { it == JSONObject.NULL }
        val topRaw = model.opt("n_ctx")?.takeUnless { it == JSONObject.NULL }
        val nCtxRaw = metaRaw ?: topRaw
        val nCtx = when (nCtxRaw) {
            is Number -> nCtxRaw.toLong()
            is String -> nCtxRaw.trim().let { text ->
                text.toLongOrNull() ?: text.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
            }
            else -> null
        }
        normalize(nCtx, min = MIN_SERVER_TOKENS)?.let { return it }
        val keys = listOf(
            "context_window",
            "context_length",
            "max_context_length",
            "max_input_tokens",
            "inputTokenLimit",
            "input_token_limit",
            "max_model_len",
            "context_size",
        )
        for (key in keys) {
            val raw = model.opt(key)
            val value = when (raw) {
                is Number -> raw.toLong()
                is String -> raw.trim().toLongOrNull()
                else -> null
            }
            val normalized = normalize(value, min = MIN_SERVER_TOKENS)
            if (normalized != null) return normalized
        }
        // Некоторые шлюзы кладут окно во вложенный объект limits/context.
        val nested = model.optJSONObject("limits") ?: model.optJSONObject("context")
        if (nested != null) {
            val fromNested = parseHint(nested)
            if (fromNested != null) return fromNested
        }
        return null
    }

    fun normalize(value: Long?, min: Int = MIN_TOKENS): Int? {
        val v = value ?: return null
        if (v < min || v > MAX_TOKENS) return null
        return v.toInt()
    }
}
