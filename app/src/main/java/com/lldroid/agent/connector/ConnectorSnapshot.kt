package com.lldroid.agent.connector

import android.hardware.display.DisplayManager
import android.os.SystemClock
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import com.lldroid.agent.LldroidAccessibilityService
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

/** Структурированный снимок Accessibility-дерева для внешнего агента. */
object ConnectorSnapshot {
    private val nextId = AtomicLong(0)

    const val TTL_MS = 1500L

    data class Latest(
        val id: Long,
        val capturedAtElapsed: Long,
        val foregroundPackage: String,
        val rotation: Int,
        val treeHash: String,
        val includeInvisible: Boolean,
        val maxNodes: Int,
        val focusedPackage: String?,
    )

    @Volatile
    var latest: Latest? = null
        private set

    fun capture(
        includeInvisible: Boolean,
        maxNodes: Int,
        focusedPackage: String?,
        publish: Boolean = true,
    ): JSONObject {
        val service = LldroidAccessibilityService.instance
            ?: throw ConnectorException(
                ConnectorErrors.ACCESSIBILITY_UNAVAILABLE,
                "Accessibility service is not connected",
                retryable = true,
            )
        val root = service.rootInActiveWindow
            ?: throw ConnectorException(
                ConnectorErrors.ACCESSIBILITY_UNAVAILABLE,
                "No active window",
                retryable = true,
            )
        try {
            val foreground = root.packageName?.toString().orEmpty()
            val blocked = ConnectorSnapshotPolicy.isBlockedPackage(foreground)
            val snapshotId = if (publish) nextId.incrementAndGet() else 0L
            val nodes = JSONArray()
            var truncated = false
            val limit = maxNodes.coerceIn(1, 1000)

            fun walk(node: AccessibilityNodeInfo, parentId: String?, depth: Int) {
                if (nodes.length() >= limit) {
                    truncated = true
                    return
                }
                if (ConnectorSnapshotPolicy.isBlockedPackage(node.packageName?.toString().orEmpty())) {
                    return
                }
                if (!includeInvisible && !node.isVisibleToUser) return
                val nodeId = "n${nodes.length()}"
                val hints = node.toConnectorFieldHints()
                val protected = ConnectorRedaction.isSensitive(hints)
                val bounds = android.graphics.Rect().also { node.getBoundsInScreen(it) }
                val item = JSONObject().apply {
                    put("nodeId", nodeId)
                    if (parentId != null) put("parentId", parentId) else put("parentId", JSONObject.NULL)
                    put("className", node.className?.toString() ?: "")
                    put("packageName", node.packageName?.toString() ?: "")
                    put("text", ConnectorRedaction.text(protected, node.text?.toString()))
                    put(
                        "contentDescription",
                        ConnectorRedaction.text(protected, node.contentDescription?.toString()),
                    )
                    put("hintText", ConnectorRedaction.text(protected, node.hintText?.toString()))
                    put(
                        "bounds",
                        JSONObject().apply {
                            put("left", bounds.left)
                            put("top", bounds.top)
                            put("right", bounds.right)
                            put("bottom", bounds.bottom)
                        },
                    )
                    put("clickable", node.isClickable)
                    put("editable", node.isEditable)
                    put("focused", node.isFocused)
                    put("enabled", node.isEnabled)
                    put("visible", node.isVisibleToUser)
                    put("protected", protected)
                    put("depth", depth)
                }
                nodes.put(item)
                for (i in 0 until node.childCount) {
                    val child = node.getChild(i) ?: continue
                    try {
                        walk(child, nodeId, depth + 1)
                    } finally {
                        child.recycle()
                    }
                }
            }

            if (!blocked) {
                walk(root, null, 0)
            }

            val effective = if (!focusedPackage.isNullOrBlank() && focusedPackage != foreground) {
                JSONArray()
            } else {
                nodes
            }
            val metrics = service.resources.displayMetrics
            val rotation = try {
                service.getSystemService(DisplayManager::class.java)
                    ?.getDisplay(Display.DEFAULT_DISPLAY)
                    ?.rotation ?: 0
            } catch (_: Exception) {
                0
            }
            val capturedAt = Instant.now()
            val result = JSONObject().apply {
                put("snapshotId", snapshotId)
                put("capturedAt", DateTimeFormatter.ISO_INSTANT.format(capturedAt))
                put("foregroundPackage", foreground)
                put(
                    "screen",
                    JSONObject().apply {
                        put("width", metrics.widthPixels)
                        put("height", metrics.heightPixels)
                        put("rotation", rotation)
                        put("densityDpi", metrics.densityDpi)
                    },
                )
                put("nodes", effective)
                put("treeHash", sha256("$foreground|$effective"))
                put("truncated", truncated)
            }
            if (publish) {
                latest = Latest(
                    id = snapshotId,
                    capturedAtElapsed = SystemClock.elapsedRealtime(),
                    foregroundPackage = foreground,
                    rotation = rotation,
                    treeHash = result.optString("treeHash", ""),
                    includeInvisible = includeInvisible,
                    maxNodes = limit,
                    focusedPackage = focusedPackage,
                )
            }
            return result
        } finally {
            try {
                root.recycle()
            } catch (_: Exception) {
                // ignore
            }
        }
    }

    fun requireFresh(snapshotId: Long) {
        val current = latest
            ?: throw ConnectorException(
                ConnectorErrors.SNAPSHOT_STALE,
                "No snapshot has been taken yet",
                retryable = true,
            )
        if (current.id != snapshotId) {
            throw ConnectorException(
                ConnectorErrors.SNAPSHOT_STALE,
                "Snapshot $snapshotId is stale; take a new ui.snapshot",
                retryable = true,
                details = JSONObject().put("latestSnapshotId", current.id),
            )
        }
        val ageMs = SystemClock.elapsedRealtime() - current.capturedAtElapsed
        if (ageMs > TTL_MS) {
            throw ConnectorException(
                ConnectorErrors.SNAPSHOT_STALE,
                "Snapshot expired after ${TTL_MS}ms; take a new ui.snapshot",
                retryable = true,
                details = JSONObject().apply {
                    put("latestSnapshotId", current.id)
                    put("ageMs", ageMs)
                    put("ttlMs", TTL_MS)
                    put("reason", "ttl")
                },
            )
        }
        val fresh = try {
            capture(
                includeInvisible = current.includeInvisible,
                maxNodes = current.maxNodes,
                focusedPackage = current.focusedPackage,
                publish = false,
            )
        } catch (e: ConnectorException) {
            if (e.code == ConnectorErrors.ACCESSIBILITY_UNAVAILABLE) {
                throw ConnectorException(
                    ConnectorErrors.SNAPSHOT_STALE,
                    "Accessibility service is unavailable; take a new ui.snapshot",
                    retryable = true,
                    details = JSONObject().put("reason", "accessibility"),
                )
            }
            throw e
        }
        if (fresh.optString("foregroundPackage", "") != current.foregroundPackage) {
            throw stale(current, "foregroundPackage")
        }
        val rotation = fresh.optJSONObject("screen")?.optInt("rotation", -1) ?: -1
        if (rotation != current.rotation) {
            throw stale(current, "rotation")
        }
        if (fresh.optString("treeHash", "") != current.treeHash) {
            throw stale(current, "treeHash")
        }
    }

    private fun stale(current: Latest, reason: String): ConnectorException =
        ConnectorException(
            ConnectorErrors.SNAPSHOT_STALE,
            "Snapshot ${current.id} is stale ($reason); take a new ui.snapshot",
            retryable = true,
            details = JSONObject().apply {
                put("latestSnapshotId", current.id)
                put("reason", reason)
            },
        )

    fun invalidate() {
        latest = null
    }

    fun reset() {
        latest = null
    }

    /**
     * SHA-256 по redacted-дереву без изменения latest snapshot.
     *
     * Считается с параметрами по умолчанию (`includeInvisible=false`,
     * `maxNodes=200`, без `focusedPackage`), поэтому совпадает с `treeHash`
     * обычного `ui.snapshot`. Если хост снимает snapshot с другими параметрами,
     * это только change indicator, а не гарантированно тот же hash.
     */
    fun currentTreeHash(): String? = try {
        capture(
            includeInvisible = false,
            maxNodes = 200,
            focusedPackage = null,
            publish = false,
        ).optString("treeHash", "").ifBlank { null }
    } catch (_: Exception) {
        null
    }

    fun screenSize(): Pair<Int, Int> {
        val service = LldroidAccessibilityService.instance
            ?: throw ConnectorException(
                ConnectorErrors.ACCESSIBILITY_UNAVAILABLE,
                "Accessibility service is not connected",
                retryable = true,
            )
        val metrics = service.resources.displayMetrics
        return metrics.widthPixels to metrics.heightPixels
    }

    private fun sha256(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return digest.joinToString("") { "%02x".format(it) }
    }
}
