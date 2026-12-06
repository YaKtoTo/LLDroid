package com.lldroid.agent.connector

/** Временные разрешения «на 5 минут», очищаемые на disconnect/stop/revoke. */
class ConnectorApprovalGrants {
    private val grants = mutableMapOf<String, Long>()

    @Synchronized
    fun grant(method: String, ttlMs: Long, now: Long = System.currentTimeMillis()) {
        if (ttlMs > 0) grants[method] = now + ttlMs
    }

    @Synchronized
    fun isGranted(method: String, now: Long = System.currentTimeMillis()): Boolean {
        val until = grants[method] ?: return false
        if (until <= now) {
            grants.remove(method)
            return false
        }
        return true
    }

    @Synchronized
    fun clear() {
        grants.clear()
    }
}
