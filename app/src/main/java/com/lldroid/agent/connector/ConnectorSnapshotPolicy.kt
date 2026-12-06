package com.lldroid.agent.connector

/** Политика окон, содержимое которых нельзя отдавать в ui.snapshot/hash. */
object ConnectorSnapshotPolicy {
    fun isBlockedPackage(packageName: String): Boolean =
        packageName.lowercase().contains("systemui")
}
