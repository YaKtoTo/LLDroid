package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmReasoningTest {
    private val lt = "<"
    private val gt = ">"

    private fun thinkTag(body: String): String = "${lt}think${gt}$body${lt}/think${gt}"

    @Test
    fun splitsThinkTags() {
        val (content, reasoning) = LlmReasoning.splitThinkTags(
            "plan here ${thinkTag("step one\nstep two")} then {\"action\":\"reply\"}",
        )
        assertEquals("plan here  then {\"action\":\"reply\"}", content)
        assertEquals("step one\nstep two", reasoning)
    }

    @Test
    fun keepsUnclosedThinkAsReasoning() {
        val (content, reasoning) = LlmReasoning.splitThinkTags(
            "prefix ${lt}think${gt} truncated reasoning",
        )
        assertEquals("prefix", content)
        assertEquals("truncated reasoning", reasoning)
    }

    @Test
    fun parsesOpenAiReasoningContent() {
        val reply = LlmReasoning.openAi(
            """
            {"choices":[{"message":{
              "role":"assistant",
              "content":"{\"action\":\"reply\",\"params\":{\"text\":\"hi\"}}",
              "reasoning_content":"I should greet the user."
            }}]}
            """.trimIndent(),
        )
        assertEquals("{\"action\":\"reply\",\"params\":{\"text\":\"hi\"}}", reply.content)
        assertEquals("I should greet the user.", reply.reasoning)
    }

    @Test
    fun parsesOpenAiReasoningSummaryArray() {
        val reply = LlmReasoning.openAi(
            """
            {"choices":[{"message":{
              "content":"ok",
              "reasoning":[{"type":"reasoning.summary","summary":[
                {"type":"summary_text","text":"first"},{"type":"summary_text","text":"second"}
              ]}]
            }}]}
            """.trimIndent(),
        )
        assertEquals("ok", reply.content)
        assertEquals("first\nsecond", reply.reasoning)
    }

    @Test
    fun joinsOpenAiContentPartsWithSeparator() {
        val reply = LlmReasoning.openAi(
            """
            {"choices":[{"message":{
              "content":[
                {"type":"text","text":"Hello"},
                {"type":"text","text":"World"}
              ]
            }}]}
            """.trimIndent(),
        )
        assertEquals("Hello\nWorld", reply.content)
    }

    @Test
    fun joinsClaudeAndGeminiTextBlocksWithSeparator() {
        val claude = LlmReasoning.claude(
            """{"content":[{"type":"text","text":"Hello"},{"type":"text","text":"World"}]}""",
        )
        assertEquals("Hello\nWorld", claude.content)
        val gemini = LlmReasoning.gemini(
            """{"candidates":[{"content":{"parts":[{"text":"Hello"},{"text":"World"}]}}]}""",
        )
        assertEquals("Hello\nWorld", gemini.content)
    }

    @Test
    fun combinesNativeReasoningAndThinkTags() {
        val content = "${thinkTag("reasoning from tags")} {\"action\":\"done\"}"
        val body = JSONObject()
            .put(
                "choices",
                JSONArray().put(
                    JSONObject().put(
                        "message",
                        JSONObject()
                            .put("content", content)
                            .put("reasoning_content", "native"),
                    ),
                ),
            )
            .toString()
        val reply = LlmReasoning.openAi(body)
        assertEquals("{\"action\":\"done\"}", reply.content)
        assertTrue(reply.reasoning.startsWith("native"))
        assertTrue(reply.reasoning.contains("reasoning from tags"))
    }

    @Test
    fun parsesClaudeThinkingBlocks() {
        val reply = LlmReasoning.claude(
            """
            {"content":[
              {"type":"thinking","thinking":"Let me think."},
              {"type":"text","text":"{\"action\":\"reply\"}"}
            ]}
            """.trimIndent(),
        )
        assertEquals("{\"action\":\"reply\"}", reply.content)
        assertEquals("Let me think.", reply.reasoning)
    }

    @Test
    fun exposesFinishReasonForTruncationDetection() {
        val openAi = LlmReasoning.openAi(
            """{"choices":[{"finish_reason":"length","message":{"content":"{\"action\":"}}]}""",
        )
        assertTrue(openAi.isTruncated)
        val claude = LlmReasoning.claude(
            """{"stop_reason":"max_tokens","content":[{"type":"text","text":"{"}]}""",
        )
        assertTrue(claude.isTruncated)
        val gemini = LlmReasoning.gemini(
            """{"candidates":[{"finishReason":"MAX_TOKENS","content":{"parts":[{"text":"{"}]}}]}""",
        )
        assertTrue(gemini.isTruncated)
        val normal = LlmReasoning.openAi(
            """{"choices":[{"finish_reason":"stop","message":{"content":"ok"}}]}""",
        )
        assertTrue(!normal.isTruncated)
    }

    @Test
    fun parsesGeminiThoughtParts() {
        val reply = LlmReasoning.gemini(
            """
            {"candidates":[{"content":{"parts":[
              {"text":"considering the screen","thought":true},
              {"text":"{\"action\":\"done\"}"}
            ]}}]}
            """.trimIndent(),
        )
        assertEquals("{\"action\":\"done\"}", reply.content)
        assertEquals("considering the screen", reply.reasoning)
    }
}
