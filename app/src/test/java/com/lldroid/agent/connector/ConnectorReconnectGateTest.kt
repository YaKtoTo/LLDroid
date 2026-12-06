package com.lldroid.agent.connector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorReconnectGateTest {
    @Test
    fun manualConnectInvalidatesPendingReconnect() {
        val gate = ConnectorReconnectGate()
        val pending = gate.nextGeneration()
        assertTrue(gate.isCurrent(pending))
        gate.invalidate()
        assertFalse(gate.isCurrent(pending))
        val next = gate.nextGeneration()
        assertTrue(gate.isCurrent(next))
    }
}
