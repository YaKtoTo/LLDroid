package com.lldroid.agent

import android.content.Context
import android.content.SharedPreferences

object SettingsManager {
    private const val PREFS_NAME = "lldroid_settings"
    private const val KEY_VISION_MODE = "vision_mode"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    var visionMode: VisionMode
        get() = try {
            VisionMode.valueOf(prefs.getString(KEY_VISION_MODE, VisionMode.A11Y.name)!!)
        } catch (_: Exception) {
            VisionMode.A11Y
        }
        set(value) {
            prefs.edit().putString(KEY_VISION_MODE, value.name).apply()
        }
}
