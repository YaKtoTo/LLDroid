package com.lldroid.agent

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelsDevCatalogTest {
    @Test
    fun cacheOlderThanApkUpdateIsIgnored() {
        assertFalse(ModelsDevCatalog.shouldUseCache(1_000L, 2_000L))
        assertTrue(ModelsDevCatalog.shouldUseCache(2_000L, 2_000L))
        assertTrue(ModelsDevCatalog.shouldUseCache(3_000L, 2_000L))
        assertTrue(ModelsDevCatalog.shouldUseCache(1_000L, 0L))
    }
}
