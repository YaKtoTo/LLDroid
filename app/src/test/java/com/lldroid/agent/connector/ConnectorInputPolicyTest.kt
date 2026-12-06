package com.lldroid.agent.connector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorInputPolicyTest {
    @Test
    fun systemUiIsBlockedByDefault() {
        assertTrue(ConnectorInputPolicy.isBlocked("com.android.systemui"))
        assertTrue(ConnectorInputPolicy.isBlocked("com.android.systemui.recents"))
        assertTrue(ConnectorInputPolicy.isBlocked("com.miui.systemui"))
        assertFalse(ConnectorInputPolicy.isBlocked("com.example.app"))
        assertFalse(ConnectorInputPolicy.isBlocked(""))
    }

    @Test
    fun customBlockedPackagesAreHonored() {
        val blocked = setOf("com.example.bank")
        assertTrue(ConnectorInputPolicy.isBlocked("com.example.bank", blocked))
        assertTrue(ConnectorInputPolicy.isBlocked("com.example.bank.ui", blocked))
        assertFalse(ConnectorInputPolicy.isBlocked("com.example.other", blocked))
    }
}
