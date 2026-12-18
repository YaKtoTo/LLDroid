package com.lldroid.agent

import android.view.accessibility.AccessibilityEvent

/** Событие доступности: смена окна/пакета или новое уведомление. */
data class UiEvent(
    val at: Long,
    val kind: String,
    val packageName: String,
    val className: String,
    val text: String,
)

/** Чистые фильтры событий (тестируются на JVM). */
object UiEventFilter {
    const val KIND_WINDOW = "window"
    const val KIND_WINDOWS = "windows"
    const val KIND_NOTIFICATION = "notification"

    fun kindOf(eventType: Int): String? = when (eventType) {
        AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> KIND_WINDOW
        AccessibilityEvent.TYPE_WINDOWS_CHANGED -> KIND_WINDOWS
        AccessibilityEvent.TYPE_NOTIFICATION_STATE_CHANGED -> KIND_NOTIFICATION
        else -> null
    }

    fun parseKinds(kind: String?, kinds: List<String>?): Set<String> {
        val out = HashSet<String>()
        fun add(raw: String?) {
            val v = raw?.trim()?.lowercase().orEmpty()
            if (v.isNotEmpty() && v != "any") out += v
        }
        add(kind)
        kinds?.forEach { add(it) }
        return out
    }

    fun matches(
        event: UiEvent,
        packageName: String?,
        kinds: Set<String>,
        contains: String?,
    ): Boolean {
        if (!packageName.isNullOrBlank() && event.packageName != packageName.trim()) {
            return false
        }
        if (kinds.isNotEmpty() && event.kind !in kinds) return false
        if (!contains.isNullOrBlank()) {
            val q = contains.trim()
            val hit = event.text.contains(q, ignoreCase = true) ||
                event.className.contains(q, ignoreCase = true) ||
                event.packageName.contains(q, ignoreCase = true)
            if (!hit) return false
        }
        return true
    }
}
