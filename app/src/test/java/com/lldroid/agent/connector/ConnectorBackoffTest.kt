package com.lldroid.agent.connector

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectorBackoffTest {
    @Test
    fun backoffGrowsAndCaps() {
        val backoff = ConnectorBackoff(baseMs = 1_000, maxMs = 8_000)
        assertEquals(1_000, backoff.nextDelayMs())
        assertEquals(2_000, backoff.nextDelayMs())
        assertEquals(4_000, backoff.nextDelayMs())
        assertEquals(8_000, backoff.nextDelayMs())
        assertEquals(8_000, backoff.nextDelayMs())
    }

    @Test
    fun resetReturnsToBaseDelay() {
        val backoff = ConnectorBackoff()
        backoff.nextDelayMs()
        backoff.nextDelayMs()
        backoff.reset()
        assertEquals(1_000, backoff.nextDelayMs())
    }

    @Test
    fun exponentialGrowthReachesLargeMaxMs() {
        val backoff = ConnectorBackoff(baseMs = 1_000, maxMs = 120_000)
        val delays = (1..10).map { backoff.nextDelayMs() }
        assertEquals(
            listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 64_000L, 120_000L, 120_000L, 120_000L),
            delays,
        )
    }
}
