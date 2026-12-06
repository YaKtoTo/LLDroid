package com.lldroid.agent.connector

import kotlin.math.min

/** Экспоненциальный backoff; сбрасывается только после успешного auth. */
class ConnectorBackoff(
    private val baseMs: Long = 1_000L,
    private val maxMs: Long = 30_000L,
) {
    private var attempt = 0

    @Synchronized
    fun nextDelayMs(): Long {
        val delay = min(maxMs, baseMs shl attempt.coerceAtMost(5))
        attempt++
        return delay
    }

    @Synchronized
    fun reset() {
        attempt = 0
    }
}
