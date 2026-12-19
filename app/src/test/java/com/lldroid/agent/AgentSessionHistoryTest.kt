package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AgentSessionHistoryTest {
    @Before
    fun reset() {
        AgentSession.messages.clear()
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
}
