package com.lldroid.agent.connector

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectorAuthLimiterTest {
    @Test
    fun locksAfterMaxFailures() {
        val limiter = ConnectorAuthLimiter(maxFailures = 3, windowMs = 1000, lockMs = 5000)
        assertFalse(limiter.fail(now = 1000))
        assertFalse(limiter.fail(now = 1100))
        assertTrue(limiter.fail(now = 1200))
        assertTrue(limiter.isLocked(now = 1300))
        assertTrue(limiter.remainingMs(now = 1300) > 0)
    }

    @Test
    fun lockExpires() {
        val limiter = ConnectorAuthLimiter(maxFailures = 1, windowMs = 1000, lockMs = 5000)
        assertTrue(limiter.fail(now = 1000))
        assertFalse(limiter.isLocked(now = 7000))
        assertTrue(limiter.fail(now = 7000))
    }

    @Test
    fun successResetsFailures() {
        val limiter = ConnectorAuthLimiter(maxFailures = 2, windowMs = 1000, lockMs = 5000)
        limiter.fail(now = 1000)
        limiter.success()
        assertFalse(limiter.fail(now = 1100))
        assertFalse(limiter.isLocked(now = 1100))
    }

    @Test
    fun oldFailuresLeaveTheWindow() {
        val limiter = ConnectorAuthLimiter(maxFailures = 2, windowMs = 1000, lockMs = 5000)
        limiter.fail(now = 1000)
        assertFalse(limiter.fail(now = 2500))
        assertFalse(limiter.isLocked(now = 2500))
    }
}
