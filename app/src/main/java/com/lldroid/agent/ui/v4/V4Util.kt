package com.lldroid.agent.ui.v4

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import com.lldroid.agent.AppText
import com.lldroid.agent.Attachment
import com.lldroid.agent.ChatMessage
import java.io.File
import java.util.UUID

internal fun v4FormatTokens(n: Int): String = when {
    n >= 1_000_000 -> {
        if (n % 1_000_000 == 0) {
            "${n / 1_000_000}M"
        } else {
            val m = String.format(java.util.Locale.US, "%.2f", n / 1_000_000.0)
                .trimEnd('0')
                .trimEnd('.')
            "${m}M"
        }
    }
    n >= 10_000 -> "${n / 1000}k"
    n >= 1_000 -> String.format(java.util.Locale.US, "%.1fk", n / 1000f)
    else -> n.toString()
}

internal fun v4FormatBytes(bytes: Long): String = when {
    bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
    bytes >= 1_000 -> "%.1f KB".format(bytes / 1_000.0)
    else -> "$bytes B"
}

internal fun v4CountLabel(
    count: Int,
    ruOne: String,
    ruFew: String,
    ruMany: String,
    enOne: String,
    enMany: String,
): String = if (AppText.isRu) {
    "$count " + AppText.pluralRu(count, ruOne, ruFew, ruMany)
} else {
    "$count " + if (count == 1) enOne else enMany
}

internal fun v4ReasoningLabel(level: com.lldroid.agent.ReasoningLevel): String {
    if (AppText.isRu) return level.label
    return when (level.id.lowercase(java.util.Locale.ROOT)) {
        "off", "none", "disabled" -> "Off"
        "on", "enabled" -> "On"
        "minimal" -> "Minimal"
        "low" -> "Low"
        "medium" -> "Medium"
        "high" -> "High"
        "xhigh" -> "Very high"
        "max" -> "Max"
        "fast" -> "Fast"
        "long" -> "Long"
        "short" -> "Short"
        else -> level.label.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(java.util.Locale.ROOT) else ch.toString()
        }
    }
}

internal fun v4ContextKindLabel(kind: String): String = when (kind) {
    "system" -> AppText.t("Системный промпт")
    "memory" -> AppText.t("Память")
    "skills" -> AppText.t("Скиллы")
    "mcp" -> "MCP"
    "checkpoint" -> AppText.t("Чекпойнт")
    "goal" -> AppText.t("Цель")
    "history_user" -> AppText.t("История · пользователь")
    "history_assistant" -> AppText.t("История · агент")
    "observation" -> AppText.t("Экран / наблюдение")
    "assistant" -> AppText.t("Ответ модели")
    "tool" -> AppText.t("Результат инструмента")
    else -> AppText.t("Сообщение")
}

internal fun v4DayBucket(ts: Long): Int {
    if (ts <= 0L) return 2
    val d = java.time.Instant.ofEpochMilli(ts)
        .atZone(java.time.ZoneId.systemDefault())
        .toLocalDate()
    val today = java.time.LocalDate.now()
    return when (d) {
        today -> 0
        today.minusDays(1) -> 1
        else -> 2
    }
}

internal fun v4ChatTimeLabel(ts: Long): String {
    if (ts <= 0L) return ""
    val zdt = java.time.Instant.ofEpochMilli(ts)
        .atZone(java.time.ZoneId.systemDefault())
    return when (v4DayBucket(ts)) {
        0 -> java.time.format.DateTimeFormatter.ofPattern("HH:mm").format(zdt)
        1 -> AppText.t("Вчера")
        else -> java.time.format.DateTimeFormatter.ofPattern("dd.MM.yy").format(zdt)
    }
}

internal fun v4ClockTime(ts: Long): String {
    if (ts <= 0L) return ""
    return java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
        .format(java.util.Date(ts))
}

internal fun v4DecodeAttachment(path: String, maxDimension: Int = 1024): android.graphics.Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDimension) {
            sample *= 2
        }
        BitmapFactory.decodeFile(
            path,
            BitmapFactory.Options().apply { inSampleSize = sample },
        )
    } catch (_: Exception) {
        null
    }
}

internal fun v4CopyAttachment(context: Context, uri: Uri): Attachment? {
    val resolver = context.contentResolver
    val mime = resolver.getType(uri) ?: "application/octet-stream"
    var name = "file"
    try {
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getString(0) ?: name
            }
        }
    } catch (_: Exception) {
    }
    val safe = name.replace(Regex("[^\\p{L}\\p{N}._-]"), "_").take(80).ifBlank { "file" }
    val dir = File(context.filesDir, "attachments").apply { mkdirs() }
    val dest = File(dir, "${UUID.randomUUID()}_$safe")
    return try {
        resolver.openInputStream(uri)?.use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        } ?: return null
        if (dest.length() > 25_000_000L) {
            dest.delete()
            null
        } else {
            Attachment(dest.absolutePath, name, mime, dest.length())
        }
    } catch (_: Exception) {
        dest.delete()
        null
    }
}

internal fun v4SharePlainText(context: Context, subject: String, text: String) {
    if (text.isBlank()) return
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, subject)
        putExtra(Intent.EXTRA_TEXT, text)
    }
    context.startActivity(Intent.createChooser(send, AppText.t("Поделиться")))
}

internal fun v4CopyMessage(context: Context, msg: ChatMessage) {
    val text = msg.plainText()
    if (text.isBlank()) return
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    clipboard.setPrimaryClip(ClipData.newPlainText("LLDroid", text))
    Toast.makeText(context, AppText.t("Скопировано"), Toast.LENGTH_SHORT).show()
}
