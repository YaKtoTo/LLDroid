package com.lldroid.agent

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Долговременная память между чатами: факты, предпочтения, пути.
 *
 * Секреты (пароли, токены, 2FA, карты) не сохраняются: это не хранилище
 * паролей, а блокнот фактов. Файл лежит в app-private filesDir.
 */
object MemoryStore {
    private const val TAG = "LLDroid"
    private const val FILE_NAME = "memory.json"
    private const val MAX_ENTRIES = 200
    private const val MAX_TEXT = 500
    private const val MAX_PROMPT_CHARS = 1200

    data class Entry(
        val id: Long,
        val text: String,
        val tags: List<String>,
        val createdAt: Long,
        val pinned: Boolean,
    )

    private val entries = mutableListOf<Entry>()
    private var nextId = 1L
    private var appCtx: Context? = null
    private var loaded = false

    @Synchronized
    fun init(context: Context) {
        if (loaded) return
        appCtx = context.applicationContext
        loaded = true
        load()
    }

    @Synchronized
    fun all(): List<Entry> = entries.sortedWith(
        compareByDescending<Entry> { it.pinned }.thenByDescending { it.createdAt },
    )

    @Synchronized
    fun save(text: String, tags: List<String> = emptyList(), pinned: Boolean = false): Entry? {
        val clean = text.trim().take(MAX_TEXT)
        if (clean.isBlank()) return null
        if (isSecret(clean)) return null
        val entry = Entry(
            id = nextId++,
            text = clean,
            tags = tags.map { it.trim().take(32) }.filter { it.isNotBlank() }.take(8),
            createdAt = System.currentTimeMillis(),
            pinned = pinned,
        )
        entries.add(entry)
        if (entries.size > MAX_ENTRIES) {
            val victim = entries
                .filter { !it.pinned }
                .minByOrNull { it.createdAt }
            if (victim != null) entries.remove(victim) else entries.removeAt(0)
        }
        persist()
        return entry
    }

    @Synchronized
    fun delete(id: Long): Boolean {
        val removed = entries.removeAll { it.id == id }
        if (removed) persist()
        return removed
    }

    @Synchronized
    fun clear() {
        entries.clear()
        persist()
    }

    @Synchronized
    fun search(query: String, limit: Int = 8): List<Entry> {
        val tokens = tokenize(query)
        val scored = entries.map { entry ->
            var score = if (entry.pinned) 100 else 0
            if (tokens.isNotEmpty()) {
                val haystack = (entry.text + " " + entry.tags.joinToString(" "))
                    .lowercase(Locale.ROOT)
                for (token in tokens) {
                    if (haystack.contains(token)) score += 10
                }
            }
            entry to score
        }
        return scored
            .sortedWith(
                compareByDescending<Pair<Entry, Int>> { it.second }
                    .thenByDescending { it.first.createdAt },
            )
            .take(limit.coerceIn(1, 50))
            .map { it.first }
    }

    /** Блок фактов для system prompt; пустая строка, если память выключена. */
    @Synchronized
    fun promptBlock(task: String): String {
        if (!SettingsManager.memoryEnabled || entries.isEmpty()) return ""
        val selected = LinkedHashMap<Long, Entry>()
        for (entry in search(task, 10)) selected[entry.id] = entry
        for (entry in entries.filter { it.pinned }.sortedByDescending { it.createdAt }) {
            selected.putIfAbsent(entry.id, entry)
        }
        if (selected.isEmpty()) return ""
        val sb = StringBuilder(
            "Long-term memory (facts from previous sessions; may be stale, verify before use):",
        )
        for (entry in selected.values) {
            if (sb.length >= MAX_PROMPT_CHARS) break
            sb.append("\n- ").append(entry.text.take(240))
        }
        return sb.toString()
    }

    /** Грубая защита от сохранения секретов в память. */
    fun isSecret(text: String): Boolean = SECRET_PATTERN.containsMatchIn(text)

    private val SECRET_PATTERN = Regex(
        "(?i)(" +
            "password|passwd|пароль|passcode|" +
            "token|api[_-]?key|secret|private key|seed phrase|" +
            "otp|2fa|two-factor|код из смс|код подтверждения|" +
            "cvv|cvc|card number|номер карты" +
            ")",
    )

    private fun tokenize(query: String): List<String> =
        Regex("[\\p{L}\\p{N}]+")
            .findAll(query.lowercase(Locale.ROOT))
            .map { it.value }
            .filter { it.length >= 3 }
            .distinct()
            .take(12)
            .toList()

    private fun load() {
        val ctx = appCtx ?: return
        val file = File(ctx.filesDir, FILE_NAME)
        if (!file.exists()) return
        try {
            val root = JSONObject(file.readText())
            nextId = root.optLong("nextId", 1L)
            val arr = root.optJSONArray("entries") ?: return
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val text = o.optString("text", "").take(MAX_TEXT)
                if (text.isBlank()) continue
                val tags = mutableListOf<String>()
                o.optJSONArray("tags")?.let { tagArr ->
                    for (j in 0 until tagArr.length()) {
                        val tag = tagArr.optString(j, "").trim()
                        if (tag.isNotBlank()) tags.add(tag)
                    }
                }
                entries.add(
                    Entry(
                        id = o.optLong("id", i.toLong()),
                        text = text,
                        tags = tags,
                        createdAt = o.optLong("createdAt", 0L),
                        pinned = o.optBoolean("pinned", false),
                    ),
                )
            }
            nextId = maxOf(nextId, (entries.maxOfOrNull { it.id } ?: 0L) + 1)
        } catch (e: Exception) {
            Log.w(TAG, "memory load failed: ${e.message}")
        }
    }

    @Synchronized
    private fun persist() {
        val ctx = appCtx ?: return
        try {
            val arr = JSONArray()
            for (entry in entries) {
                val tags = JSONArray()
                entry.tags.forEach { tags.put(it) }
                arr.put(
                    JSONObject()
                        .put("id", entry.id)
                        .put("text", entry.text)
                        .put("tags", tags)
                        .put("createdAt", entry.createdAt)
                        .put("pinned", entry.pinned),
                )
            }
            val root = JSONObject()
                .put("nextId", nextId)
                .put("entries", arr)
            val file = File(ctx.filesDir, FILE_NAME)
            val tmp = File(ctx.filesDir, "$FILE_NAME.tmp")
            tmp.writeText(root.toString())
            if (!tmp.renameTo(file)) {
                tmp.delete()
                Log.w(TAG, "memory rename failed")
            }
        } catch (e: Exception) {
            Log.w(TAG, "memory save failed: ${e.message}")
        }
    }
}
