package com.lldroid.agent

/** TTL-политика кэша списков моделей. */
internal object ModelCachePolicy {
    const val DEFAULT_TTL_MS: Long = 6 * 60 * 60 * 1000L

    fun shouldRefresh(
        fetchedAt: Long,
        hasModels: Boolean = true,
        now: Long = System.currentTimeMillis(),
        ttlMs: Long = DEFAULT_TTL_MS,
    ): Boolean {
        if (!hasModels) return true
        if (fetchedAt <= 0L) return true
        if (now < fetchedAt) return true
        return now - fetchedAt >= ttlMs
    }
}
