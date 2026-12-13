package com.lldroid.agent

/** Уровень рассуждений для моделей, которые его поддерживают. */
enum class ReasoningLevel(val id: String, val label: String) {
    OFF("off", "Выкл"),
    LOW("low", "Низкий"),
    MEDIUM("medium", "Средний"),
    HIGH("high", "Высокий"),
    ;

    companion object {
        fun fromId(id: String?): ReasoningLevel =
            entries.firstOrNull { it.id == id } ?: OFF
    }
}
