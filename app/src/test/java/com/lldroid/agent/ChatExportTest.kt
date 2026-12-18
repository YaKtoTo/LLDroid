package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatExportTest {
    private fun sampleMessages(): List<ChatMessage> = listOf(
        ChatMessage(
            id = 0L,
            role = ChatRole.AGENT,
            parts = listOf(ChatPart.Text("LLDroid готов.")),
        ),
        ChatMessage(
            id = 1L,
            role = ChatRole.USER,
            parts = listOf(
                ChatPart.Text("Открой настройки"),
                ChatPart.AttachmentPart(
                    Attachment("/tmp/a.png", "a.png", "image/png", 123L),
                ),
            ),
            createdAt = 1_700_000_000_000L,
        ),
        ChatMessage(
            id = 2L,
            role = ChatRole.AGENT,
            parts = listOf(
                ChatPart.Thinking("план"),
                ChatPart.Tool(ToolCard("launch_app(settings)", "OK", true)),
                ChatPart.Text("Готово"),
            ),
            createdAt = 1_700_000_010_000L,
            model = "deepseek-flash",
        ),
    )

    @Test
    fun markdownSkipsGreetingAndKeepsDialogue() {
        val md = ChatExport.toMarkdown("Мой чат", sampleMessages())
        assertTrue(md.startsWith("# Мой чат"))
        assertTrue(md.contains("## Пользователь"))
        assertTrue(md.contains("Открой настройки"))
        assertTrue(md.contains("Вложение: a.png"))
        assertTrue(md.contains("## LLDroid"))
        assertTrue(md.contains("Готово"))
        assertTrue(!md.contains("LLDroid готов."))
    }

    @Test
    fun markdownFallsBackToThinkingWhenNoText() {
        val msg = ChatMessage(
            id = 1L,
            role = ChatRole.AGENT,
            parts = listOf(ChatPart.Thinking("только мысли")),
        )
        val md = ChatExport.toMarkdown("", listOf(msg))
        assertTrue(md.contains("только мысли"))
    }

    @Test
    fun jsonContainsStructAndMetadata() {
        val json = JSONObject(ChatExport.toJson("Чат", sampleMessages()))
        assertEquals("Чат", json.getString("title"))
        val messages = json.getJSONArray("messages")
        assertEquals(2, messages.length())
        val agent = messages.getJSONObject(1)
        assertEquals("AGENT", agent.getString("role"))
        assertEquals("deepseek-flash", agent.getString("model"))
        val parts = agent.getJSONArray("parts")
        assertEquals(3, parts.length())
        assertEquals("tool", parts.getJSONObject(1).getString("type"))
        assertEquals("launch_app(settings)", parts.getJSONObject(1).getString("title"))
        val user = messages.getJSONObject(0)
        assertEquals("attachment", user.getJSONArray("parts").getJSONObject(1).getString("type"))
    }
}
