package com.lldroid.agent

import android.content.Context
import android.content.SharedPreferences

object SettingsManager {
    private const val PREFS_NAME = "lldroid_settings"
    private const val KEY_ACTION_LIMIT = "action_limit"
    private const val KEY_USE_ROOT = "use_root"
    private const val KEY_USE_SHIZUKU = "use_shizuku"
    private const val KEY_LLM_PROVIDER = "llm_provider"
    private const val KEY_API_KEY_PREFIX = "api_key_"
    private const val KEY_MODEL_PREFIX = "model_"
    private const val KEY_LEGACY_API_KEY = "api_key"
    private const val KEY_LANGUAGE = "app_language"
    private const val KEY_SEARCH_PROVIDER = "search_provider"
    private const val KEY_SEARCH_ENDPOINT = "search_endpoint"
    private const val KEY_SEARCH_API_KEY = "search_api_key"

    const val MIN_ACTION_LIMIT = 10
    const val MAX_ACTION_LIMIT = 500
    const val DEFAULT_ACTION_LIMIT = 100

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            migrateLegacyApiKey()
        }
    }

    val isInitialized: Boolean get() = ::prefs.isInitialized

    var actionLimit: Int
        get() {
            try {
                if (!isInitialized) return DEFAULT_ACTION_LIMIT
                return prefs.getInt(KEY_ACTION_LIMIT, DEFAULT_ACTION_LIMIT)
                    .coerceIn(MIN_ACTION_LIMIT, MAX_ACTION_LIMIT)
            } catch (_: Exception) {
                return DEFAULT_ACTION_LIMIT
            }
        }
        set(value) {
            prefs.edit()
                .putInt(KEY_ACTION_LIMIT, value.coerceIn(MIN_ACTION_LIMIT, MAX_ACTION_LIMIT))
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

    var language: AppLanguage
        get() {
            try {
                if (!isInitialized) return AppLanguage.RU
                return AppLanguage.fromCode(prefs.getString(KEY_LANGUAGE, AppLanguage.RU.code))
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

    var searchApiKey: String
        get() {
            try {
                if (!isInitialized) return ""
                return prefs.getString(KEY_SEARCH_API_KEY, "") ?: ""
            } catch (_: Exception) {
                return ""
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putString(KEY_SEARCH_API_KEY, value.trim()).apply()
        }

    fun isSearchConfigured(provider: SearchProvider = searchProvider): Boolean = when {
        provider == SearchProvider.DUCKDUCKGO -> true
        provider == SearchProvider.DEEPSEEK -> hasApiKey(LlmProvider.DEEPSEEK)
        provider.needsEndpoint && searchEndpoint.isBlank() -> false
        provider.needsKey && searchApiKey.isBlank() -> false
        else -> true
    }

    var llmProvider: LlmProvider
        get() {
            try {
                if (!isInitialized) return LlmProvider.DEEPSEEK
                return LlmProvider.fromId(prefs.getString(KEY_LLM_PROVIDER, null))
            } catch (_: Exception) {
                return LlmProvider.DEEPSEEK
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putString(KEY_LLM_PROVIDER, value.id).apply()
        }

    fun apiKey(provider: LlmProvider): String {
        try {
            if (!isInitialized) return ""
            return prefs.getString(KEY_API_KEY_PREFIX + provider.id, "") ?: ""
        } catch (_: Exception) {
            return ""
        }
    }

    fun setApiKey(provider: LlmProvider, value: String) {
        if (!isInitialized) return
        prefs.edit().putString(KEY_API_KEY_PREFIX + provider.id, value.trim()).apply()
    }

    fun model(provider: LlmProvider): String {
        try {
            if (!isInitialized) return provider.defaultModel
            val saved = prefs.getString(KEY_MODEL_PREFIX + provider.id, "") ?: ""
            return saved.ifBlank { provider.defaultModel }
        } catch (_: Exception) {
            return provider.defaultModel
        }
    }

    fun setModel(provider: LlmProvider, value: String) {
        if (!isInitialized) return
        val trimmed = value.trim()
        val editor = prefs.edit()
        if (trimmed.isBlank()) {
            editor.remove(KEY_MODEL_PREFIX + provider.id)
        } else {
            editor.putString(KEY_MODEL_PREFIX + provider.id, trimmed)
        }
        editor.apply()
    }

    fun hasApiKey(provider: LlmProvider): Boolean = apiKey(provider).isNotBlank()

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
}
