package com.lldroid.agent.connector

import java.util.concurrent.atomic.AtomicInteger

/** Инвалидирует pending reconnect при manual connect. */
class ConnectorReconnectGate {
    private val generation = AtomicInteger(0)

    fun nextGeneration(): Int = generation.incrementAndGet()

    fun isCurrent(value: Int): Boolean = value == generation.get()

    fun invalidate() {
        generation.incrementAndGet()
    }
}
