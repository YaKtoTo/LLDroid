package com.lldroid.agent

import java.util.Locale

/** Разобранная slash-команда из поля ввода. */
sealed interface SlashCommand {
    /** Начать новый чат. */
    data object New : SlashCommand

    /** Остановить текущий run. */
    data object Stop : SlashCommand

    /** Открыть лист выбора модели ([modelId] == null) или выбрать модель по id. */
    data class Model(val modelId: String? = null) : SlashCommand

    /** Очистить историю текущего чата. */
    data object Clear : SlashCommand

    /** Открыть экран памяти. */
    data object Memory : SlashCommand

    /** Сжать контекст. */
    data object Compact : SlashCommand

    /** Открыть экран управления контекстом. */
    data object Context : SlashCommand

    /** Неизвестная команда. */
    data class Unknown(val name: String, val args: String) : SlashCommand

    /** Известная команда, но с лишними аргументами. */
    data class InvalidArguments(val command: String, val args: String) : SlashCommand
}

/**
 * Чистый парсер slash-команд композера. Обычный текст (не начинается с `/`)
 * возвращает null. Поддерживаются русские алиасы существующих команд.
 */
object SlashCommands {
    val COMMANDS: List<String> = listOf(
        "new", "stop", "model", "clear", "memory", "compact", "context",
    )

    private val ALIASES: Map<String, String> = mapOf(
        "новый" to "new",
        "новое" to "new",
        "стоп" to "stop",
        "модель" to "model",
        "очистить" to "clear",
        "память" to "memory",
        "сжать" to "compact",
        "контекст" to "context",
    )

    fun parse(input: String): SlashCommand? {
        val text = input.trim()
        if (text.isEmpty() || !text.startsWith("/")) return null
        val body = text.substring(1).trim()
        if (body.isEmpty()) return SlashCommand.Unknown("", "")
        val split = splitFirst(body)
        val rawName = split.first
        val args = split.second.trim()
        val name = rawName.lowercase(Locale.ROOT)
        val canonical = ALIASES[name] ?: name
        return when (canonical) {
            "new" -> noArgs(canonical, args, SlashCommand.New)
            "stop" -> noArgs(canonical, args, SlashCommand.Stop)
            "clear" -> noArgs(canonical, args, SlashCommand.Clear)
            "memory" -> noArgs(canonical, args, SlashCommand.Memory)
            "compact" -> noArgs(canonical, args, SlashCommand.Compact)
            "context" -> noArgs(canonical, args, SlashCommand.Context)
            "model" -> SlashCommand.Model(args.ifEmpty { null })
            else -> SlashCommand.Unknown(name, args)
        }
    }

    /** Подсказки для палитры команд: канонические имена, начинающиеся с prefix. */
    fun suggestions(prefix: String): List<String> {
        val query = prefix.trim().removePrefix("/").lowercase(Locale.ROOT)
        if (query.isEmpty()) return COMMANDS
        return COMMANDS.filter { it.startsWith(query) }
    }

    private fun noArgs(name: String, args: String, command: SlashCommand): SlashCommand =
        if (args.isEmpty()) command else SlashCommand.InvalidArguments(name, args)

    private fun splitFirst(body: String): Pair<String, String> {
        val index = body.indexOfFirst { it.isWhitespace() }
        if (index < 0) return body to ""
        return body.substring(0, index) to body.substring(index + 1)
    }
}
