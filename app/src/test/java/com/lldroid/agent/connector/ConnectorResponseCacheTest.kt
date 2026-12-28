package com.lldroid.agent.connector

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ConnectorResponseCacheTest {
    @Test
    fun cachesByKeyAndEvictsOldest() {
        val cache = ConnectorResponseCache(maxBytes = 10, maxEntries = 2)
        cache.put("a", "1")
        cache.put("b", "2")
        cache.put("c", "3")
        assertNull(cache.get("a"))
        assertEquals("2", cache.get("b"))
        assertEquals("3", cache.get("c"))
        assertEquals(2, cache.size())
    }

    @Test
    fun evictsWhenByteBudgetExceeded() {
        val cache = ConnectorResponseCache(maxBytes = 5, maxEntries = 10)
        cache.put("a", "123")
        cache.put("b", "456")
        assertEquals(3, cache.sizeBytes())
        assertEquals("456", cache.get("b"))
        assertNull(cache.get("a"))
    }

    @Test
    fun oversizedResponseIsNotCached() {
        val cache = ConnectorResponseCache(maxBytes = 2, maxEntries = 10)
        cache.put("a", "123")
        assertNull(cache.get("a"))
        assertEquals(0, cache.size())
    }

    @Test
    fun clearDropsEverything() {
        val cache = ConnectorResponseCache()
        cache.put("a", "1")
        cache.clear()
        assertNull(cache.get("a"))
        assertEquals(0, cache.sizeBytes())
    }

    @Test
    fun getRefreshesLruOrder() {
        val cache = ConnectorResponseCache(maxBytes = 100, maxEntries = 2)
        cache.put("a", "1")
        cache.put("b", "2")
        assertEquals("1", cache.get("a"))
        cache.put("c", "3")
        assertNull(cache.get("b"))
        assertEquals("1", cache.get("a"))
        assertEquals("3", cache.get("c"))
    }

    @Test
    fun oversizedPutRemovesPreviousEntryForSameKey() {
        val cache = ConnectorResponseCache(maxBytes = 5, maxEntries = 10)
        cache.put("a", "123")
        cache.put("a", "123456")
        assertNull(cache.get("a"))
        assertEquals(0, cache.sizeBytes())
        cache.put("b", "1")
        cache.remove("b")
        assertNull(cache.get("b"))
    }
}
