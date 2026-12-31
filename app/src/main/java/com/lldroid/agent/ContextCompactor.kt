package com.lldroid.agent

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject

/**
 * Ручное сжатие контекста по запросу пользователя (аналог `/compact` в OpenCode).
 * Автоматического сжатия в AgentCore больше нет.
 */
internal object ContextCompactor {
    val SUMMARY_PROMPT = """
        You summarize an Android automation agent's earlier conversation so the same agent can resume the task without the full transcript.
        Use this exact Markdown structure (you may omit sections that are not applicable; do not include the <template> tags):
        <template>
        ## Objective
        - ...
        ## Requirements
        - ...
        ## Done so far
        - ...
        ## Files and paths
        - ...
        ## Decisions and findings
        - ...
        ## Next steps
        - ...
        </template>
        Rules:
        - Use concise single-line bullets, not prose paragraphs.
        - Keep the user's goal, constraints and preferences.
        - Record actions already performed and their outcomes, including errors; apps, screens, coordinates and resource ids; shell commands, file paths and results the agent discovered.
        - If the conversation starts with <conversation-checkpoint>, merge that earlier summary into one updated summary instead of repeating it.
        - Leave out generic system instructions and setup; do not mention that context is being compacted.
        Return only the structured summary in the requested format.
    """.trimIndent()

    sealed interface IdleResult {
        data class Success(val checkpoint: ContextCheckpoint) : IdleResult
        data object Empty : IdleResult
        data class Failed(val reason: String) : IdleResult
    }

    /** Одно сообщение чата для саммари: текст, рассуждения и шаги инструментов. */
    fun renderSummaryMessage(msg: ChatMessage): String {
        val lines = ArrayList<String>()
        val label = if (msg.role == ChatRole.USER) "User" else "Assistant"
        for (part in msg.parts) {
            when (part) {
                is ChatPart.Text -> part.text.trim().takeIf { it.isNotEmpty() }?.let {
                    lines.add("[$label]: ${it.take(6000)}")
                }
                is ChatPart.Thinking -> part.text.trim().takeIf { it.isNotEmpty() }?.let {
                    lines.add("[Assistant thinking]: ${it.take(1500)}")
                }
                is ChatPart.Tool -> {
                    lines.add("[Assistant tool call]: ${part.card.title}")
                    val detail = ContextHistory.truncateToolOutput(part.card.detail)
                    if (detail.isNotBlank()) {
                        lines.add("[Tool ${if (part.card.ok) "result" else "error"}]: $detail")
                    }
                }
                is ChatPart.AttachmentPart ->
                    lines.add("[Attached ${part.attachment.mime}: ${part.attachment.name}]")
            }
        }
        return lines.joinToString("\n")
    }

    /**
     * Собирает чекпойнт из текущего состояния чата, когда агент не запущен.
     * Сжимает всё, что модель видит до свежего хвоста (в пределах 15k токенов),
     * включая прошлый чекпойнт, и оставляет хвост дословно в recent-context.
     */
    suspend fun buildIdleCheckpoint(
        history: List<AgentCore.ChatTurn>,
        messages: List<ChatMessage>,
        previous: ContextCheckpoint?,
        model: String,
    ): IdleResult {
        val live = messages.filter {
            it.id != 0L &&
                !it.streaming &&
                (previous == null || it.id > previous.coveredThroughId)
        }
        if (live.isEmpty()) return IdleResult.Empty

        val provider = SettingsManager.activeProvider()
        val contextLimit = ContextWindow.resolve(provider, model)
        // На маленьком окне хвост recent-context не должен съедать всё окно.
        val keepBudget = minOf(ContextHistory.KEEP_TOKENS, maxOf(1_000, contextLimit / 4))
        val costs = live.map { TokenBudget.estimateText(renderSummaryMessage(it)) + 1 }
        var total = 0
        var keepIndex = live.size - 1
        for (i in live.indices.reversed()) {
            val cost = costs[i]
            if (total > 0 && total + cost > keepBudget) break
            total += cost
            keepIndex = i
            if (total >= keepBudget) break
        }
        // Вся история помещается в keep-бюджет: оставляем только последний обмен,
        // чтобы не дублировать весь диалог рядом с саммари (как в OpenCode).
        if (keepIndex == 0 && total <= keepBudget) {
            val lastUser = live.indexOfLast { it.role == ChatRole.USER }
            if (lastUser > 0) {
                keepIndex = lastUser
            } else if (previous == null) {
                return IdleResult.Empty
            }
        }
        val keepFromId = live[keepIndex].id
        val coveredThroughId = live.maxOf { it.id }

        // Бюджет исходника в токенах с запасом на промпт и ответ саммари.
        val sourceLimitTokens = (contextLimit - 1_500)
            .coerceAtLeast(contextLimit * 2 / 5)
            .coerceAtLeast(256)
        val previousText = if (previous != null) {
            val cpTurn = history.firstOrNull { it.isCheckpoint }?.text
            cpTurn ?: ContextHistory.formatCheckpoint(
                previous.summary,
                ContextHistory.recentContext(messages, previous),
            )
        } else {
            ""
        }
        // Прошлый чекпойнт не должен съедать весь бюджет source: иначе на
        // маленьком окне саммари снова уходит в overflow.
        // Консервативно: ~2 символа на токен для кириллицы/CJK.
        val previousCharBudget = minOf(16_000, maxOf(256, sourceLimitTokens / 2) * 2)
        val previousSnippet = SecretRedactor.redact(previousText.take(previousCharBudget))
        val chunks = ArrayList<String>()
        var tokens = if (previousSnippet.isBlank()) 0 else TokenBudget.estimateText(previousSnippet) + 2
        var omitted = false
        for (i in keepIndex - 1 downTo 0) {
            val text = SecretRedactor.redact(renderSummaryMessage(live[i]))
            if (text.isBlank()) continue
            val cost = TokenBudget.estimateText(text) + 1
            if (tokens + cost > sourceLimitTokens) {
                omitted = true
                break
            }
            chunks.add(text)
            tokens += cost
        }
        val source = buildString {
            if (previousSnippet.isNotBlank()) {
                append(previousSnippet).append("\n\n")
            }
            if (omitted) append("…[earlier messages omitted]\n\n")
            for (i in chunks.indices.reversed()) append(chunks[i]).append("\n\n")
        }.trim()
        if (source.isBlank()) return IdleResult.Empty

        val summaryBudget = minOf(1200, maxOf(128, contextLimit / 3))
        val summary = summarize(provider, model, source, summaryBudget)
            ?: return IdleResult.Failed("model returned no summary")
        return IdleResult.Success(
            ContextCheckpoint(
                summary = summary.take(ContextHistory.MAX_SUMMARY_CHARS),
                keepFromId = keepFromId,
                coveredThroughId = coveredThroughId,
                createdAt = System.currentTimeMillis(),
                model = model,
            ),
        )
    }

    private suspend fun summarize(
        provider: ProviderConfig,
        model: String,
        source: String,
        maxTokens: Int = 1200,
    ): String? {
        if (model.isBlank()) return null
        val apiKey = SettingsManager.apiKey(provider)
        if (apiKey.isBlank() && provider.builtIn) return null
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", SUMMARY_PROMPT))
            .put(JSONObject().put("role", "user").put("content", source))
        return try {
            LlmApi.complete(
                provider,
                apiKey,
                model,
                messages,
                maxTokens,
                reasoningLevel = ReasoningLevel.OFF,
            ).trim().takeIf { it.isNotEmpty() }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("LLDroid", "manual compact failed: ${e.message}")
            null
        }
    }
}
