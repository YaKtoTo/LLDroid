package com.lldroid.agent.connector

/** Политика пакетов, которым коннектор не отправляет input-действия. */
object ConnectorInputPolicy {
    val DEFAULT_BLOCKED: Set<String> = setOf(
        "com.android.systemui",
        "com.miui.systemui",
    )

    fun isBlocked(
        packageName: String,
        blocked: Set<String> = DEFAULT_BLOCKED,
    ): Boolean {
        if (packageName.isBlank()) return false
        return blocked.any { entry ->
            entry.isNotBlank() &&
                (packageName == entry || packageName.startsWith("$entry."))
        }
    }
}
