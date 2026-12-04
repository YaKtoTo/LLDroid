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

