package com.lldroid.agent

import android.content.Context
import android.content.SharedPreferences
import android.util.Log

object SettingsManager {
    private const val PREFS_NAME = "lldroid_settings"
    private const val KEY_ACTION_LIMIT = "action_limit"
    private const val KEY_USE_ROOT = "use_root"
    private const val KEY_USE_ROOT_INPUT = "use_root_input"
    private const val KEY_USE_SHIZUKU = "use_shizuku"
    private const val KEY_LLM_PROVIDER = "llm_provider"
    private const val KEY_API_KEY_PREFIX = "api_key_"
    private const val KEY_MODEL_PREFIX = "model_"
    private const val KEY_MODELS_PREFIX = "models_"
    private const val KEY_MODELS_FETCHED_PREFIX = "models_fetched_"
    private const val KEY_CONTEXT_PREFIX = "context_window_"
    private const val KEY_TOKEN_RATIO_PREFIX = "token_ratio_"
    private const val KEY_LEGACY_API_KEY = "api_key"
    private const val KEY_LANGUAGE = "app_language"
    private const val KEY_SEARCH_PROVIDER = "search_provider"
    private const val KEY_SEARCH_ENDPOINT = "search_endpoint"
    private const val KEY_SEARCH_API_KEY = "search_api_key"
    private const val KEY_SEARCH_API_KEY_PREFIX = "search_api_key_"
    private const val KEY_CUSTOM_PROVIDERS = "custom_providers"
    private const val KEY_DEBIAN_SHELL_DEFAULT = "debian_shell_default"
    private const val KEY_DEBIAN_USE_PRIVILEGES = "debian_use_privileges"
    private const val KEY_BUBBLE_ENABLED = "bubble_enabled"
    private const val KEY_AUTO_COMPACT = "auto_compact"
    private const val KEY_BUBBLE_X = "bubble_x"
    private const val KEY_BUBBLE_Y = "bubble_y"
    private const val KEY_BUBBLE_CLOSE_MIGRATED = "bubble_close_migrated"
    private const val KEY_MEMORY_ENABLED = "memory_enabled"
    private const val KEY_ALLOW_LOCAL_WEB = "allow_local_web"
    private const val KEY_REASONING_LEVEL = "reasoning_level"
    private const val KEY_REASONING_OPTIONS_PREFIX = "reasoning_options_"
    private const val KEY_MCP_SERVERS_JSON = "mcp_servers_json"

    const val MIN_ACTION_LIMIT = 10
    const val MAX_ACTION_LIMIT = 500
    const val DEFAULT_ACTION_LIMIT = 100

    /** «Безлимит»: агент не ограничен числом шагов. */
    const val UNLIMITED_ACTION_LIMIT = Int.MAX_VALUE

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            migrateLegacyApiKey()
            migrateKeysToEncrypted()
            migrateSearchKeyToPerProvider()
            migrateDeepSeekModel()
            migrateBubbleClose()
            initLanguageFirstLaunch()
        }
        ModelsDevCatalog.init(context.applicationContext)
    }

    val isInitialized: Boolean get() = ::prefs.isInitialized

    /**
     * Старое поведение «крестик выключает навсегда» оставляло bubble_enabled=false
     * у всех, кто закрыл индикатор. В 0.8 крестик скрывает только до следующего
     * запуска, поэтому один раз возвращаем индикатор и даём выключить его снова.
     */
    /** Первый запуск: язык интерфейса из системного; неподдерживаемый → English. */
    private fun initLanguageFirstLaunch() {
        if (prefs.contains(KEY_LANGUAGE)) return
        val sys = java.util.Locale.getDefault().language.lowercase(java.util.Locale.ROOT)
        val selected = if (sys == "ru") AppLanguage.RU else AppLanguage.EN
        prefs.edit().putString(KEY_LANGUAGE, selected.code).apply()
    }

    private fun migrateBubbleClose() {
        if (prefs.getBoolean(KEY_BUBBLE_CLOSE_MIGRATED, false)) return
        prefs.edit()
            .putBoolean(KEY_BUBBLE_ENABLED, true)
            .putBoolean(KEY_BUBBLE_CLOSE_MIGRATED, true)
            .apply()
    }

    /** Плавающий индикатор поверх других приложений. */
    var bubbleEnabled: Boolean
        get() = try {
            if (!isInitialized) true else prefs.getBoolean(KEY_BUBBLE_ENABLED, true)
        } catch (_: Exception) {
            true
        }
        set(value) {
            if (isInitialized) prefs.edit().putBoolean(KEY_BUBBLE_ENABLED, value).apply()
        }

    /** Автоматическое сжатие контекста при подходе к окну модели. */
    var autoCompact: Boolean
        get() = try {
            if (!isInitialized) true else prefs.getBoolean(KEY_AUTO_COMPACT, true)
        } catch (_: Exception) {
            true
        }
        set(value) {
            if (isInitialized) prefs.edit().putBoolean(KEY_AUTO_COMPACT, value).apply()
        }

    var bubbleX: Int
        get() = try {
            if (!isInitialized) -1 else prefs.getInt(KEY_BUBBLE_X, -1)
        } catch (_: Exception) {
            -1
        }
        set(value) {
            if (isInitialized) prefs.edit().putInt(KEY_BUBBLE_X, value).apply()
        }

    var bubbleY: Int
        get() = try {
            if (!isInitialized) -1 else prefs.getInt(KEY_BUBBLE_Y, -1)
        } catch (_: Exception) {
            -1
        }
        set(value) {
            if (isInitialized) prefs.edit().putInt(KEY_BUBBLE_Y, value).apply()
        }

    /** Подмешивать долговременную память в system prompt. */
    var memoryEnabled: Boolean
        get() = try {
            if (!isInitialized) true else prefs.getBoolean(KEY_MEMORY_ENABLED, true)
        } catch (_: Exception) {
            true
        }
        set(value) {
            if (isInitialized) prefs.edit().putBoolean(KEY_MEMORY_ENABLED, value).apply()
        }

    /** Уровень рассуждений для поддерживающих моделей. */
    var reasoningLevel: ReasoningLevel
        get() = try {
            if (!isInitialized) ReasoningLevel.OFF
            else ReasoningLevel.fromId(prefs.getString(KEY_REASONING_LEVEL, "off"))
        } catch (_: Exception) {
            ReasoningLevel.OFF
        }
        set(value) {
            if (isInitialized) prefs.edit().putString(KEY_REASONING_LEVEL, value.id).apply()
        }

    private fun reasoningOptionsKey(providerId: String, model: String): String =
        KEY_REASONING_OPTIONS_PREFIX + providerId + "|" + model

    /** Сохраняет reasoning-опции, полученные из API провайдера (/models). */
    fun setReasoningOptions(providerId: String, model: String, options: ReasoningOptions?) {
        if (!isInitialized || model.isBlank()) return
        val key = reasoningOptionsKey(providerId, model)
        val editor = prefs.edit()
        // Временный «unsupported» из кривого /models не должен навсегда
        // перекрывать каталог models.dev и семейные эвристики.
        if (options == null || !options.supported) {
            editor.remove(key)
        } else {
            editor.putString(key, options.toCompactJson().toString())
        }
        editor.apply()
    }

    fun savedReasoningOptions(providerId: String, model: String): ReasoningOptions? {
        if (!isInitialized || model.isBlank()) return null
        return try {
            ReasoningOptions.parseSaved(
                prefs.getString(reasoningOptionsKey(providerId, model), null),
            )
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Уровни рассуждений конкретной модели: из `/models` провайдера, затем из
     * models.dev, затем семейная эвристика. Для не поддерживающих моделей —
     * только [ReasoningLevel.OFF].
     */
    fun reasoningOptions(provider: ProviderConfig, model: String): ReasoningOptions {
        if (model.isBlank()) return ReasoningOptions.UNSUPPORTED
        savedReasoningOptions(provider.id, model)
            ?.takeIf { it.supported }
            ?.let { return it }
        ModelsDevCatalog.reasoningFor(provider, model)?.let { return it }
        return if (ModelSupport.supportsReasoning(provider, model)) {
            ReasoningOptions.DEFAULT
        } else {
            ReasoningOptions.UNSUPPORTED
        }
    }

    /**
     * Приводит уровень к допустимому для конкретной модели, не перезаписывая
     * глобальную настройку: иначе выбор не-reasoning модели навсегда сбрасывал
     * бы HIGH в OFF при возврате к reasoning-модели.
     */
    fun normalizeReasoningLevel(provider: ProviderConfig, model: String): ReasoningLevel {
        val options = reasoningOptions(provider, model)
        return if (!options.supported) {
            ReasoningLevel.OFF
        } else {
            options.normalize(reasoningLevel)
        }
    }

    /** Признак того, что enc1-конфиг MCP не удалось расшифровать (не сбрасывать молча). */
    @Volatile
    var mcpConfigCorrupted: Boolean = false
        private set

    /** JSON-конфиг MCP-серверов клиента (см. McpConfigCodec). */
    var mcpServersJson: String
        get() = try {
            if (!isInitialized) {
                ""
            } else {
                val stored = prefs.getString(KEY_MCP_SERVERS_JSON, "") ?: ""
                when {
                    stored.isBlank() -> {
                        mcpConfigCorrupted = false
                        ""
                    }
                    SecretCipher.isEncrypted(stored) -> {
                        val decrypted = SecretCipher.decrypt(stored)
                        if (decrypted == null) {
                            mcpConfigCorrupted = true
                            ""
                        } else {
                            mcpConfigCorrupted = false
                            decrypted
                        }
                    }
                    else -> {
                        // Миграция старого открытого JSON с токенами на enc1:.
                        mcpConfigCorrupted = false
                        val migrated = runCatching { SecretCipher.encrypt(stored) }.getOrNull()
                        if (migrated != null) {
                            prefs.edit().putString(KEY_MCP_SERVERS_JSON, migrated).apply()
                        }
                        stored
                    }
                }
            }
        } catch (_: Exception) {
            ""
        }
        set(value) {
            if (!isInitialized) return
            val stored = if (value.isBlank()) {
                ""
            } else {
                runCatching { SecretCipher.encrypt(value) }.getOrDefault(value)
            }
            mcpConfigCorrupted = false
            prefs.edit().putString(KEY_MCP_SERVERS_JSON, stored).apply()
        }

    /** Разрешить webfetch к localhost/LAN (по умолчанию выключено). */
    var allowLocalWeb: Boolean
        get() = try {
            if (!isInitialized) false else prefs.getBoolean(KEY_ALLOW_LOCAL_WEB, false)
        } catch (_: Exception) {
            false
        }
        set(value) {
            if (isInitialized) prefs.edit().putBoolean(KEY_ALLOW_LOCAL_WEB, value).apply()
        }

    var actionLimit: Int
        get() {
            try {
                if (!isInitialized) return DEFAULT_ACTION_LIMIT
                val stored = prefs.getInt(KEY_ACTION_LIMIT, DEFAULT_ACTION_LIMIT)
                if (stored == UNLIMITED_ACTION_LIMIT) return UNLIMITED_ACTION_LIMIT
                return stored.coerceIn(MIN_ACTION_LIMIT, MAX_ACTION_LIMIT)
            } catch (_: Exception) {
                return DEFAULT_ACTION_LIMIT
            }
        }
        set(value) {
            if (!isInitialized) return
            val stored = if (value == UNLIMITED_ACTION_LIMIT) {
                UNLIMITED_ACTION_LIMIT
            } else {
                value.coerceIn(MIN_ACTION_LIMIT, MAX_ACTION_LIMIT)
            }
            prefs.edit()
                .putInt(KEY_ACTION_LIMIT, stored)
                .apply()
        }

    var useRoot: Boolean
        get() {
            try {
                if (!isInitialized) return false
                return prefs.getBoolean(KEY_USE_ROOT, false)
            } catch (_: Exception) {
                return false
            }
        }        set(value) {
            if (!isInitialized) return
            prefs.edit().putBoolean(KEY_USE_ROOT, value).apply()
        }

    /** Инжектить жесты/клавиши через постоянный root-процесс вместо Accessibility. */
    var useRootInput: Boolean
        get() {
            try {
                if (!isInitialized) return false
                return prefs.getBoolean(KEY_USE_ROOT_INPUT, false)
            } catch (_: Exception) {
                return false
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putBoolean(KEY_USE_ROOT_INPUT, value).apply()
        }

    var useShizuku: Boolean
        get() {
            try {
                if (!isInitialized) return false
                return prefs.getBoolean(KEY_USE_SHIZUKU, false)
            } catch (_: Exception) {
                return false
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putBoolean(KEY_USE_SHIZUKU, value).apply()
        }

    /** Use the embedded Debian shell for backend=auto when it is installed. */
    var debianShellDefault: Boolean
        get() {
            try {
                if (!isInitialized) return true
                return prefs.getBoolean(KEY_DEBIAN_SHELL_DEFAULT, true)
            } catch (_: Exception) {
                return true
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putBoolean(KEY_DEBIAN_SHELL_DEFAULT, value).apply()
        }

    /** Allow Debian guest commands to use the root/Shizuku host bridge. */
    var debianUsePrivileges: Boolean
        get() {
            try {
                if (!isInitialized) return true
                return prefs.getBoolean(KEY_DEBIAN_USE_PRIVILEGES, true)
            } catch (_: Exception) {
                return true
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putBoolean(KEY_DEBIAN_USE_PRIVILEGES, value).apply()
        }

    var language: AppLanguage
        get() {
            try {
                if (!isInitialized) return AppLanguage.EN
                return AppLanguage.fromCode(prefs.getString(KEY_LANGUAGE, AppLanguage.EN.code))
            } catch (_: Exception) {
                return AppLanguage.RU
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putString(KEY_LANGUAGE, value.code).apply()
        }

    var searchProvider: SearchProvider
        get() {
            try {
                if (!isInitialized) return SearchProvider.DUCKDUCKGO
                return SearchProvider.fromId(prefs.getString(KEY_SEARCH_PROVIDER, null))
            } catch (_: Exception) {
                return SearchProvider.DUCKDUCKGO
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putString(KEY_SEARCH_PROVIDER, value.id).apply()
        }

    var searchEndpoint: String
        get() {
            try {
                if (!isInitialized) return "http://127.0.0.1:8080"
                return prefs.getString(KEY_SEARCH_ENDPOINT, "http://127.0.0.1:8080")
                    ?: "http://127.0.0.1:8080"
            } catch (_: Exception) {
                return "http://127.0.0.1:8080"
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putString(KEY_SEARCH_ENDPOINT, value.trim()).apply()
        }

    internal fun searchKeySlot(provider: SearchProvider): String =
        KEY_SEARCH_API_KEY_PREFIX + provider.id

    fun searchApiKey(provider: SearchProvider): String {
        try {
            if (!isInitialized) return ""
            val stored = prefs.getString(searchKeySlot(provider), null)
                ?: if (provider == searchProvider) {
                    prefs.getString(KEY_SEARCH_API_KEY, null)
                } else {
                    null
                }
            return SecretCipher.readSecret(stored ?: "")
        } catch (_: Exception) {
            return ""
        }
    }

    fun setSearchApiKey(provider: SearchProvider, value: String) {
        if (!isInitialized) return
        val trimmed = value.trim()
        val stored = if (trimmed.isEmpty()) "" else SecretCipher.storeSecret(trimmed)
        val editor = prefs.edit().putString(searchKeySlot(provider), stored)
        if (provider == searchProvider) editor.remove(KEY_SEARCH_API_KEY)
        editor.apply()
    }

    /** Ключ текущего поискового провайдера (совместимость со старым API). */
    var searchApiKey: String
        get() {
            try {
                if (!isInitialized) return ""
                return searchApiKey(searchProvider)
            } catch (_: Exception) {
                return ""
            }
        }
        set(value) {
            if (!isInitialized) return
            setSearchApiKey(searchProvider, value)
        }

    fun isSearchConfigured(provider: SearchProvider = searchProvider): Boolean = when {
        provider == SearchProvider.DUCKDUCKGO -> true
        provider == SearchProvider.DEEPSEEK -> hasApiKey(LlmProvider.DEEPSEEK)
        provider.needsEndpoint && searchEndpoint.isBlank() -> false
        provider.needsKey && searchApiKey(provider).isBlank() -> false
        else -> true
    }

    var providerId: String
        get() {
            try {
                if (!isInitialized) return LlmProvider.DEEPSEEK.id
                return prefs.getString(KEY_LLM_PROVIDER, null) ?: LlmProvider.DEEPSEEK.id
            } catch (_: Exception) {
                return LlmProvider.DEEPSEEK.id
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putString(KEY_LLM_PROVIDER, value).apply()
        }

    fun providers(): List<ProviderConfig> =
        LlmProvider.entries.map { ProviderConfig.builtIn(it) } + customProviders()

    /** Провайдер подключён: встроенному нужен сохранённый ключ, кастомный уже добавлен пользователем. */
    fun isProviderConfigured(provider: ProviderConfig): Boolean =
        !provider.builtIn || apiKey(provider).isNotBlank()

    fun provider(id: String = providerId): ProviderConfig =
        providers().firstOrNull { it.id == id } ?: ProviderConfig.builtIn(LlmProvider.DEEPSEEK)

    fun activeProvider(): ProviderConfig = provider(providerId)

    fun customProviders(): List<ProviderConfig> {
        try {
            if (!isInitialized) return emptyList()
            val raw = prefs.getString(KEY_CUSTOM_PROVIDERS, null) ?: return emptyList()
            val array = org.json.JSONArray(raw)
            val out = mutableListOf<ProviderConfig>()
            for (i in 0 until array.length()) {
                array.optJSONObject(i)?.let { o ->
                    ProviderConfig.fromJson(o)?.let { out += it }
                }
            }
            return out
        } catch (_: Exception) {
            return emptyList()
        }
    }

    fun saveCustomProvider(provider: ProviderConfig) {
        if (!isInitialized || provider.builtIn) return
        val old = customProviders().firstOrNull { it.id == provider.id }
        val list = customProviders().filter { it.id != provider.id } + provider
        val array = org.json.JSONArray()
        list.forEach { array.put(it.toJson()) }
        val editor = prefs.edit().putString(KEY_CUSTOM_PROVIDERS, array.toString())
        if (old != null && old.baseUrl != provider.baseUrl) {
            prefs.all.keys
                .filter {
                    it.startsWith(KEY_CONTEXT_PREFIX + provider.id + "|") ||
                        it.startsWith(KEY_REASONING_OPTIONS_PREFIX + provider.id + "|")
                }
                .forEach { editor.remove(it) }
        }
        editor.apply()
    }

    fun removeCustomProvider(id: String) {
        if (!isInitialized) return
        val list = customProviders().filter { it.id != id }
        val array = org.json.JSONArray()
        list.forEach { array.put(it.toJson()) }
        val editor = prefs.edit()
            .putString(KEY_CUSTOM_PROVIDERS, array.toString())
            .remove(KEY_API_KEY_PREFIX + id)
            .remove(KEY_MODEL_PREFIX + id)
            .remove(KEY_MODELS_PREFIX + id)
            .remove(KEY_MODELS_FETCHED_PREFIX + id)
            .remove(KEY_TOKEN_RATIO_PREFIX + id)
        prefs.all.keys
            .filter {
                it.startsWith(KEY_CONTEXT_PREFIX + id + "|") ||
                    it.startsWith(KEY_REASONING_OPTIONS_PREFIX + id + "|")
            }
            .forEach { editor.remove(it) }
        if (providerId == id) {
            editor.putString(KEY_LLM_PROVIDER, LlmProvider.DEEPSEEK.id)
        }
        editor.apply()
    }

    fun models(providerId: String): List<String> {
        try {
            if (!isInitialized) return emptyList()
            val raw = prefs.getString(KEY_MODELS_PREFIX + providerId, null)
                ?: return emptyList()
            val array = org.json.JSONArray(raw)
            val out = ArrayList<String>()
            for (i in 0 until array.length()) {
                val id = array.optString(i).trim()
                if (id.isNotEmpty()) out += id
            }
            return out
        } catch (_: Exception) {
            return emptyList()
        }
    }

    fun setModels(providerId: String, models: List<String>): Boolean {
        if (!isInitialized) return false
        val cleaned = models.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (cleaned.isEmpty()) return false
        val array = org.json.JSONArray()
        cleaned.forEach { array.put(it) }
        prefs.edit()
            .putString(KEY_MODELS_PREFIX + providerId, array.toString())
            .putLong(KEY_MODELS_FETCHED_PREFIX + providerId, System.currentTimeMillis())
            .apply()
        return true
    }

    /** Размер окна модели, полученный из `/models`; 0 — неизвестен. */
    fun contextWindow(providerId: String, model: String): Int {
        if (!isInitialized) return 0
        val key = contextKey(providerId, model)
        return prefs.getInt(key, 0)
    }

    fun setContextWindow(providerId: String, model: String, tokens: Int) {
        if (!isInitialized) return
        if (tokens !in ContextWindow.MIN_SERVER_TOKENS..ContextWindow.MAX_TOKENS) return
        prefs.edit().putInt(contextKey(providerId, model), tokens).apply()
    }

    fun clearContextWindow(providerId: String) {
        if (!isInitialized) return
        val prefix = KEY_CONTEXT_PREFIX + providerId + "|"
        val editor = prefs.edit()
        prefs.all.keys
            .filter { it.startsWith(prefix) }
            .forEach { editor.remove(it) }
        editor.apply()
    }

    private fun contextKey(providerId: String, model: String): String =
        KEY_CONTEXT_PREFIX + providerId + "|" + model.trim()

    /** Коэффициент «реальные токены / локальная оценка» для провайдера. */
    fun tokenRatio(providerId: String): Float {
        if (!isInitialized) return 1f
        return prefs.getFloat(KEY_TOKEN_RATIO_PREFIX + providerId, 1f)
    }

    fun setTokenRatio(providerId: String, value: Float) {
        if (!isInitialized) return
        val safe = value.coerceIn(0.5f, 3f)
        prefs.edit().putFloat(KEY_TOKEN_RATIO_PREFIX + providerId, safe).apply()
    }

    fun modelsFetchedAt(providerId: String): Long {
        if (!isInitialized) return 0L
        return prefs.getLong(KEY_MODELS_FETCHED_PREFIX + providerId, 0L)
    }

    fun shouldRefreshModels(
        providerId: String,
        ttlMs: Long = ModelCachePolicy.DEFAULT_TTL_MS,
    ): Boolean = ModelCachePolicy.shouldRefresh(
        fetchedAt = modelsFetchedAt(providerId),
        hasModels = models(providerId).isNotEmpty(),
        ttlMs = ttlMs,
    )

    /** Помечает кэш моделей устаревшим, не удаляя последний удачный список. */
    fun markModelsStale(providerId: String) {
        if (!isInitialized) return
        prefs.edit().remove(KEY_MODELS_FETCHED_PREFIX + providerId).apply()
    }

    /** Полностью сбрасывает список моделей (например, при смене baseUrl). */
    fun clearModels(providerId: String) {
        if (!isInitialized) return
        prefs.edit()
            .remove(KEY_MODELS_PREFIX + providerId)
            .remove(KEY_MODELS_FETCHED_PREFIX + providerId)
            .apply()
    }

    fun apiKey(provider: ProviderConfig): String = apiKey(provider.id)

    fun apiKey(provider: LlmProvider): String = apiKey(provider.id)

    fun apiKey(id: String): String {
        try {
            if (!isInitialized) return ""
            return SecretCipher.readSecret(
                prefs.getString(KEY_API_KEY_PREFIX + id, "") ?: "",
            )
        } catch (_: Exception) {
            return ""
        }
    }

    /** Сохранённый enc1:-ключ есть, но не расшифровывается. */
    fun isApiKeyCorrupted(id: String): Boolean {
        if (!isInitialized) return false
        return try {
            SecretCipher.isCorrupted(prefs.getString(KEY_API_KEY_PREFIX + id, null))
        } catch (_: Exception) {
            false
        }
    }

    fun setApiKey(provider: ProviderConfig, value: String) = setApiKey(provider.id, value)

    fun setApiKey(provider: LlmProvider, value: String) = setApiKey(provider.id, value)

    fun setApiKey(id: String, value: String) {
        if (!isInitialized) return
        val trimmed = value.trim()
        val old = apiKey(id)
        val stored = if (trimmed.isEmpty()) "" else SecretCipher.storeSecret(trimmed)
        val editor = prefs.edit().putString(KEY_API_KEY_PREFIX + id, stored)
        if (old != trimmed) {
            editor.remove(KEY_MODELS_FETCHED_PREFIX + id)
        }
        editor.apply()
    }

    fun model(provider: ProviderConfig): String = model(provider.id)

    fun model(provider: LlmProvider): String = model(provider.id)

    fun model(id: String, fallback: String = ""): String {
        try {
            if (!isInitialized) return fallback
            val saved = prefs.getString(KEY_MODEL_PREFIX + id, "") ?: ""
            return saved.ifBlank { fallback }
        } catch (_: Exception) {
            return fallback
        }
    }

    fun setModel(provider: ProviderConfig, value: String) = setModel(provider.id, value)

    fun setModel(provider: LlmProvider, value: String) = setModel(provider.id, value)

    fun setModel(id: String, value: String) {
        if (!isInitialized) return
        val trimmed = value.trim()
        val editor = prefs.edit()
        if (trimmed.isBlank()) {
            editor.remove(KEY_MODEL_PREFIX + id)
        } else {
            editor.putString(KEY_MODEL_PREFIX + id, trimmed)
        }
        editor.apply()
    }

    fun hasApiKey(provider: ProviderConfig): Boolean = apiKey(provider).isNotBlank()

    fun hasApiKey(provider: LlmProvider): Boolean = apiKey(provider).isNotBlank()

    fun hasApiKey(id: String): Boolean = apiKey(id).isNotBlank()

    /** Переводит старые открытые API-ключи из prefs в шифрованные (Keystore AES-GCM). */
    private fun migrateKeysToEncrypted() {
        try {
            val editor = prefs.edit()
            var changed = false
            for ((key, value) in prefs.all) {
                if (value !is String || value.isEmpty()) continue
                val secretSlot = key.startsWith(KEY_API_KEY_PREFIX) ||
                    key == KEY_SEARCH_API_KEY ||
                    key.startsWith(KEY_SEARCH_API_KEY_PREFIX)
                if (!secretSlot) continue
                if (SecretCipher.isEncrypted(value)) continue
                try {
                    editor.putString(key, SecretCipher.encrypt(value))
                    changed = true
                } catch (e: Exception) {
                    Log.w("LLDroid", "key encryption migration failed: $key ${e.message}")
                }
            }
            if (changed) editor.apply()
        } catch (e: Exception) {
            Log.w("LLDroid", "key encryption migration error: ${e.message}")
        }
    }

    /** Старый единый search_api_key переносим в слот текущего провайдера. */
    private fun migrateSearchKeyToPerProvider() {
        try {
            val legacy = prefs.getString(KEY_SEARCH_API_KEY, null)
            if (legacy.isNullOrEmpty()) return
            val slot = searchKeySlot(searchProvider)
            val editor = prefs.edit().remove(KEY_SEARCH_API_KEY)
            if (!prefs.contains(slot)) editor.putString(slot, legacy)
            editor.apply()
        } catch (_: Exception) {
            // Битые prefs не должны ронять запуск.
        }
    }

    /** Переносит ключ из старой версии настроек в слот DeepSeek. */
    private fun migrateLegacyApiKey() {
        try {
            val legacy = prefs.getString(KEY_LEGACY_API_KEY, null)
            if (legacy.isNullOrBlank()) return
            val target = KEY_API_KEY_PREFIX + LlmProvider.DEEPSEEK.id
            val editor = prefs.edit().remove(KEY_LEGACY_API_KEY)
            if (!prefs.contains(target)) {
                editor.putString(target, legacy.trim())
                    .putString(KEY_LLM_PROVIDER, LlmProvider.DEEPSEEK.id)
            }
            editor.apply()
        } catch (_: Exception) {
            // Битые prefs не должны ронять приложение.
        }
    }

    /** Переводит устаревшие ID DeepSeek на актуальный Flash с поддержкой зрения. */
    private fun migrateDeepSeekModel() {
        try {
            val key = KEY_MODEL_PREFIX + LlmProvider.DEEPSEEK.id
            val current = prefs.getString(key, null) ?: return
            val migrated = ModelSupport.migrateDeepSeek(current)
            if (migrated != current) {
                prefs.edit().putString(key, migrated).apply()
            }
        } catch (_: Exception) {
            // Миграция не должна ронять запуск.
        }
    }
}

/**
 * Шкала слайдера «Лимит действий»: 10..500 шагом 10, ровно 50 позиций.
 * «Безлимит» — отдельный переключатель и в шкалу не входит.
 *
 * Чистые функции без Android-зависимостей, чтобы их можно было покрыть JVM-тестами.
 */
object ActionLimitScale {
    const val STEP = 10

    /** Количество позиций шкалы: 10, 20, ..., 500. */
    const val POSITIONS =
        (SettingsManager.MAX_ACTION_LIMIT - SettingsManager.MIN_ACTION_LIMIT) / STEP + 1

    /** Индекс последней позиции (500). */
    const val MAX_INDEX = POSITIONS - 1

    /** Индекс позиции для сохранённого лимита; «Безлимит» — последняя позиция. */
    fun indexForLimit(limit: Int): Int {
        if (limit == SettingsManager.UNLIMITED_ACTION_LIMIT) return MAX_INDEX
        val clamped = limit.coerceIn(
            SettingsManager.MIN_ACTION_LIMIT,
            SettingsManager.MAX_ACTION_LIMIT,
        )
        return ((clamped - SettingsManager.MIN_ACTION_LIMIT) / STEP).coerceIn(0, MAX_INDEX)
    }

    /** Лимит для индекса шкалы: 0 → 10, 49 → 500. */
    fun limitForIndex(index: Int): Int =
        SettingsManager.MIN_ACTION_LIMIT + index.coerceIn(0, MAX_INDEX) * STEP
}

