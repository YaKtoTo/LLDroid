package com.lldroid.agent

/**
 * Встроенный провайдер OpenCode Zen.
 *
 * Протокол OpenAI-совместимый: `/chat/completions` и `/models` с Bearer-ключом.
 * Чтобы переиспользовать существующий транспорт и не плодить ветки в LlmApi,
 * провайдер регистрируется как built-in с [ProviderKind.CUSTOM_OPENAI] и
 * передаёт base URL через [ProviderConfig.baseUrl]. Каталог models.dev ищет
 * окна по id `opencode` (см. [CATALOG_ID]).
 */
object OpenCodeProvider {
    const val ID = "opencode"
    const val LABEL = "OpenCode Zen"
    const val BASE_URL = "https://opencode.ai/zen/v1"
    const val CHAT_COMPLETIONS_URL = "$BASE_URL/chat/completions"
    const val MODELS_URL = "$BASE_URL/models"

    /** Идентификатор провайдера в каталоге models.dev. */
    const val CATALOG_ID = "opencode"

    /** Слоты SharedPreferences, которые SettingsManager формирует из [ID]. */
    const val API_KEY_PREF = "api_key_$ID"
    const val MODEL_PREF = "model_$ID"
}
