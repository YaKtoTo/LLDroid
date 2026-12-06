package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelCachePolicyTest {
    @Test
    fun missingTimestampNeedsRefresh() {
        assertTrue(ModelCachePolicy.shouldRefresh(0L, now = 10_000L, ttlMs = 6_000L))
    }

    @Test
    fun freshCacheDoesNotRefresh() {
        assertFalse(ModelCachePolicy.shouldRefresh(10_000L, now = 12_000L, ttlMs = 6_000L))
    }

    @Test
    fun emptyCacheNeedsRefreshEvenWithTimestamp() {
        assertTrue(
            ModelCachePolicy.shouldRefresh(
                10_000L,
                hasModels = false,
                now = 12_000L,
                ttlMs = 6_000L,
            ),
        )
    }

    @Test
    fun cacheExpiresAtTtl() {
        assertTrue(ModelCachePolicy.shouldRefresh(10_000L, now = 16_000L, ttlMs = 6_000L))
        assertFalse(ModelCachePolicy.shouldRefresh(10_000L, now = 15_999L, ttlMs = 6_000L))
    }

    @Test
    fun clockSkewIsTreatedAsStale() {
        assertTrue(ModelCachePolicy.shouldRefresh(10_000L, now = 9_000L, ttlMs = 6_000L))
    }

    @Test
    fun defaultTtlIsSixHours() {
        assertEquals(6L * 60L * 60L * 1000L, ModelCachePolicy.DEFAULT_TTL_MS)
    }
}
