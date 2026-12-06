package com.lldroid.agent.connector

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ConnectorArtifactsTest {
    @Before
    fun setUp() {
        ConnectorArtifacts.clear()
    }

    @After
    fun tearDown() {
        ConnectorArtifacts.clear()
    }

    @Test
    fun storesAndReadsChunks() {
        val artifact = ConnectorArtifacts.put("image/png", ByteArray(10) { it.toByte() }, now = 1000)
        assertEquals(10, artifact.bytes.size)
        val chunk = ConnectorArtifacts.read(artifact.id, offset = 2, limit = 3, now = 1000)
        requireNotNull(chunk)
        assertEquals(3, chunk.data.size)
        assertEquals(5, chunk.nextOffset)
        assertTrue(!chunk.eof)
        val last = ConnectorArtifacts.read(artifact.id, offset = 8, limit = 10, now = 1000)
        requireNotNull(last)
        assertTrue(last.eof)
    }

    @Test
    fun expiredArtifactsAreDropped() {
        val artifact = ConnectorArtifacts.put("image/png", byteArrayOf(1), now = 1000)
        assertNull(
            ConnectorArtifacts.get(
                artifact.id,
                now = 1000 + ConnectorArtifacts.TTL_MS + 1,
            ),
        )
        assertEquals(0, ConnectorArtifacts.size())
    }

    @Test
    fun oldestArtifactsAreEvictedByCount() {
        val first = ConnectorArtifacts.put("image/png", byteArrayOf(1), now = 1000)
        repeat(ConnectorArtifacts.MAX_ARTIFACTS) { index ->
            ConnectorArtifacts.put("image/png", byteArrayOf(index.toByte()), now = 1000)
        }
        assertNull(ConnectorArtifacts.get(first.id, now = 1000))
        assertEquals(ConnectorArtifacts.MAX_ARTIFACTS, ConnectorArtifacts.size())
    }

    @Test
    fun totalByteBudgetIsEnforced() {
        val first = ConnectorArtifacts.put("image/png", ByteArray(8 * 1024 * 1024), now = 1000)
        ConnectorArtifacts.put("image/png", ByteArray(8 * 1024 * 1024), now = 1000)
        ConnectorArtifacts.put("image/png", ByteArray(8 * 1024 * 1024), now = 1000)
        ConnectorArtifacts.put("image/png", byteArrayOf(1), now = 1000)
        assertNull(ConnectorArtifacts.get(first.id, now = 1000))
        assertTrue(ConnectorArtifacts.sizeBytes() <= ConnectorArtifacts.MAX_TOTAL_BYTES)
    }
}
