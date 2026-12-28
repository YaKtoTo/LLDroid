package com.lldroid.agent

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

const val CLIPBOARD_PREVIEW_LENGTH = 120

data class ClipboardEntry(
    val id: Long,
    val text: String,
    val createdAt: Long,
    val pinned: Boolean = false,
    val redacted: Boolean = false,
    val source: String = "",
) {
    val preview: String
        get() = text.replace(Regex("\\s+"), " ").trim().take(CLIPBOARD_PREVIEW_LENGTH)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("text", text)
        .put("preview", preview)
        .put("created_at", createdAt)
        .put("pinned", pinned)
        .put("redacted", redacted)
        .put("source", source)
}

/**
 * История буфера обмена: лимит, дедупликация, pinned, поиск, очистка,
 * редакция секретов перед сохранением.
 */
class ClipboardHistory(
    val limit: Int = 50,
    val maxEntryLength: Int = 20_000,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    init {
        require(limit > 0) { "limit must be positive" }
        require(maxEntryLength > 0) { "maxEntryLength must be positive" }
    }

    private val items = mutableListOf<ClipboardEntry>()
    private var nextId = 1L
    private val lock = Any()

    /**
     * Добавляет текст в историю. Пустой текст игнорируется.
     * Секреты редактируются, дубликат поднимается наверх с сохранением id/pinned.
     */
    fun add(
        rawText: String,
        source: String = "",
        createdAt: Long = clock(),
    ): ClipboardEntry? = synchronized(lock) {
        if (rawText.isBlank()) return null
        val redacted = SecretRedactor.redact(rawText)
        val trimmed = redacted.trim()
        val stored = if (trimmed.length <= maxEntryLength) {
            trimmed
        } else {
            // Не разрезаем суррогатную пару при обрезке.
            var end = 0
            while (end < trimmed.length) {
                val cp = trimmed.codePointAt(end)
                val next = end + Character.charCount(cp)
                if (next > maxEntryLength) break
                end = next
            }
            trimmed.substring(0, end)
        }
        if (stored.isEmpty()) return null
        val wasRedacted = redacted != rawText
        val cleanSource = source.trim()

        val existingIndex = items.indexOfFirst { it.text == stored }
        if (existingIndex >= 0) {
            val existing = items.removeAt(existingIndex)
            val updated = existing.copy(
                createdAt = createdAt,
                pinned = existing.pinned,
                redacted = existing.redacted || wasRedacted,
                source = cleanSource.ifEmpty { existing.source },
            )
            items.add(0, updated)
            return updated
        }

        val entry = ClipboardEntry(
            id = nextId++,
            text = stored,
            createdAt = createdAt,
            pinned = false,
            redacted = wasRedacted,
            source = cleanSource,
        )
        items.add(0, entry)
        trimToLimit()
        entry
    }

    /** Список записей: по умолчанию закреплённые сверху, внутри — новые сверху. */
    fun entries(pinnedFirst: Boolean = true): List<ClipboardEntry> = synchronized(lock) {
        if (!pinnedFirst) {
            items.toList()
        } else {
            items.filter { it.pinned } + items.filterNot { it.pinned }
        }
    }

    fun list(pinnedFirst: Boolean = true): List<ClipboardEntry> = entries(pinnedFirst)

    /** Поиск по тексту и источнику, без учёта регистра. */
    fun search(query: String, pinnedOnly: Boolean = false): List<ClipboardEntry> = synchronized(lock) {
        val base = if (pinnedOnly) {
            items.filter { it.pinned }
        } else {
            items.filter { it.pinned } + items.filterNot { it.pinned }
        }
        val q = query.trim()
        if (q.isEmpty()) return base
        base.filter {
            it.text.contains(q, ignoreCase = true) ||
                it.source.contains(q, ignoreCase = true)
        }
    }

    fun get(id: Long): ClipboardEntry? = synchronized(lock) {
        items.firstOrNull { it.id == id }
    }

    fun setPinned(id: Long, pinned: Boolean): ClipboardEntry? = synchronized(lock) {
        val index = items.indexOfFirst { it.id == id }
        if (index < 0) return null
        val updated = items[index].copy(pinned = pinned)
        items[index] = updated
        updated
    }

    fun togglePin(id: Long): ClipboardEntry? = synchronized(lock) {
        val current = items.firstOrNull { it.id == id } ?: return null
        setPinned(id, !current.pinned)
    }

    fun remove(id: Long): Boolean = synchronized(lock) {
        items.removeAll { it.id == id }
    }

    /** Очищает историю. keepPinned=true оставляет закреплённые записи. */
    fun clear(keepPinned: Boolean = false): Int = synchronized(lock) {
        val before = items.size
        if (keepPinned) {
            items.removeAll { !it.pinned }
        } else {
            items.clear()
        }
        before - items.size
    }

    fun size(): Int = synchronized(lock) { items.size }

    private fun trimToLimit() {
        while (items.size > limit) {
            val oldestUnpinned = items.indexOfLast { !it.pinned }
            when {
                oldestUnpinned > 0 -> items.removeAt(oldestUnpinned)
                // Новая запись (index 0) — единственная незакреплённая;
                // не вытесняем только что добавленную запись саму собой.
                oldestUnpinned == 0 -> break
                // Все записи закреплены: не удаляем закреплённые, пока
                // пользователь сам не снимет закрепление.
                else -> break
            }
        }
    }
}

/** Абстракция буфера обмена, чтобы copy/paste тестировались на JVM. */
interface ClipboardBackend {
    fun readText(): String?
    fun writeText(label: String, text: String): Boolean
}

/** Безопасное извлечение текста из ClipData без резолва произвольных URI/intent. */
object ClipboardTextPolicy {
    const val MAX_TEXT_CHARS = 100_000

    fun extractText(
        text: CharSequence?,
        htmlText: String?,
        maxChars: Int = MAX_TEXT_CHARS,
    ): String? {
        val value = text?.toString()?.takeIf { it.isNotBlank() }
            ?: htmlText?.takeIf { it.isNotBlank() }
            ?: return null
        return if (value.length > maxChars) value.take(maxChars) else value
    }
}

/** Android-реализация: читает только прямое текстовое содержимое, не трогая content://. */
class AndroidClipboardBackend(context: Context) : ClipboardBackend {
    private val appContext = context.applicationContext

    override fun readText(): String? = try {
        val manager = appContext.getSystemService(ClipboardManager::class.java)
        if (manager == null || !manager.hasPrimaryClip()) {
            null
        } else {
            val clip = manager.primaryClip
            if (clip == null || clip.itemCount == 0) {
                null
            } else {
                val item = clip.getItemAt(0)
                ClipboardTextPolicy.extractText(item.text, item.htmlText)
            }
        }
    } catch (_: SecurityException) {
        null
    } catch (_: RuntimeException) {
        null
    }

    override fun writeText(label: String, text: String): Boolean = try {
        val manager = appContext.getSystemService(ClipboardManager::class.java)
        if (manager == null) {
            false
        } else {
            val safeLabel = label.ifBlank { "LLDroid" }
            manager.setPrimaryClip(ClipData.newPlainText(safeLabel, text))
            true
        }
    } catch (_: SecurityException) {
        false
    } catch (_: RuntimeException) {
        false
    }
}

sealed class ClipboardResult {
    abstract fun toJson(): String

    data class Copied(
        val chars: Int,
        val preview: String,
        val entry: ClipboardEntry?,
    ) : ClipboardResult() {
        override fun toJson(): String = JSONObject()
            .put("ok", true)
            .put("action", "copied")
            .put("chars", chars)
            .put("preview", preview)
            .apply { if (entry != null) put("entry", entry.toJson()) }
            .toString()
    }

    data class Pasted(
        val text: String,
        val redactedText: String,
        val entry: ClipboardEntry?,
    ) : ClipboardResult() {
        override fun toJson(): String = JSONObject()
            .put("ok", true)
            .put("action", "pasted")
            .put("text", redactedText)
            .put("redacted", redactedText != text)
            .apply { if (entry != null) put("entry", entry.toJson()) }
            .toString()
    }

    data class Error(val error: ToolError) : ClipboardResult() {
        override fun toJson(): String = JSONObject()
            .put("ok", false)
            .put("error", error.toJson())
            .toString()
    }
}

/** Действия copy/paste через ClipboardBackend + запись в историю. */
class ClipboardTools(
    private val backend: ClipboardBackend,
    val history: ClipboardHistory = ClipboardHistory(),
    private val maxTextLength: Int = ClipboardTextPolicy.MAX_TEXT_CHARS,
) {
    companion object {
        const val ERR_EMPTY_TEXT = "EMPTY_TEXT"
        const val ERR_TEXT_TOO_LARGE = "TEXT_TOO_LARGE"
        const val ERR_CLIPBOARD_EMPTY = "CLIPBOARD_EMPTY"
        const val ERR_WRITE_FAILED = "CLIPBOARD_WRITE_FAILED"
        const val ERR_INVALID_PARAMS = "INVALID_PARAMS"
    }

    fun copy(
        text: String,
        label: String = "LLDroid",
        remember: Boolean = true,
        source: String = "",
    ): ClipboardResult {
        if (text.isEmpty()) {
            return ClipboardResult.Error(
                ToolError(
                    ERR_EMPTY_TEXT,
                    "Nothing to copy: text is empty.",
                    "Pass non-empty text in params.text.",
                ),
            )
        }
        if (text.length > maxTextLength) {
            return ClipboardResult.Error(
                ToolError(
                    ERR_TEXT_TOO_LARGE,
                    "Text is too large (${text.length} chars, max $maxTextLength).",
                    "Copy a shorter fragment.",
                ),
            )
        }
        val written = try {
            backend.writeText(label, text)
        } catch (_: Exception) {
            false
        }
        if (!written) {
            return ClipboardResult.Error(
                ToolError(
                    ERR_WRITE_FAILED,
                    "Cannot write to clipboard.",
                    "Clipboard service may be unavailable; retry.",
                    retryable = true,
                ),
            )
        }
        val entry = if (remember) history.add(text, source = source) else null
        val redacted = SecretRedactor.redact(text)
        return ClipboardResult.Copied(
            chars = text.length,
            preview = redacted.replace(Regex("\\s+"), " ").trim().take(CLIPBOARD_PREVIEW_LENGTH),
            entry = entry,
        )
    }

    fun paste(remember: Boolean = true, source: String = ""): ClipboardResult {
        val raw = try {
            backend.readText()
        } catch (_: Exception) {
            null
        }
        if (raw.isNullOrEmpty()) {
            return ClipboardResult.Error(
                ToolError(
                    ERR_CLIPBOARD_EMPTY,
                    "Clipboard has no readable text.",
                    "Copy text first; Android 10+ may block background clipboard reads.",
                ),
            )
        }
        if (raw.length > maxTextLength) {
            return ClipboardResult.Error(
                ToolError(
                    ERR_TEXT_TOO_LARGE,
                    "Clipboard text is too large (${raw.length} chars, max $maxTextLength).",
                    "Copy a shorter fragment.",
                ),
            )
        }
        val entry = if (remember) history.add(raw, source = source) else null
        val redacted = SecretRedactor.redact(raw)
        return ClipboardResult.Pasted(text = raw, redactedText = redacted, entry = entry)
    }

    fun history(query: String = "", pinnedOnly: Boolean = false): List<ClipboardEntry> =
        history.search(query, pinnedOnly)

    fun pin(id: Long, pinned: Boolean = true): ClipboardEntry? = history.setPinned(id, pinned)

    fun clearHistory(keepPinned: Boolean = false): Int = history.clear(keepPinned)

    /** JSON-точка входа для clipboard_copy/paste/history/pin/clear. */
    fun execute(action: String, params: JSONObject = JSONObject()): String {
        val result = when (action.trim().lowercase()) {
            "clipboard_copy", "clipboard_set", "copy" -> copy(
                text = params.optString("text"),
                label = params.optString("label").ifBlank { "LLDroid" },
                remember = params.optBoolean("remember", true),
                source = params.optString("source"),
            )
            "clipboard_paste", "clipboard_get", "paste" -> paste(
                remember = params.optBoolean("remember", true),
                source = params.optString("source"),
            )
            "clipboard_history", "history" -> {
                val query = params.optString("query")
                val pinnedOnly = params.optBoolean("pinned_only", false)
                return JSONObject()
                    .put("ok", true)
                    .put(
                        "entries",
                        JSONArray().apply {
                            history(query, pinnedOnly).forEach { put(it.toJson()) }
                        },
                    )
                    .toString()
            }
            "clipboard_pin", "pin" -> {
                val id = params.optLong("id", -1L)
                val pinned = params.optBoolean("pinned", true)
                val entry = if (id >= 0) pin(id, pinned) else null
                return if (entry == null) {
                    ClipboardResult.Error(
                        ToolError(
                            ERR_INVALID_PARAMS,
                            "Clipboard entry '$id' not found.",
                            "Pass id from clipboard_history.",
                        ),
                    ).toJson()
                } else {
                    JSONObject().put("ok", true).put("entry", entry.toJson()).toString()
                }
            }
            "clipboard_clear", "clear" -> {
                val removed = clearHistory(params.optBoolean("keep_pinned", false))
                return JSONObject().put("ok", true).put("removed", removed).toString()
            }
            else -> ClipboardResult.Error(
                ToolError(
                    ERR_INVALID_PARAMS,
                    "Unknown clipboard action '$action'.",
                    "Use clipboard_copy, clipboard_paste, clipboard_history, clipboard_pin or clipboard_clear.",
                ),
            )
        }
        return result.toJson()
    }
}
