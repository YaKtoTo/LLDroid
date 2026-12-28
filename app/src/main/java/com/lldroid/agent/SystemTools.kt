package com.lldroid.agent

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Безопасные системные действия без root: панели, глобальные действия,
 * громкость, яркость, открытие ссылок и share sheet.
 */
object SystemTools {
    fun perform(kind: String, params: org.json.JSONObject): String {
        val srv = LldroidAccessibilityService.instance ?: return "ERROR: service unavailable"
        return when (kind.lowercase()) {
            "notifications" -> global(srv, AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS)
            "quick_settings", "quick_settings_panel" ->
                global(srv, AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS)
            "power_dialog" -> global(srv, AccessibilityService.GLOBAL_ACTION_POWER_DIALOG)
            "lock_screen" -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                    "ERROR: lock screen needs Android 9+"
                } else {
                    global(srv, AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
                }
            }
            "split_screen" -> {
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
                    "ERROR: split screen needs Android 12+"
                } else {
                    global(srv, AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                }
            }
            "settings", "open_settings" -> openSettings(srv, params.optString("panel"))
            "open_url" -> openUrl(srv, params.optString("url"))
            "share", "share_text" -> shareText(srv, params.optString("text"))
            "volume_up" -> volume(srv, AudioManager.ADJUST_RAISE)
            "volume_down" -> volume(srv, AudioManager.ADJUST_LOWER)
            "mute" -> setMute(srv, true)
            "unmute" -> setMute(srv, false)
            "brightness" -> setBrightness(srv, params.optInt("value", -1))
            else -> "ERROR: unknown system kind '$kind'"
        }
    }

    private fun global(srv: AccessibilityService, action: Int): String =
        if (srv.performGlobalAction(action)) {
            "OK: global action $action"
        } else {
            "ERROR: global action $action rejected"
        }

    private fun openSettings(ctx: Context, panel: String): String {
        val intent = when (panel.lowercase()) {
            "wifi", "wi-fi" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Intent(Settings.Panel.ACTION_WIFI)
                } else {
                    Intent(Settings.ACTION_WIFI_SETTINGS)
                }
            }
            "internet", "network" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)
            } else {
                Intent(Settings.ACTION_WIRELESS_SETTINGS)
            }
            "volume" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                Intent(Settings.Panel.ACTION_VOLUME)
            } else {
                Intent(Settings.ACTION_SOUND_SETTINGS)
            }
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "display" -> Intent(Settings.ACTION_DISPLAY_SETTINGS)
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "battery" -> Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS)
            "apps", "applications" -> Intent(Settings.ACTION_APPLICATION_SETTINGS)
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "notifications" -> Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            "", "root", "settings", "home" -> Intent(Settings.ACTION_SETTINGS)
            else -> return "ERROR: unknown settings panel '$panel' " +
                "(wifi, internet, volume, bluetooth, display, sound, battery, " +
                "apps, accessibility, location, notifications)"
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent)
            "OK: opened settings ${panel.ifBlank { "root" }}"
        } catch (e: Exception) {
            "ERROR: cannot open settings: ${e.message}"
        }
    }

    private fun openUrl(ctx: Context, raw: String): String {
        val uri = Uri.parse(raw.trim())
        if (uri.scheme != "http" && uri.scheme != "https") {
            return "ERROR: only http/https URLs"
        }
        return try {
            ctx.startActivity(
                Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            "OK: opened ${uri.host}"
        } catch (e: Exception) {
            "ERROR: cannot open URL: ${e.message}"
        }
    }

    private fun shareText(ctx: Context, text: String): String {
        if (text.isBlank()) return "ERROR: text is empty"
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(send, AppText.t("Поделиться")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            ctx.startActivity(chooser)
            "OK: share sheet opened"
        } catch (e: Exception) {
            "ERROR: cannot share: ${e.message}"
        }
    }

    private fun volume(ctx: Context, direction: Int): String {
        val am = ctx.getSystemService(AudioManager::class.java)
            ?: return "ERROR: audio manager unavailable"
        return try {
            am.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI)
            "OK: music volume ${am.getStreamVolume(AudioManager.STREAM_MUSIC)}"
        } catch (e: Exception) {
            "ERROR: volume failed: ${e.message}"
        }
    }

    private fun setMute(ctx: Context, mute: Boolean): String {
        val am = ctx.getSystemService(AudioManager::class.java)
            ?: return "ERROR: audio manager unavailable"
        return try {
            am.adjustStreamVolume(
                AudioManager.STREAM_MUSIC,
                if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
                AudioManager.FLAG_SHOW_UI,
            )
            "OK: music ${if (mute) "muted" else "unmuted"}"
        } catch (e: Exception) {
            "ERROR: mute failed: ${e.message}"
        }
    }

    private fun setBrightness(ctx: Context, value: Int): String {
        if (value !in 0..100) return "ERROR: brightness must be 0..100"
        if (!Settings.System.canWrite(ctx)) {
            return "ERROR: grant WRITE_SETTINGS via request_permission(kind=write_settings)"
        }
        val raw = (value * 255 / 100).coerceIn(0, 255)
        return try {
            // Manual mode is required, otherwise the system auto-brightness
            // overrides the written value immediately.
            val modeOk = Settings.System.putInt(
                ctx.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS_MODE,
                Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
            )
            if (!modeOk) return "ERROR: cannot switch brightness to manual mode"
            val ok = Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, raw)
            if (!ok) return "ERROR: brightness write was rejected"
            val actual = Settings.System.getInt(
                ctx.contentResolver,
                Settings.System.SCREEN_BRIGHTNESS,
                raw,
            )
            "OK: brightness ${actual * 100 / 255}% (manual mode)"
        } catch (e: Exception) {
            "ERROR: brightness failed: ${e.message}"
        }
    }
}
