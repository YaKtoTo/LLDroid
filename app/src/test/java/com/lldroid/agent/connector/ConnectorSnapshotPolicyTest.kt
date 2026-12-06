package com.lldroid.agent.connector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorSnapshotPolicyTest {
    @Test
    fun systemUiWindowsAreBlocked() {
        assertTrue(ConnectorSnapshotPolicy.isBlockedPackage("com.android.systemui"))
        assertTrue(ConnectorSnapshotPolicy.isBlockedPackage("com.android.systemui.recents"))
        assertTrue(ConnectorSnapshotPolicy.isBlockedPackage("com.miui.systemui"))
        assertFalse(ConnectorSnapshotPolicy.isBlockedPackage("com.android.settings"))
        assertFalse(ConnectorSnapshotPolicy.isBlockedPackage("com.example.app"))
    }
}
