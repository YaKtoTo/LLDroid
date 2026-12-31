package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenBudgetTest {
    @Test
    fun emptyTextIsZero() {
        assertEquals(0, TokenBudget.estimateText(""))
    }

    @Test
    fun asciiTextIsAboutFourCharsPerToken() {
        val tokens = TokenBudget.estimateText("The quick brown fox jumps over the lazy dog.")
        assertTrue("tokens=$tokens", tokens in 10..14)
    }

    @Test
    fun cyrillicCostsMoreThanAscii() {
        val ascii = TokenBudget.estimateText("a".repeat(100))
        val cyrillic = TokenBudget.estimateText("я".repeat(100))
        assertTrue("ascii=$ascii cyrillic=$cyrillic", cyrillic > ascii)
    }

    @Test
    fun cjkCostsAtLeastOneTokenPerChar() {
        val tokens = TokenBudget.estimateText("漢字テスト")
        assertTrue("tokens=$tokens", tokens >= 5)
    }

    @Test
    fun estimateIncludesMessageOverheadAndRatio() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "user").put("content", "hello world"))
        val raw = TokenBudget.rawEstimate(messages)
        assertTrue(raw > 5)
        val doubled = TokenBudget.estimate(messages, ratio = 2f)
        assertTrue("doubled=$doubled raw=$raw", doubled > raw)
    }

    @Test
    fun imageAddsTokens() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "user").put("content", "look"))
        val without = TokenBudget.estimate(messages)
        val with = TokenBudget.estimate(messages, image = true)
        assertEquals(TokenBudget.IMAGE_TOKENS, with - without)
    }

    @Test
    fun triggerLeavesRoomForOutput() {
        val million = TokenBudget.compactTrigger(1_048_576, 4096)
        assertEquals(891_289, million)
        val small = TokenBudget.compactTrigger(8_192, 4096)
        assertEquals(4_096, small)
        val medium = TokenBudget.compactTrigger(128_000, 4096)
        assertEquals(108_800, medium)
    }

    @Test
    fun calibrationMovesTowardsSampleAndClamps() {
        val up = TokenBudget.calibratedRatio(1f, 100, 150)
        assertTrue("up=$up", up > 1f && up < 1.5f)
        val high = TokenBudget.calibratedRatio(1f, 1, 1000)
        assertTrue("high=$high", high in 1f..3f)
        val low = TokenBudget.calibratedRatio(1f, 1000, 1)
        assertTrue("low=$low", low in 0.5f..1f)
    }

    @Test
    fun parseContextHintReadsProviderFields() {
        assertEquals(
            1_048_576,
            ContextWindow.parseHint(JSONObject().put("context_window", 1_048_576)),
        )
        assertEquals(
            200_000,
            ContextWindow.parseHint(JSONObject().put("max_input_tokens", 200_000)),
        )
        assertEquals(
            1_048_576,
            ContextWindow.parseHint(JSONObject().put("inputTokenLimit", 1_048_576)),
        )
        assertEquals(
            131_072,
            ContextWindow.parseHint(
                JSONObject().put("limits", JSONObject().put("context_length", 131_072)),
            ),
        )
        assertNull(ContextWindow.parseHint(JSONObject().put("context_window", 12)))
        assertNull(ContextWindow.parseHint(JSONObject()))
    }

    @Test
    fun parseLlamaCppMetaNctxInsteadOfTrainingContext() {
        val item = JSONObject(
            """{"id":"ggml-org/gemma-4-E4B-it-GGUF:Q4_0","meta":{"n_ctx":16384,"n_ctx_train":131072}}""",
        )
        assertEquals(16_384, ContextWindow.parseHint(item))
        // Только n_ctx_train использовать нельзя: это максимум обучения, а не сервер.
        assertNull(
            ContextWindow.parseHint(
                JSONObject("""{"meta":{"n_ctx_train":131072}}"""),
            ),
        )
        assertEquals(8_192, ContextWindow.parseHint(JSONObject("""{"n_ctx":8192}""")))
        assertEquals(
            16_384,
            ContextWindow.parseHint(JSONObject("""{"meta":{"n_ctx":"16384.0"}}""")),
        )
        assertEquals(
            8_192,
            ContextWindow.parseHint(
                JSONObject("""{"meta":{"n_ctx":null},"n_ctx":8192}"""),
            ),
        )
        assertEquals(
            4_096,
            ContextWindow.parseHint(JSONObject("""{"meta":{"n_ctx":4096}}""")),
        )
    }

    @Test
    fun recognizesLlamaCppOverflowMessagesAndLimits() {
        val message = "the request exceeds the available context size (4096 tokens)"
        assertTrue(ContextWindow.isOverflowError(message))
        assertEquals(4_096, ContextWindow.parseErrorLimit(message))
    }

    @Test
    fun heuristicKnowsMajorFamilies() {
        val deepseek = ProviderConfig(
            id = "deepseek",
            label = "DeepSeek",
            kind = ProviderKind.DEEPSEEK,
            builtIn = true,
        )
        assertEquals(1_048_576, ContextWindow.heuristic(deepseek, "deepseek-v4-pro"))
        assertEquals(131_072, ContextWindow.heuristic(deepseek, "deepseek-v3"))
        val claude = deepseek.copy(id = "claude", kind = ProviderKind.CLAUDE)
        assertEquals(200_000, ContextWindow.heuristic(claude, "claude-opus-4-5"))
        val gemini = deepseek.copy(id = "gemini", kind = ProviderKind.GEMINI)
        assertEquals(1_048_576, ContextWindow.heuristic(gemini, "gemini-3-pro"))
    }

    @Test
    fun nvidiaModelsUseKnownContextWindows() {
        val provider = ProviderConfig(
            id = "nvidia",
            label = "NVIDIA",
            kind = ProviderKind.NVIDIA,
            builtIn = true,
        )
        assertEquals(
            1_000_000,
            ContextWindow.resolve(provider, "nvidia/nemotron-3-ultra-550b-a55b"),
        )
        assertEquals(
            256_000,
            ContextWindow.resolve(provider, "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"),
        )
        assertEquals(
            262_144,
            ContextWindow.resolve(provider, "nvidia/nemotron-3.5-lightning-30b-a3b"),
        )
        assertEquals(65_536, ContextWindow.resolve(provider, "nvidia/nemotron-3.5-bolt-e4b"))
        assertEquals(8_192, ContextWindow.resolve(provider, "nvidia/riva-translate-4b-instruct-v2"))
        assertEquals(131_072, ContextWindow.resolve(provider, "nvidia/ising-calibration-1.5-31b"))
        assertEquals(
            1_048_576,
            ContextWindow.resolve(provider, "thinkingmachines/inkling-2-small"),
        )
        assertEquals(262_144, ContextWindow.resolve(provider, "poolside/laguna-xs-2.1"))
        assertEquals(1_048_576, ContextWindow.resolve(provider, "moonshotai/kimi-k3.1-pro"))
        assertEquals(
            262_144,
            ContextWindow.resolve(provider, "minimaxai/minimax-m3.1-flash"),
        )
        assertEquals(1_000_000, ContextWindow.resolve(provider, "z-ai/glm-5.3-flash"))
        assertEquals(131_072, ContextWindow.resolve(provider, "google/gemma-3-12b-it"))
        assertEquals(131_072, ContextWindow.resolve(provider, "unknown/model"))
    }

    @Test
    fun modelsDevCatalogLookupAndParsing() {
        val nvidia = ProviderConfig(
            id = "nvidia",
            label = "NVIDIA",
            kind = ProviderKind.NVIDIA,
            builtIn = true,
        )
        val map = mapOf(
            "nvidia|thinkingmachines/inkling-2-small" to 1_048_576,
            "nvidia|nvidia/ising-calibration-1.5-31b" to 131_072,
            "nvidia|nvidia/nemotron-3-nano-omni-30b-a3b-reasoning" to 256_000,
            "nvidia|poolside/laguna-xs-2.1" to 262_144,
            "nvidia|nvidia/nemotron-3.5-bolt-e4b" to 65_536,
            "nvidia|nvidia/riva-translate-4b-instruct-v2" to 8_192,
        )
        assertEquals(
            1_048_576,
            ModelsDevCatalog.lookup(map, nvidia, "thinkingmachines/inkling-2-small"),
        )
        assertEquals(
            131_072,
            ModelsDevCatalog.lookup(map, nvidia, "nvidia/ising-calibration-1.5-31b"),
        )
        assertEquals(
            256_000,
            ModelsDevCatalog.lookup(map, nvidia, "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning"),
        )
        assertEquals(
            262_144,
            ModelsDevCatalog.lookup(map, nvidia, "poolside/laguna-xs-2.1"),
        )
        assertEquals(
            65_536,
            ModelsDevCatalog.lookup(map, nvidia, "nvidia/nemotron-3.5-bolt-e4b"),
        )
        assertEquals(
            8_192,
            ModelsDevCatalog.lookup(map, nvidia, "nvidia/riva-translate-4b-instruct-v2"),
        )
        assertNull(ModelsDevCatalog.lookup(map, nvidia, "nvidia/unknown-model"))

        val gemini = nvidia.copy(id = "gemini", kind = ProviderKind.GEMINI)
        val claude = nvidia.copy(id = "claude", kind = ProviderKind.CLAUDE)
        assertEquals("google", ModelsDevCatalog.catalogProviderId(gemini))
        assertEquals("anthropic", ModelsDevCatalog.catalogProviderId(claude))

        // Каталог — только фолбэк, если провайдер не передал окно (и нет сохранённого).
        assertEquals(131_072, ContextWindow.chooseWindow(131_072, 1_048_576, 1_000_000))
        assertEquals(262_144, ContextWindow.chooseWindow(0, 262_144, 131_072))
        assertEquals(131_072, ContextWindow.chooseWindow(0, null, 131_072))

        val parsed = ModelsDevCatalog.parseContextMap("""{"nvidia|m":131072,"bad":10}""")
        assertEquals(mapOf("nvidia|m" to 131_072), parsed)

        val api = ModelsDevCatalog.parseModelsDevApi(
            """{"nvidia":{"models":{"m1":{"limit":{"context":8192}}},"x":{"limit":{"context":0}}}},"empty":{}}""",
        )
        assertEquals(mapOf("nvidia|m1" to 8_192), api)
    }

    @Test
    fun recognizesContextOverflowErrors() {
        assertTrue(
            ContextWindow.isOverflowError(
                "HTTP 400 - This model's maximum context length is 131072 tokens. " +
                    "However, you requested 150000 tokens",
            ),
        )
        assertTrue(
            ContextWindow.isOverflowError(
                "HTTP 400 - prompt is too long: 213456 tokens > 200000 maximum",
            ),
        )
        assertTrue(ContextWindow.isOverflowError("context_length_exceeded"))
        assertTrue(ContextWindow.isOverflowError("reduce the length of the messages"))
        assertTrue(!ContextWindow.isOverflowError("HTTP 400 - invalid API key"))
        assertTrue(!ContextWindow.isOverflowError("HTTP 429 - rate limit exceeded"))
    }

    @Test
    fun parsesOverflowLimitFromProviderError() {
        assertEquals(
            131_072,
            ContextWindow.parseErrorLimit(
                "HTTP 400 - This model's maximum context length is 131072 tokens. " +
                    "However, you requested 150000 tokens",
            ),
        )
        assertEquals(
            200_000,
            ContextWindow.parseErrorLimit("prompt is too long: 213456 tokens > 200000 maximum"),
        )
        assertEquals(
            128_000,
            ContextWindow.parseErrorLimit("maximum context length is 128000"),
        )
        assertNull(ContextWindow.parseErrorLimit("HTTP 400 - invalid API key"))
    }

    @Test
    fun resolveFallsBackToHeuristicWithoutPrefs() {
        val provider = ProviderConfig(
            id = "test-provider",
            label = "Test",
            kind = ProviderKind.CUSTOM_OPENAI,
            builtIn = false,
        )
        val tokens = ContextWindow.resolve(provider, "some-model")
        assertNotNull(tokens)
        assertEquals(ContextWindow.DEFAULT_TOKENS, tokens)
    }
}
