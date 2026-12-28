package com.lldroid.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/** Небольшие системные инструменты, которым не нужен отдельный слой. */
object DeviceTools {
    fun clipboardGet(): String {
        val ctx = LldroidAccessibilityService.instance ?: return "ERROR: service unavailable"
        return try {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
                ?: return "ERROR: clipboard unavailable"
            if (!cm.hasPrimaryClip()) return "(clipboard is empty)"
            val clip = cm.primaryClip ?: return "(clipboard is empty)"
            if (clip.itemCount == 0) return "(clipboard is empty)"
            val text = clip.getItemAt(0).coerceToText(ctx)?.toString().orEmpty()
            if (text.isBlank()) "(clipboard has no text)" else text.take(20_000)
        } catch (e: Exception) {
            "ERROR: clipboard read failed: ${e.message}. Android 10+ may block background reads."
        }
    }

    fun clipboardSet(text: String): String {
        if (text.isBlank()) return "ERROR: text is empty"
        val ctx = LldroidAccessibilityService.instance ?: return "ERROR: service unavailable"
        return try {
            val cm = ctx.getSystemService(ClipboardManager::class.java)
                ?: return "ERROR: clipboard unavailable"
            cm.setPrimaryClip(ClipData.newPlainText("LLDroid", text))
            "Copied ${text.length} chars to clipboard"
        } catch (e: Exception) {
            "ERROR: clipboard write failed: ${e.message}"
        }
    }

    fun openPermission(kind: String): String {
        val ctx = LldroidAccessibilityService.instance ?: return "ERROR: service unavailable"
        val intent = when (kind.lowercase()) {
            "files", "all_files", "storage" -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    Intent(
                        Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                        Uri.parse("package:${ctx.packageName}"),
                    )
                } else {
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${ctx.packageName}"),
                    )
                }
            }
            "accessibility", "a11y" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "overlay", "bubble" -> {
                if (LldroidAccessibilityService.instance != null) {
                    return "Accessibility service is running; overlay uses TYPE_ACCESSIBILITY_OVERLAY, no extra permission is needed."
                }
                Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            }
            "write_settings", "brightness" -> Intent(
                Settings.ACTION_MANAGE_WRITE_SETTINGS,
                Uri.parse("package:${ctx.packageName}"),
            )
            "notifications", "notification" -> Intent(
                Settings.ACTION_APP_NOTIFICATION_SETTINGS,
            ).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName)
            else -> return "ERROR: unknown permission '$kind' (files, accessibility, overlay, notifications)"
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try {
            ctx.startActivity(intent)
            "Opened $kind settings. The user must confirm; the app cannot grant it silently."
        } catch (e: Exception) {
            "ERROR: cannot open $kind settings: ${e.message}"
        }
    }

    /** Проверка, что сервис доступности жив. */
    fun serviceReady(): Boolean = LldroidAccessibilityService.instance != null
}
