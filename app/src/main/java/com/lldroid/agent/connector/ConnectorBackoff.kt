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
        val start = baseMs.coerceAtLeast(0L)
        if (start == 0L || maxMs <= 0L) {
            attempt++
            return 0L
        }
        var delay = start
        var steps = 0
        while (steps < attempt && delay < maxMs) {
            delay = if (delay > maxMs / 2) maxMs else delay * 2
            steps++
        }
        attempt++
        return min(maxMs, delay)
    }

    @Synchronized
    fun reset() {
        attempt = 0
    }
}
