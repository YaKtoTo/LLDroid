package com.lldroid.agent.connector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorApprovalGrantsTest {
    @Test
    fun grantIsScopedAndExpires() {
        val grants = ConnectorApprovalGrants()
        grants.grant("shell.exec", ttlMs = 1_000, now = 10_000)
        assertTrue(grants.isGranted("shell.exec", now = 10_500))
        assertFalse(grants.isGranted("app.launch", now = 10_500))
        assertFalse(grants.isGranted("shell.exec", now = 11_000))
        assertFalse(grants.isGranted("shell.exec", now = 10_500))
    }

    @Test
    fun clearDropsAllGrants() {
        val grants = ConnectorApprovalGrants()
        grants.grant("shell.exec", ttlMs = 60_000, now = 0)
        grants.grant("app.launch", ttlMs = 60_000, now = 0)
        grants.clear()
        assertFalse(grants.isGranted("shell.exec", now = 1))
        assertFalse(grants.isGranted("app.launch", now = 1))
    }
}
