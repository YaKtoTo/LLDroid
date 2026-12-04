package com.lldroid.agent.connector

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
    private const val MAX_ARTIFACTS = 20
    private val items = LinkedHashMap<String, ConnectorArtifact>()

    @Synchronized
    fun put(mimeType: String, bytes: ByteArray): ConnectorArtifact {
        val artifact = ConnectorArtifact(
            id = "art_" + UUID.randomUUID().toString().replace("-", ""),
            mimeType = mimeType,
            bytes = bytes,
            sha256 = sha256(bytes),
            createdAt = System.currentTimeMillis(),
        )
        items[artifact.id] = artifact
        while (items.size > MAX_ARTIFACTS) {
            val oldest = items.keys.firstOrNull() ?: break
            items.remove(oldest)
        }
        return artifact
    }

    @Synchronized
    fun get(id: String): ConnectorArtifact? = items[id]

    @Synchronized
    fun clear() {
        items.clear()
    }

    data class Chunk(val data: ByteArray, val nextOffset: Int, val eof: Boolean)

    @Synchronized
    fun read(id: String, offset: Int, limit: Int): Chunk? {
        val artifact = items[id] ?: return null
        if (offset < 0 || offset > artifact.bytes.size) return null
        val safeLimit = limit.coerceIn(1, ConnectorProtocol.MAX_ARTIFACT_CHUNK)
        val end = (offset + safeLimit).coerceAtMost(artifact.bytes.size)
        val chunk = artifact.bytes.copyOfRange(offset, end)
        return Chunk(chunk, end, end >= artifact.bytes.size)
    }

    private fun sha256(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }
}
