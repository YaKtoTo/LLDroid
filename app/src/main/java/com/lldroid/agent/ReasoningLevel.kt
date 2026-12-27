package com.lldroid.agent

import java.util.Locale

/**
 * Уровень рассуждений. Значения приходят из API конкретной модели
 * (`capabilities.reasoning.effort` у OpenCode Zen, `reasoning_options` у
 * models.dev и т.п.), поэтому это не фиксированный enum: модель может
 * поддерживать `low/high/max`, `fast/long` или только переключатель.
 */
data class ReasoningLevel(val id: String, val label: String) {
    /** Выключено ли рассуждение (в API встречаются off/none/disabled). */
    val isOff: Boolean
        get() = id.equals("off", ignoreCase = true) ||
            id.equals("none", ignoreCase = true) ||
            id.equals("disabled", ignoreCase = true)

    /** Условный ранг для бюджета токенов/резерва контекста. */
    val rank: Int
        get() = when (id.lowercase(Locale.ROOT)) {
            "off", "none", "disabled" -> 0
            "minimal" -> 1
            "low", "fast", "short" -> 2
            "medium" -> 3
            "high", "long" -> 4
            "xhigh" -> 5
            "max" -> 6
            else -> 3
        }

    /** Значение для параметра `reasoning_effort` в OpenAI-совместимых API. */
    val effortValue: String
        get() = when (id.lowercase(Locale.ROOT)) {
            "on" -> "medium"
            "off", "none", "disabled" -> "none"
            else -> id.lowercase(Locale.ROOT)
        }

    companion object {
        val OFF = ReasoningLevel("off", "Выкл")
        val ON = ReasoningLevel("on", "Вкл")
        val MINIMAL = ReasoningLevel("minimal", "Минимум")
        val LOW = ReasoningLevel("low", "Низкий")
        val MEDIUM = ReasoningLevel("medium", "Средний")
        val HIGH = ReasoningLevel("high", "Высокий")
        val XHIGH = ReasoningLevel("xhigh", "Очень высокий")
        val MAX = ReasoningLevel("max", "Максимум")

        /** Предопределённые уровни для фолбэка/локализации; API может добавить свои. */
        val entries: List<ReasoningLevel> =
            listOf(OFF, MINIMAL, LOW, MEDIUM, HIGH, XHIGH, MAX)

        fun fromId(id: String?): ReasoningLevel {
            val raw = id?.trim().orEmpty()
            if (raw.isEmpty() || raw.equals("off", true) ||
                raw.equals("none", true) || raw.equals("disabled", true)
            ) {
                return OFF
            }
            if (raw.equals("on", true) || raw.equals("enabled", true)) return ON
            entries.firstOrNull { it.id.equals(raw, ignoreCase = true) }?.let { return it }
            val key = raw.lowercase(Locale.ROOT)
            return ReasoningLevel(key, labelFor(key))
        }

        fun labelFor(id: String): String {
            val key = id.trim().lowercase(Locale.ROOT)
            entries.firstOrNull { it.id == key }?.let { return it.label }
            return when (key) {
                "on", "enabled" -> "Вкл"
                "fast" -> "Fast"
                "long" -> "Long"
                "short" -> "Short"
                else -> key.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
                }
            }
        }
    }
}
