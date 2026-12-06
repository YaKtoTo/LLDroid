package com.lldroid.agent.connector

/** Rate limit/lockout для hello/auth на устройстве. */
class ConnectorAuthLimiter(
    private val maxFailures: Int = 5,
    private val windowMs: Long = 5 * 60_000L,
    private val lockMs: Long = 5 * 60_000L,
) {
    private val failures = ArrayDeque<Long>()
    private var lockedUntil = 0L

    @Synchronized
    fun isLocked(now: Long = System.currentTimeMillis()): Boolean {
        prune(now)
        return now < lockedUntil
    }

    @Synchronized
    fun fail(now: Long = System.currentTimeMillis()): Boolean {
        prune(now)
        failures.addLast(now)
        if (failures.size >= maxFailures) {
            lockedUntil = now + lockMs
            failures.clear()
            return true
        }
        return false
    }

    @Synchronized
    fun success() {
        failures.clear()
        lockedUntil = 0L
    }

    @Synchronized
    fun remainingMs(now: Long = System.currentTimeMillis()): Long =
        (lockedUntil - now).coerceAtLeast(0L)

    private fun prune(now: Long) {
        while (failures.isNotEmpty() && failures.first() <= now - windowMs) {
            failures.removeFirst()
        }
        if (lockedUntil > 0L && now >= lockedUntil) {
            lockedUntil = 0L
        }
    }
}
