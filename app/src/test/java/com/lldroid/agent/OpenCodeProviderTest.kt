package com.lldroid.agent

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodeProviderTest {
    @Test
    fun registryContainsOpenCode() {
        assertTrue(LlmProvider.entries.any { it.id == OpenCodeProvider.ID })
        assertEquals(LlmProvider.OPENCODE, LlmProvider.fromId("opencode"))
        assertEquals("opencode", LlmProvider.OPENCODE.id)
        assertEquals(OpenCodeProvider.LABEL, LlmProvider.OPENCODE.label)
    }

    @Test
    fun builtInConfigUsesOpenAiCompatibleZenEndpoint() {
        val config = ProviderConfig.builtIn(LlmProvider.OPENCODE)
        assertEquals("opencode", config.id)
        assertEquals(OpenCodeProvider.LABEL, config.label)
        assertEquals("https://opencode.ai/zen/v1", config.baseUrl)
        assertEquals(
            "https://opencode.ai/zen/v1/chat/completions",
            OpenCodeProvider.CHAT_COMPLETIONS_URL,
        )
        assertEquals("https://opencode.ai/zen/v1/models", OpenCodeProvider.MODELS_URL)
        // OpenAI-совместимый транспорт и /models работают через CUSTOM_OPENAI.
        assertEquals(ProviderKind.CUSTOM_OPENAI, config.kind)
        assertTrue(config.builtIn)
    }

    @Test
    fun openCodeUsesExistingModelHeuristicsAndModelsDevCatalogId() {
        val config = ProviderConfig.builtIn(LlmProvider.OPENCODE)
        assertTrue(ModelSupport.supportsVision(config, "gpt-5"))
        assertTrue(ModelSupport.supportsReasoning(config, "gpt-5"))
        assertTrue(ModelSupport.supportsReasoning(config, "kimi-k2-thinking"))
        assertFalse(ModelSupport.supportsReasoning(config, "text-embedding-3-small"))

        assertEquals("opencode", ModelsDevCatalog.catalogProviderId(config))
        val catalog = mapOf(
            "opencode|gpt-5" to 400_000,
            "opencode|claude-sonnet-4-6" to 1_000_000,
        )
        assertEquals(400_000, ModelsDevCatalog.lookup(catalog, config, "gpt-5"))
        assertEquals(
            1_000_000,
            ModelsDevCatalog.lookup(catalog, config, "claude-sonnet-4-6"),
        )
    }

    @Test
    fun providerRegistryIncludesOpenCodeWithoutChangingDefault() {
        val prefs = InMemoryPrefs()
        withPrefs(prefs) {
            assertEquals("deepseek", SettingsManager.providerId)
            assertEquals("deepseek", SettingsManager.activeProvider().id)

            val providers = SettingsManager.providers()
            assertEquals(
                listOf("gemini", "claude", "openai", "deepseek", "nvidia", "opencode"),
                providers.map { it.id },
            )
            val openCode = SettingsManager.provider("opencode")
            assertEquals(ProviderKind.CUSTOM_OPENAI, openCode.kind)
            assertEquals(OpenCodeProvider.BASE_URL, openCode.baseUrl)
            assertTrue(openCode.builtIn)

            // Неизвестный id по-прежнему откатывается на DeepSeek.
            assertEquals("deepseek", SettingsManager.provider("missing").id)
        }
    }

    @Test
    fun keysAndModelsAreScopedByProviderId() {
        val prefs = InMemoryPrefs()
        withPrefs(prefs) {
            SettingsManager.setApiKey(LlmProvider.OPENCODE, "zen-key")
            SettingsManager.setModel(LlmProvider.OPENCODE, "claude-sonnet-4-6")
            SettingsManager.setModels(
                OpenCodeProvider.ID,
                listOf("claude-sonnet-4-6", "gpt-5", "gpt-5"),
            )
            SettingsManager.setContextWindow(OpenCodeProvider.ID, "gpt-5", 400_000)

            SettingsManager.setApiKey(LlmProvider.DEEPSEEK, "deepseek-key")
            SettingsManager.setModel(LlmProvider.DEEPSEEK, "deepseek-flash")

            assertTrue(prefs.contains(OpenCodeProvider.API_KEY_PREF))
            assertTrue(prefs.contains(OpenCodeProvider.MODEL_PREF))
            assertTrue(prefs.contains("api_key_deepseek"))
            assertTrue(prefs.contains("model_deepseek"))

            SettingsManager.providerId = OpenCodeProvider.ID
            assertEquals("opencode", SettingsManager.activeProvider().id)
            assertEquals("zen-key", SettingsManager.apiKey(SettingsManager.provider("opencode")))
            assertEquals(
                listOf("claude-sonnet-4-6", "gpt-5"),
                SettingsManager.models(OpenCodeProvider.ID),
            )
            assertEquals(
                "claude-sonnet-4-6",
                SettingsManager.model(SettingsManager.provider("opencode")),
            )
            assertEquals(
                400_000,
                SettingsManager.contextWindow(OpenCodeProvider.ID, "gpt-5"),
            )

            // Слоты других провайдеров не пересекаются с OpenCode.
            assertEquals("deepseek-key", SettingsManager.apiKey("deepseek"))
            assertEquals("deepseek-flash", SettingsManager.model("deepseek"))
            assertEquals(0, SettingsManager.contextWindow("deepseek", "gpt-5"))
        }
    }

    @Test
    fun existingSavedDeepSeekPreferencesStillWork() {
        val prefs = InMemoryPrefs()
        prefs.values["llm_provider"] = "deepseek"
        prefs.values["api_key_deepseek"] = "saved-key"
        prefs.values["model_deepseek"] = "deepseek-flash"
        withPrefs(prefs) {
            assertEquals("deepseek", SettingsManager.providerId)
            assertEquals("saved-key", SettingsManager.apiKey(LlmProvider.DEEPSEEK))
            assertEquals("deepseek-flash", SettingsManager.model(LlmProvider.DEEPSEEK))
            assertTrue(LlmProvider.entries.map { it.id }.containsAll(
                listOf("gemini", "claude", "openai", "deepseek", "nvidia"),
            ))
        }
    }

    private fun withPrefs(prefs: InMemoryPrefs, block: () -> Unit) {
        val field = SettingsManager::class.java.getDeclaredField("prefs")
        field.isAccessible = true
        val previous = field.get(null)
        field.set(null, prefs)
        try {
            block()
        } finally {
            field.set(null, previous)
        }
    }

    private class InMemoryPrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = HashMap(values)

        override fun getString(key: String?, defValue: String?): String? =
            values[key] as? String ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(
            key: String?,
            defValues: MutableSet<String>?,
        ): MutableSet<String>? = values[key] as? MutableSet<String> ?: defValues

        override fun getInt(key: String?, defValue: Int): Int =
            values[key] as? Int ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            values[key] as? Long ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            values[key] as? Float ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            values[key] as? Boolean ?: defValue

        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = Editor()

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        private inner class Editor : SharedPreferences.Editor {
            private val changes = mutableMapOf<String, Any?>()
            private val removals = mutableSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?,
            ): SharedPreferences.Editor {
                if (key != null) changes[key] = values?.toMutableSet()
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) changes[key] = value
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) {
                    removals += key
                    changes.remove(key)
                }
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clearAll = true
                changes.clear()
                return this
            }

            override fun commit(): Boolean {
                apply()
                return true
            }

            override fun apply() {
                if (clearAll) values.clear()
                removals.forEach { values.remove(it) }
                changes.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
            }
        }
    }
}
