package com.lldroid.agent.connector

/** Byte-budgeted LRU-кэш ответов JSON-RPC (idempotency по method+id). */
class ConnectorResponseCache(
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
    private val maxEntries: Int = DEFAULT_MAX_ENTRIES,
) {
    companion object {
        const val DEFAULT_MAX_BYTES = 1024 * 1024
        const val DEFAULT_MAX_ENTRIES = 64
    }

    private data class Entry(val text: String, val bytes: Int)

    private val items = LinkedHashMap<String, Entry>(16, 0.75f, true)
    private var totalBytes = 0

    @Synchronized
    fun get(key: String): String? = items[key]?.text

    @Synchronized
    fun put(key: String, text: String) {
        val bytes = text.toByteArray(Charsets.UTF_8).size
        // Сначала убираем прежнее значение под этим ключом: при oversize
        // старый ответ не должен оставаться доступным.
        items.remove(key)?.let { totalBytes -= it.bytes }
        if (bytes > maxBytes) return
        while (items.isNotEmpty() && (items.size >= maxEntries || totalBytes + bytes > maxBytes)) {
            val oldest = items.keys.first()
            totalBytes -= items.remove(oldest)?.bytes ?: 0
        }
        items[key] = Entry(text, bytes)
        totalBytes += bytes
    }

    @Synchronized
    fun remove(key: String) {
        items.remove(key)?.let { totalBytes -= it.bytes }
    }

    @Synchronized
    fun clear() {
        items.clear()
        totalBytes = 0
    }

    @Synchronized
    fun size(): Int = items.size

    @Synchronized
    fun sizeBytes(): Int = totalBytes
}
