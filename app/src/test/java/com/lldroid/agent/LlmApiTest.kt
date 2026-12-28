package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LlmApiTest {
    @Test
    fun customBaseUrlIsTreatedAsReadyPrefix() {
        assertEquals(
            "https://host.example/v2/chat/completions",
            LlmApi.normalizeChatUrl("https://host.example/v2"),
        )
        assertEquals(
            "https://host.example/v2/models",
            LlmApi.modelsUrl("https://host.example/v2"),
        )
        assertEquals(
            "https://host.example/v1/chat/completions",
            LlmApi.normalizeChatUrl("https://host.example"),
        )
        assertEquals(
            "https://host.example/v1/models",
            LlmApi.modelsUrl("https://host.example"),
        )
        assertEquals(
            "https://host.example/v2/chat/completions",
            LlmApi.normalizeChatUrl("https://host.example/v2/chat/completions"),
        )
        assertEquals(
            "https://host.example/v2/models",
            LlmApi.modelsUrl("https://host.example/v2/chat/completions"),
        )
    }

    @Test
    fun httpIsAllowedOnlyForLocalOrPrivateHosts() {
        assertTrue(LlmApi.isAllowedHttpBaseUrl("https://api.example.com/v1"))
        assertTrue(LlmApi.isAllowedHttpBaseUrl("http://localhost:11434/v1"))
        assertTrue(LlmApi.isAllowedHttpBaseUrl("http://127.0.0.1:8080/v1"))
        assertTrue(LlmApi.isAllowedHttpBaseUrl("http://192.168.1.10:1234/v1"))
        assertTrue(LlmApi.isAllowedHttpBaseUrl("http://10.0.2.2:8080/v1"))
        assertTrue(LlmApi.isAllowedHttpBaseUrl("http://[::1]:1234/v1"))
        assertFalse(LlmApi.isAllowedHttpBaseUrl("http://api.example.com/v1"))
        assertFalse(LlmApi.isAllowedHttpBaseUrl("http://8.8.8.8/v1"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun publicHttpBaseUrlIsRejected() {
        LlmApi.normalizeChatUrl("http://api.example.com/v1")
    }

    @Test
    fun geminiSyntheticEdgesUsePartsFormat() {
        val messages = JSONArray().put(
            JSONObject()
                .put("role", "assistant")
                .put(
                    "parts",
                    JSONArray().put(JSONObject().put("text", "hi")),
                ),
        )
        val out = LlmApi.ensureUserEdges(messages) {
            JSONObject().put("role", "user").put(
                "parts",
                JSONArray().put(JSONObject().put("text", "Continue.")),
            )
        }
        assertEquals(3, out.length())
        val first = out.getJSONObject(0)
        assertEquals("user", first.optString("role"))
        assertTrue(first.has("parts"))
        assertFalse(first.has("content"))
        assertEquals("assistant", out.getJSONObject(1).optString("role"))
        val last = out.getJSONObject(2)
        assertEquals("user", last.optString("role"))
        assertTrue(last.has("parts"))
        assertFalse(last.has("content"))
    }
}
