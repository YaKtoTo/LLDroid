package com.lldroid.agent

import androidx.compose.runtime.Immutable
import org.json.JSONArray

/**
 * Снимок содержимого контекстного окна для экрана «Управление контекстом».
 * Показывает, что именно уйдёт модели (system, чекпойнт, история, шаги run).
 */
@Immutable
data class ContextEntry(
    val index: Int,
    val role: String,
    /** system | memory | checkpoint | goal | history_user | history_assistant | observation | assistant | tool | message */
    val kind: String,
    val preview: String,
    val chars: Int,
    val tokens: Int,
)

@Immutable
data class ContextOverview(
    val usedTokens: Int,
    val limitTokens: Int,
    val exact: Boolean,
    val autoTriggerTokens: Int,
    val entries: List<ContextEntry>,
    val live: Boolean,
    val updatedAt: Long = 0L,
) {
    val percent: Int
        get() = if (usedTokens <= 0) {
            0
        } else {
            ((usedTokens.toLong() * 100L) / limitTokens.coerceAtLeast(1))
                .toInt()
                .coerceIn(1, 100)
        }
}

internal object ContextInspector {
    private const val PREVIEW_CHARS = 1600

    fun fromRunMessages(
        messages: JSONArray,
        usedTokens: Int,
        limitTokens: Int,
        exact: Boolean,
        autoTriggerTokens: Int,
    ): ContextOverview {
        val entries = ArrayList<ContextEntry>()
        var systemSeen = false
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            val role = m.optString("role")
            val content = m.optString("content")
            val kind = when {
                role == "system" -> {
                    if (content.startsWith("<conversation-checkpoint>")) {
                        "checkpoint"
                    } else if (content.startsWith("Available skills")) {
                        "skills"
                    } else if (content.startsWith("Available MCP tools")) {
                        "mcp"
                    } else if (!systemSeen) {
                        systemSeen = true
                        "system"
                    } else {
                        "memory"
                    }
                }
                content.startsWith("<conversation-checkpoint>") -> "checkpoint"
                content.startsWith("Goal: ") -> "goal"
                content.startsWith("Current app:") -> "observation"
                role == "assistant" -> "assistant"
                role == "user" && isToolResultText(content) -> "tool"
                role == "user" && isFeedbackText(content) -> "message"
                else -> role
            }
            val secret = content.startsWith("Secret value:")
            val display = if (secret) {
                "Secret value: [redacted]"
            } else {
                SecretRedactor.redact(content)
            }
            entries.add(
                ContextEntry(
                    index = i,
                    role = role,
                    kind = kind,
                    preview = if (secret) display else preview(display),
                    chars = display.length,
                    tokens = TokenBudget.estimateText(display) + 2,
                ),
            )
        }
        return ContextOverview(
            usedTokens = usedTokens,
            limitTokens = limitTokens,
            exact = exact,
            autoTriggerTokens = autoTriggerTokens,
            entries = entries,
            live = true,
            updatedAt = System.currentTimeMillis(),
        )
    }

    fun fromHistory(
        systemPrompt: String,
        history: List<AgentCore.ChatTurn>,
        usedTokens: Int,
        limitTokens: Int,
        exact: Boolean,
        autoTriggerTokens: Int,
        skillsBlock: String = "",
        mcpBlock: String = "",
        memoryBlock: String = "",
    ): ContextOverview {
        val entries = ArrayList<ContextEntry>()
        var idx = 0
        val sysDisplay = SecretRedactor.redact(systemPrompt)
        entries.add(
            ContextEntry(
                index = idx++,
                role = "system",
                kind = "system",
                preview = preview(sysDisplay),
                chars = sysDisplay.length,
                tokens = TokenBudget.estimateText(sysDisplay) + 2,
            ),
        )
        if (memoryBlock.isNotBlank()) {
            val memDisplay = SecretRedactor.redact(memoryBlock)
            entries.add(
                ContextEntry(
                    index = idx++,
                    role = "system",
                    kind = "memory",
                    preview = preview(memDisplay),
                    chars = memDisplay.length,
                    tokens = TokenBudget.estimateText(memDisplay) + 2,
                ),
            )
        }
        val skillsText = "Available skills (load with skill {\"name\":...}):\n" + skillsBlock.ifBlank {
            "No local skills installed. Use skill_install to add one from URL, file path or inline text."
        }
        entries.add(
            ContextEntry(
                index = idx++,
                role = "system",
                kind = "skills",
                preview = preview(skillsText),
                chars = skillsText.length,
                tokens = TokenBudget.estimateText(skillsText) + 2,
            ),
        )
        val mcpText = "Available MCP tools (call with mcp_call):\n" + mcpBlock.ifBlank {
            "No connected MCP servers. Use mcp_install to add a Streamable HTTP/SSE server."
        }
        entries.add(
            ContextEntry(
                index = idx++,
                role = "system",
                kind = "mcp",
                preview = preview(mcpText),
                chars = mcpText.length,
                tokens = TokenBudget.estimateText(mcpText) + 2,
            ),
        )
        for (turn in history) {
            val kind = when {
                turn.isCheckpoint -> "checkpoint"
                turn.role == "user" -> "history_user"
                else -> "history_assistant"
            }
            val turnDisplay = SecretRedactor.redact(turn.text)
            entries.add(
                ContextEntry(
                    index = idx++,
                    role = turn.role,
                    kind = kind,
                    preview = preview(turnDisplay),
                    chars = turnDisplay.length,
                    tokens = TokenBudget.estimateText(turnDisplay) + 2,
                ),
            )
        }
        return ContextOverview(
            usedTokens = usedTokens,
            limitTokens = limitTokens,
            exact = exact,
            autoTriggerTokens = autoTriggerTokens,
            entries = entries,
            live = false,
            updatedAt = System.currentTimeMillis(),
        )
    }

    private fun isToolResultText(content: String): Boolean =
        TOOL_RESULT_PREFIX.containsMatchIn(content) ||
            content.startsWith("Tool ") ||
            content.startsWith("Tool result") ||
            content.startsWith("UI diff") ||
            content.startsWith("Got event") ||
            content.startsWith("Waited ") ||
            content.startsWith("screen_diff") ||
            content.startsWith("OCR ") ||
            content.startsWith("OCR result:") ||
            content.startsWith("Full UI tree XML:") ||
            content.startsWith("Permission status:") ||
            content.startsWith("Vision ") ||
            content.startsWith("Web search results:") ||
            content.startsWith("Web page content:") ||
            content.startsWith("annotate result:") ||
            content.startsWith("wait_for_change:") ||
            content.startsWith("wait_stable:") ||
            content.startsWith("system(") ||
            content.startsWith("see:") ||
            content.startsWith("see_file:") ||
            content.startsWith("see_region:") ||
            content.startsWith("see_grid:") ||
            content.startsWith("UI tree written to") ||
            content.startsWith("{\"results\"") ||
            content.startsWith("{\"ok\":") ||
            content.contains("\nUI:\n") && content.startsWith("Current app:") == false

    private fun isFeedbackText(content: String): Boolean =
        content.startsWith("Your ") ||
            content.startsWith("Verification FAILED") ||
            content.startsWith("Your reply") ||
            content.startsWith("Your JSON")

    private val TOOL_RESULT_PREFIX = Regex("^[a-z][a-z0-9_]* result:\\n")

    private fun preview(text: String): String {
        val t = text.trim()
        return if (t.length <= PREVIEW_CHARS) t else t.take(PREVIEW_CHARS) + "\n…"
    }
}
