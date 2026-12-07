package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSupportTest {
    @Test
    fun deepSeekVisionIsNameBased() {
        assertTrue(ModelSupport.supportsVision(LlmProvider.DEEPSEEK, "deepseek-flash"))
        assertTrue(
            ModelSupport.supportsVision(
                LlmProvider.DEEPSEEK,
                "deepseek-v4-flash-vision-exp",
            ),
        )
        assertFalse(ModelSupport.supportsVision(LlmProvider.DEEPSEEK, "deepseek-v4-pro"))
        assertFalse(ModelSupport.supportsVision(LlmProvider.DEEPSEEK, "my-custom-model"))
    }

    @Test
    fun otherBuiltInProvidersSupportVision() {
        assertTrue(ModelSupport.supportsVision(LlmProvider.OPENAI, "gpt-anything"))
        assertTrue(ModelSupport.supportsVision(LlmProvider.CLAUDE, "claude-anything"))
        assertTrue(ModelSupport.supportsVision(LlmProvider.GEMINI, "gemini-anything"))
    }

    @Test
    fun nvidiaVisionIsNameBased() {
        assertTrue(
            ModelSupport.supportsVision(
                LlmProvider.NVIDIA,
                "meta/llama-3.2-90b-vision-instruct",
            ),
        )
        assertTrue(ModelSupport.supportsVision(LlmProvider.NVIDIA, "nvidia/vila"))
        assertTrue(ModelSupport.supportsVision(LlmProvider.NVIDIA, "llava-v1.6"))
        assertTrue(
            ModelSupport.supportsVision(LlmProvider.NVIDIA, "nvidia/multimodal-model"),
        )
        assertTrue(ModelSupport.supportsVision(LlmProvider.NVIDIA, "nvidia/nvclip"))
        assertTrue(
            ModelSupport.supportsVision(
                LlmProvider.NVIDIA,
                "nvidia/cosmos-reason2-8b",
            ),
        )
        assertTrue(
            ModelSupport.supportsVision(
                LlmProvider.NVIDIA,
                "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning",
            ),
        )
        assertFalse(
            ModelSupport.supportsVision(
                LlmProvider.NVIDIA,
                "meta/llama-3.1-70b-instruct",
            ),
        )
        assertFalse(
            ModelSupport.supportsVision(
                LlmProvider.NVIDIA,
                "nvidia/llama-3.1-nemotron-70b-instruct",
            ),
        )
    }

    @Test
    fun nvidiaProviderConfigIsBuiltIn() {
        val provider = ProviderConfig.builtIn(LlmProvider.NVIDIA)
        assertEquals("nvidia", provider.id)
        assertEquals(ProviderKind.NVIDIA, provider.kind)
        assertTrue(provider.builtIn)
    }

    @Test
    fun builtInKindsAreMapped() {
        assertEquals(ProviderKind.GEMINI, ProviderConfig.builtIn(LlmProvider.GEMINI).kind)
        assertEquals(ProviderKind.CLAUDE, ProviderConfig.builtIn(LlmProvider.CLAUDE).kind)
        assertEquals(ProviderKind.OPENAI, ProviderConfig.builtIn(LlmProvider.OPENAI).kind)
        assertEquals(ProviderKind.DEEPSEEK, ProviderConfig.builtIn(LlmProvider.DEEPSEEK).kind)
        assertEquals(ProviderKind.NVIDIA, ProviderConfig.builtIn(LlmProvider.NVIDIA).kind)
    }

    @Test
    fun customProviderVisionComesFromConfig() {
        val vision = ProviderConfig.custom(
            id = "custom-1",
            label = "Local",
            baseUrl = "http://127.0.0.1:1234/v1",
            vision = true,
        )
        assertTrue(ModelSupport.supportsVision(vision, "anything"))
        assertFalse(ModelSupport.supportsVision(vision.copy(vision = false), "anything"))
    }

    @Test
    fun legacyDeepSeekIdsMigrateToFlash() {
        listOf(
            "deepseek-chat",
            "deepseek-reasoner",
            "deepseek-v4-flash",
            "deepseek-v4-flash-vision-exp",
        ).forEach { legacy ->
            assertEquals("deepseek-flash", ModelSupport.migrateDeepSeek(legacy))
        }
        assertEquals("deepseek-v4-pro", ModelSupport.migrateDeepSeek("deepseek-v4-pro"))
    }

    @Test
    fun customProviderJsonRoundTrip() {
        val original = ProviderConfig.custom(
            id = "custom-42",
            label = "OpenRouter",
            baseUrl = "https://openrouter.ai/api/v1",
            vision = false,
        )
        val restored = ProviderConfig.fromJson(original.toJson())
        assertNotNull(restored)
        assertEquals(original, restored)
    }
}

