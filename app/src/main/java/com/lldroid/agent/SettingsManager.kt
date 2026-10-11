package com.lldroid.agent

import android.content.Context
import android.content.SharedPreferences

object SettingsManager {
    private const val PREFS_NAME = "lldroid_settings"
    private const val KEY_VISION_MODE = "vision_mode"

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
                return VisionMode.valueOf(prefs.getString(KEY_VISION_MODE, VisionMode.A11Y.name)!!)
            } catch (_: Exception) {
                return VisionMode.A11Y
            }
        }
        set(value) {
            prefs.edit().putString(KEY_VISION_MODE, value.name).apply()
        }
}
