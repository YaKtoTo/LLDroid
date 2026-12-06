package com.lldroid.agent.connector

import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

data class ConnectorArtifact(
    val id: String,
    val mimeType: String,
    val bytes: ByteArray,
    val sha256: String,
    val createdAt: Long,
)

/** Ограниченное in-memory хранилище артефактов (скриншоты). */
object ConnectorArtifacts {
    const val MAX_ARTIFACTS = 20
    const val MAX_TOTAL_BYTES = 24 * 1024 * 1024
    const val TTL_MS = 5 * 60_000L

    private val items = LinkedHashMap<String, ConnectorArtifact>()
    private var totalBytes = 0

    @Synchronized
    fun put(
        mimeType: String,
        bytes: ByteArray,
        now: Long = System.currentTimeMillis(),
    ): ConnectorArtifact {
        if (bytes.size > ConnectorProtocol.MAX_SCREENSHOT_BYTES) {
            throw ConnectorException(
                ConnectorErrors.ARTIFACT_TOO_LARGE,
                "Artifact exceeds the 8 MiB limit",
                details = JSONObject().put("sizeBytes", bytes.size),
            )
        }
        evictExpired(now)
        val artifact = ConnectorArtifact(
            id = "art_" + UUID.randomUUID().toString().replace("-", ""),
            mimeType = mimeType,
            bytes = bytes,
            sha256 = sha256(bytes),
            createdAt = now,
        )
        items[artifact.id] = artifact
        totalBytes += bytes.size
        while (items.size > MAX_ARTIFACTS || totalBytes > MAX_TOTAL_BYTES) {
            val oldest = items.keys.firstOrNull() ?: break
            totalBytes -= items.remove(oldest)?.bytes?.size ?: 0
        }
        return artifact
    }

    @Synchronized
    fun get(id: String, now: Long = System.currentTimeMillis()): ConnectorArtifact? {
        evictExpired(now)
        return items[id]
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

    data class Chunk(val data: ByteArray, val nextOffset: Int, val eof: Boolean)

    @Synchronized
    fun read(
        id: String,
        offset: Int,
        limit: Int,
        now: Long = System.currentTimeMillis(),
    ): Chunk? {
        evictExpired(now)
        val artifact = items[id] ?: return null
        if (offset < 0 || offset > artifact.bytes.size) return null
        val safeLimit = limit.coerceIn(1, ConnectorProtocol.MAX_ARTIFACT_CHUNK)
        val end = (offset + safeLimit).coerceAtMost(artifact.bytes.size)
        val chunk = artifact.bytes.copyOfRange(offset, end)
        return Chunk(chunk, end, end >= artifact.bytes.size)
    }

    private fun evictExpired(now: Long) {
        val iterator = items.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (now - entry.value.createdAt > TTL_MS) {
                totalBytes -= entry.value.bytes.size
                iterator.remove()
            }
        }
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
