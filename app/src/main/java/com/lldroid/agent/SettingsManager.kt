package com.lldroid.agent

import android.content.Context
import android.content.SharedPreferences

object SettingsManager {
    private const val PREFS_NAME = "lldroid_settings"
    private const val KEY_VISION_MODE = "vision_mode"
    private const val KEY_ACTION_LIMIT = "action_limit"
    private const val KEY_USE_ROOT = "use_root"
    private const val KEY_USE_SHIZUKU = "use_shizuku"
    private const val KEY_API_KEY = "api_key"

    const val MIN_ACTION_LIMIT = 10
    const val MAX_ACTION_LIMIT = 500
    const val DEFAULT_ACTION_LIMIT = 100

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (!::prefs.isInitialized) {
            prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }
    }

    val isInitialized: Boolean get() = ::prefs.isInitialized

    var visionMode: VisionMode
        get() {
            try {
                if (!isInitialized) return VisionMode.A11Y
                val name = prefs.getString(KEY_VISION_MODE, VisionMode.A11Y.name)
                    ?: return VisionMode.A11Y
                val mode = VisionMode.valueOf(name)
                // Нереализованные режимы больше не выбираемы — откатываемся на A11Y.
                return if (mode == VisionMode.SHIZUKU || mode == VisionMode.VISION_LLM) {
                    VisionMode.A11Y
                } else {
                    mode
                }
            } catch (_: Exception) {
                return VisionMode.A11Y
            }
        }
        set(value) {
            prefs.edit().putString(KEY_VISION_MODE, value.name).apply()
        }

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
        }
        set(value) {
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

    var apiKey: String
        get() {
            try {
                if (!isInitialized) return ""
                return prefs.getString(KEY_API_KEY, "") ?: ""
            } catch (_: Exception) {
                return ""
            }
        }
        set(value) {
            if (!isInitialized) return
            prefs.edit().putString(KEY_API_KEY, value.trim()).apply()
        }
}
