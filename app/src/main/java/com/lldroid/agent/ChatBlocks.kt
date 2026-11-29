package com.lldroid.agent

/**
 * Презентационные блоки ленты: текст агента и схлопнутые группы активности
 * (мысли + вызовы вперемешку) между текстами. Чистые функции без Compose.
 */

sealed interface ChatBlock {
    val startIndex: Int
    val key: String
}

data class TextBlock(
    val text: String,
    override val startIndex: Int,
    override val key: String,
) : ChatBlock

data class ActivityBlock(
    val entries: List<ChatPart>,
    val tools: List<ToolCard>,
    val thoughtCount: Int,
    override val startIndex: Int,
    override val key: String,
) : ChatBlock

fun buildChatBlocks(msg: ChatMessage): List<ChatBlock> {
    val parts = msg.parts
    val out = ArrayList<ChatBlock>()
    var i = 0
    while (i < parts.size) {
        when (val part = parts[i]) {
            is ChatPart.Text -> {
                if (part.text.isBlank()) {
                    i++
                    continue
                }
                val start = i
                val sb = StringBuilder()
                while (i < parts.size) {
                    val p = parts[i]
                    if (p !is ChatPart.Text) break
                    if (p.text.isNotBlank()) {
                        if (sb.isNotEmpty()) sb.append("\n\n")
                        sb.append(p.text)
                    }
                    i++
                }
                if (sb.isNotEmpty()) {
                    out += TextBlock(
                        text = sb.toString(),
                        startIndex = start,
                        key = "m${msg.id}:b$start",
                    )
                }
            }
            is ChatPart.Thinking, is ChatPart.Tool -> {
                val start = i
                val entries = ArrayList<ChatPart>()
                entries.add(part)
                i++
                while (i < parts.size) {
                    val p = parts[i]
                    if (p is ChatPart.Text) {
                        if (p.text.isBlank()) {
                            i++
                            continue
                        }
                        break
                    }
                    entries.add(p)
                    i++
                }
                out += ActivityBlock(
                    entries = entries,
                    tools = entries.filterIsInstance<ChatPart.Tool>().map { it.card },
                    thoughtCount = entries.count { it is ChatPart.Thinking && it.text.isNotBlank() },
                    startIndex = start,
                    key = "m${msg.id}:b$start",
                )
            }
        }
    }
    return out
}

fun pluralRu(n: Int, one: String, few: String, many: String): String {
    val d = n % 10
    val dd = n % 100
    return when {
        d == 1 && dd != 11 -> one
        d in 2..4 && dd !in 12..14 -> few
        else -> many
    }
}

fun callsLabel(n: Int): String = "$n ${pluralRu(n, "вызов", "вызова", "вызовов")}"

fun thoughtsLabel(n: Int): String = "$n ${pluralRu(n, "мысль", "мысли", "мыслей")}"

fun toolKind(title: String): String {
    val base = title.substringBefore("(").trim()
    return when (base) {
        "tap" -> "Тап"
        "swipe" -> "Свайп"
        "shell" -> "Оболочка"
        "screenshot" -> "Скриншот"
        "launch_app" -> "Запуск"
        "input_text" -> "Ввод"
        "press_key" -> "Клавиша"
        "press_recents", "Недавние" -> "Недавние"
        "wait", "Пауза" -> "Пауза"
        "done" -> "Завершение"
        else -> base.ifBlank { "Действие" }
    }
}

fun activityLabel(block: ActivityBlock): String {
    val clauses = buildList {
        if (block.tools.isNotEmpty()) {
            val n = block.tools.size
            val verb = if (n % 10 == 1 && n % 100 != 11) "Использован" else "Использовано"
            add("$verb ${callsLabel(n)}")
        }
        if (block.thoughtCount > 0) add(thoughtsLabel(block.thoughtCount))
    }
    val head = clauses.joinToString(" · ")
    val kinds = block.tools.groupingBy { toolKind(it.title) }.eachCount()
    if (kinds.size <= 1) return head
    val sorted = kinds.entries.sortedWith(
        compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key },
    )
    val shown = sorted.take(4).joinToString(", ") { "${it.key} ×${it.value}" }
    val rest = sorted.drop(4).sumOf { it.value }
    val detail = if (rest > 0) "$shown, прочее ×$rest" else shown
    return "$head — $detail"
}
