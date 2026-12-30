package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentSessionHistoryTest {
    @Before
    fun reset() {
        AgentSession.messages.clear()
        AgentSession.checkpoint = null
        AgentSession.isRunning = false
        AgentSession.contextUsedTokens = 0
        AgentSession.contextLimitTokens = 0
        AgentSession.contextExact = false
        while (AgentSession.consumeManualCompactRequest()) {
            // drain
        }
    }

    private fun agentMessage(
        id: Long,
        status: MessageStatus,
        parts: List<ChatPart>,
    ) = ChatMessage(
        id = id,
        role = ChatRole.AGENT,
        parts = parts,
        status = status,
    )

    @Test
    fun includesErroredRunActionsReasoningAndError() {
        AgentSession.messages += ChatMessage(0L, ChatRole.AGENT, listOf(ChatPart.Text("LLDroid готов.")))
        AgentSession.messages += ChatMessage(1L, ChatRole.USER, listOf(ChatPart.Text("Сделай модификацию")))
        AgentSession.messages += agentMessage(
            2L,
            MessageStatus.ERROR,
            listOf(
                ChatPart.Thinking("нужно открыть файл мода"),
                ChatPart.Tool(ToolCard("shell(\"ls\")", "mod.js\nnotes.txt", true)),
                ChatPart.Tool(ToolCard("tap(\"Mods\")", "OK", true)),
                ChatPart.Text("Ошибка: пустой ответ модели"),
            ),
        )
        AgentSession.messages += ChatMessage(3L, ChatRole.USER, listOf(ChatPart.Text("Продолжай")))

        val history = AgentSession.historyForLlm()
        assertEquals(3, history.size)
        val errored = history[1].text
        assertTrue(errored.contains("previous run ended with error"))
        assertTrue(errored.contains("thinking: нужно открыть файл мода"))
        assertTrue(errored.contains("shell(\"ls\")"))
        assertTrue(errored.contains("tap(\"Mods\")"))
        assertTrue(errored.contains("Ошибка: пустой ответ модели"))
        assertFalse(errored.contains("[tap(\"Mods\")] (OK)"))
        assertTrue(errored.contains("history tool trace"))
        assertFalse(history.any { it.text.contains("LLDroid готов.") })
    }

    @Test
    fun keepsLongHistoryBeyondOld800CharLimit() {
        val parts = ArrayList<ChatPart>()
        repeat(8) { i ->
            parts += ChatPart.Tool(
                ToolCard("step_$i", "result line for step $i ".repeat(10), true),
            )
        }
        parts += ChatPart.Text("final answer")
        AgentSession.messages += agentMessage(1L, MessageStatus.DONE, parts)
        val text = AgentSession.historyForLlm().single().text
        assertTrue(text.contains("step_0"))
        assertTrue(text.contains("step_7"))
        assertTrue(text.contains("final answer"))
    }

    @Test
    fun includesStoppedAndIncompleteRuns() {
        AgentSession.messages += agentMessage(
            1L,
            MessageStatus.STOPPED,
            listOf(ChatPart.Tool(ToolCard("tap(\"Time\")", "OK", true))),
        )
        AgentSession.messages += agentMessage(
            2L,
            MessageStatus.INCOMPLETE,
            listOf(ChatPart.Tool(ToolCard("tap(\"Done\")", "OK", true))),
        )
        val history = AgentSession.historyForLlm()
        assertEquals(2, history.size)
        assertTrue(history[0].text.contains("previous run was stopped"))
        assertTrue(history[0].text.contains("tap(\"Time\")"))
        assertTrue(history[1].text.contains("previous run was not verified"))
        assertTrue(history[1].text.contains("tap(\"Done\")"))
    }

    @Test
    fun checkpointReplacesOlderMessagesWithSummaryAndRecentContext() {
        AgentSession.messages += ChatMessage(
            0L,
            ChatRole.AGENT,
            listOf(ChatPart.Text("LLDroid готов.")),
        )
        AgentSession.messages += ChatMessage(
            1L,
            ChatRole.USER,
            listOf(ChatPart.Text("старая задача")),
        )
        AgentSession.messages += agentMessage(
            2L,
            MessageStatus.DONE,
            listOf(ChatPart.Tool(ToolCard("old_tool", "old result", true))),
        )
        AgentSession.messages += ChatMessage(
            3L,
            ChatRole.USER,
            listOf(ChatPart.Text("новая задача")),
        )
        AgentSession.messages += agentMessage(
            4L,
            MessageStatus.DONE,
            listOf(
                ChatPart.Thinking("внутренние рассуждения"),
                ChatPart.Tool(ToolCard("tap(\"OK\")", "нажато", true)),
                ChatPart.Text("сделано"),
            ),
        )
        AgentSession.messages += ChatMessage(
            5L,
            ChatRole.USER,
            listOf(ChatPart.Text("Продолжай")),
        )
        AgentSession.messages += agentMessage(
            6L,
            MessageStatus.DONE,
            listOf(ChatPart.Tool(ToolCard("live_tool", "live step", true))),
        )
        AgentSession.checkpoint = ContextCheckpoint(
            summary = "## Objective\n- модификация игры",
            keepFromId = 3L,
            coveredThroughId = 5L,
        )

        val history = AgentSession.historyForLlm()
        assertEquals(2, history.size)
        val cpTurn = history[0]
        assertTrue(cpTurn.isCheckpoint)
        assertEquals("user", cpTurn.role)
        assertTrue(cpTurn.text.contains("<conversation-checkpoint>"))
        assertTrue(cpTurn.text.contains("модификация игры"))
        assertTrue(cpTurn.text.contains("<recent-context>"))
        assertTrue(cpTurn.text.contains("новая задача"))
        assertTrue(cpTurn.text.contains("tap(\"OK\")"))
        assertTrue(cpTurn.text.contains("сделано"))
        assertTrue(cpTurn.text.contains("Продолжай"))
        assertFalse(cpTurn.text.contains("старая задача"))
        assertFalse(cpTurn.text.contains("old_tool"))
        assertFalse(cpTurn.text.contains("внутренние рассуждения"))

        assertEquals(6L, history[1].id)
        assertFalse(history[1].isCheckpoint)
        assertTrue(history[1].text.contains("live_tool"))
    }

    @Test
    fun selectKeepFromIdKeepsNewestTailWithinBudget() {
        val history = listOf(
            AgentCore.ChatTurn("user", "old", id = 1L),
            AgentCore.ChatTurn("assistant", "assistant step", id = 2L),
            AgentCore.ChatTurn("user", "latest", id = 3L),
        )
        assertEquals(
            1L,
            ContextHistory.selectKeepFromId(history, null, coveredThroughId = 4L, keepTokens = 10_000),
        )
        assertEquals(
            4L,
            ContextHistory.selectKeepFromId(history, null, coveredThroughId = 4L, keepTokens = 1),
        )
        val existing = ContextCheckpoint("s", keepFromId = 2L, coveredThroughId = 4L)
        assertEquals(
            2L,
            ContextHistory.selectKeepFromId(history, existing, coveredThroughId = 4L, keepTokens = 1),
        )
    }

    @Test
    fun deletingCoveredMessageInvalidatesCheckpointButNewerDoesNot() {
        AgentSession.messages += ChatMessage(1L, ChatRole.USER, listOf(ChatPart.Text("задача")))
        AgentSession.messages += agentMessage(
            2L,
            MessageStatus.DONE,
            listOf(ChatPart.Text("ответ")),
        )
        AgentSession.messages += ChatMessage(3L, ChatRole.USER, listOf(ChatPart.Text("дальше")))
        AgentSession.checkpoint = ContextCheckpoint(
            summary = "summary",
            keepFromId = 1L,
            coveredThroughId = 2L,
        )

        assertTrue(AgentSession.deleteMessage(3L))
        assertNotNull(AgentSession.checkpoint)
        assertTrue(AgentSession.deleteMessage(2L))
        assertNull(AgentSession.checkpoint)
    }

    @Test
    fun contextUsageAndManualCompactRequestAreTracked() {
        AgentSession.updateContextUsage(4200, 32_000, true)
        assertEquals(4200, AgentSession.contextUsedTokens)
        assertEquals(32_000, AgentSession.contextLimitTokens)
        assertTrue(AgentSession.contextExact)

        assertFalse(AgentSession.consumeManualCompactRequest())
        AgentSession.requestCompactDuringRun()
        assertTrue(AgentSession.consumeManualCompactRequest())
        assertFalse(AgentSession.consumeManualCompactRequest())

        assertTrue(AgentCore.estimateContextTokens(AgentSession.historyForLlm()) > 0)
    }

    @Test
    fun summaryRendererIncludesReasoningAndToolSteps() {
        val text = ContextCompactor.renderSummaryMessage(
            agentMessage(
                1L,
                MessageStatus.DONE,
                listOf(
                    ChatPart.Thinking("план действий"),
                    ChatPart.Tool(ToolCard("tap(\"OK\")", "нажато", true)),
                    ChatPart.Text("готово"),
                ),
            ),
        )
        assertTrue(text.contains("[Assistant thinking]: план действий"))
        assertTrue(text.contains("[Assistant tool call]: tap(\"OK\")"))
        assertTrue(text.contains("[Tool result]: нажато"))
        assertTrue(text.contains("[Assistant]: готово"))
    }

    @Test
    fun contextOverviewClassifiesRunMessages() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "You are LLDroid"))
            .put(JSONObject().put("role", "system").put("content", "Memory block"))
            .put(JSONObject().put("role", "user").put("content", "<conversation-checkpoint>\nsummary"))
            .put(JSONObject().put("role", "user").put("content", "Goal: open settings"))
            .put(
                JSONObject().put("role", "user")
                    .put("content", "Current app: com.android.settings\nUI:\n[0] Settings"),
            )
            .put(JSONObject().put("role", "assistant").put("content", "{\"action\":\"tap\"}"))
            .put(JSONObject().put("role", "user").put("content", "Tool result: OK"))
        val overview = ContextInspector.fromRunMessages(
            messages = messages,
            usedTokens = 1200,
            limitTokens = 32_000,
            exact = false,
            autoTriggerTokens = 27_000,
        )
        assertEquals(
            listOf("system", "memory", "checkpoint", "goal", "observation", "assistant", "tool"),
            overview.entries.map { it.kind },
        )
        assertTrue(overview.live)
        assertEquals(1200, overview.usedTokens)
        assertEquals(27_000, overview.autoTriggerTokens)
        assertEquals(3, overview.percent)
        assertTrue(overview.entries.all { it.tokens > 0 })
    }

    @Test
    fun contextOverviewFromHistoryIncludesCheckpointAndTriggers() {
        AgentSession.messages += ChatMessage(1L, ChatRole.USER, listOf(ChatPart.Text("сделай")))
        AgentSession.messages += agentMessage(
            2L,
            MessageStatus.DONE,
            listOf(ChatPart.Text("готово")),
        )
        AgentSession.checkpoint = ContextCheckpoint(
            summary = "## Objective\n- сделать",
            keepFromId = 1L,
            coveredThroughId = 1L,
        )
        val overview = AgentSession.buildContextOverview()
        assertFalse(overview.live)
        assertEquals(listOf("system", "skills", "mcp", "checkpoint", "history_assistant"), overview.entries.map { it.kind })
        assertTrue(overview.usedTokens > 0)
        assertTrue(overview.limitTokens >= 8_192)
        assertTrue(overview.autoTriggerTokens in 4_096 until overview.limitTokens)

        AgentSession.clearCheckpoint()
        assertNull(AgentSession.checkpoint)
        val raw = AgentSession.buildContextOverview()
        assertEquals(listOf("system", "skills", "mcp", "history_user", "history_assistant"), raw.entries.map { it.kind })
    }
}
