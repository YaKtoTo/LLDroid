package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPickerStateTest {
    private val deepseek = ProviderConfig.builtIn(LlmProvider.DEEPSEEK)
    private val openai = ProviderConfig.builtIn(LlmProvider.OPENAI)
    private val custom = ProviderConfig.custom(
        id = "custom-1",
        label = "Local",
        baseUrl = "http://127.0.0.1:1234/v1",
        vision = false,
    )

    private fun baseState(expanded: Set<String> = emptySet()): ModelPickerState =
        ModelPickerState.create(
            providers = listOf(deepseek, openai, custom),
            activeProviderId = deepseek.id,
            selectedModels = mapOf(
                deepseek.id to "deepseek-flash",
                openai.id to "gpt-5",
            ),
            modelsByProvider = mapOf(
                deepseek.id to listOf("deepseek-flash", "deepseek-v4-pro"),
                openai.id to listOf("gpt-4o", "gpt-5"),
                custom.id to listOf("local-model"),
            ),
            expandedProviderIds = expanded,
        )

    @Test
    fun currentProviderModelsComeFirst() {
        val state = baseState()
        assertEquals(deepseek, state.activeProvider)
        assertEquals(listOf("deepseek-flash", "deepseek-v4-pro"), state.currentModels)
        assertEquals(listOf(openai, custom), state.otherProviders)
        assertEquals(listOf("gpt-4o", "gpt-5"), state.modelsFor(openai.id))
        assertEquals(emptyList<String>(), state.modelsFor("missing"))
        assertEquals("deepseek-flash", state.currentModel)
    }

    @Test
    fun selectedModelIsReportedPerProvider() {
        val state = baseState()
        assertTrue(state.isSelected(deepseek.id, "deepseek-flash"))
        assertFalse(state.isSelected(deepseek.id, "deepseek-v4-pro"))
        assertTrue(state.isSelected(openai.id, "gpt-5"))
        assertTrue(state.isSelected(openai.id, " gpt-5 "))
        assertFalse(state.isSelected(openai.id, "gpt-4o"))
        assertFalse(state.isSelected(custom.id, "local-model"))
    }

    @Test
    fun selectingCurrentProviderModelUpdatesSelectionOnly() {
        val state = baseState()
        val next = state.selectModel(deepseek.id, "deepseek-v4-pro")
        assertEquals(deepseek.id, next.activeProviderId)
        assertEquals("deepseek-v4-pro", next.currentModel)
        assertTrue(next.isSelected(deepseek.id, "deepseek-v4-pro"))
        assertSame(next, next.selectModel(deepseek.id, "deepseek-v4-pro"))
        assertSame(state, state.selectModel(deepseek.id, "   "))
        assertSame(state, state.selectModel("missing", "x"))
    }

    @Test
    fun selectingModelOfOtherProviderSwitchesProvider() {
        val state = baseState()
        val next = state.selectModel(openai.id, "gpt-4o")
        assertEquals(openai.id, next.activeProviderId)
        assertEquals(openai, next.activeProvider)
        assertEquals(listOf("gpt-4o", "gpt-5"), next.currentModels)
        assertEquals("gpt-4o", next.currentModel)
        assertTrue(next.isSelected(openai.id, "gpt-4o"))
        // Старый провайдер уходит в список «другие» со своим выбором.
        assertEquals(listOf(deepseek, custom), next.otherProviders)
        assertTrue(next.isSelected(deepseek.id, "deepseek-flash"))

        val back = next.selectModel(deepseek.id, "deepseek-v4-pro")
        assertEquals(deepseek.id, back.activeProviderId)
        assertEquals("deepseek-v4-pro", back.currentModel)
        // Выбор у OpenAI сохранился.
        assertTrue(back.isSelected(openai.id, "gpt-4o"))
    }

    @Test
    fun expandedStateTogglesOnlyOtherProviders() {
        val state = baseState()
        assertFalse(state.isExpanded(deepseek.id))
        assertFalse(state.isExpanded(openai.id))
        assertFalse(state.isExpanded("missing"))

        val opened = state.toggleProvider(openai.id)
        assertTrue(opened.isExpanded(openai.id))
        assertFalse(opened.isExpanded(custom.id))
        assertSame(opened, opened.expandProvider(openai.id))

        val both = opened.toggleProvider(custom.id)
        assertEquals(setOf(openai.id, custom.id), both.expandedProviderIds)

        val closed = both.toggleProvider(openai.id)
        assertFalse(closed.isExpanded(openai.id))
        assertTrue(closed.isExpanded(custom.id))
        assertSame(closed, closed.collapseProvider(openai.id))
        assertSame(closed, closed.collapseProvider("missing"))

        // Активный провайдер и несуществующий не раскрываются.
        assertSame(state, state.toggleProvider(deepseek.id))
        assertSame(state, state.expandProvider(deepseek.id))
        assertSame(state, state.expandProvider("missing"))
        assertSame(state, state.toggleProvider("missing"))
    }

    @Test
    fun switchingProviderHidesItsExpandedFlag() {
        val state = baseState(expanded = setOf(openai.id))
        assertTrue(state.isExpanded(openai.id))
        val switched = state.selectModel(openai.id, "gpt-5")
        assertEquals(openai.id, switched.activeProviderId)
        assertFalse(switched.isExpanded(openai.id))
        assertFalse(switched.isExpanded(deepseek.id))
    }

    @Test
    fun selectModelIdPrefersActiveThenSearchesOtherProviders() {
        val state = baseState()
        val sameProvider = state.selectModelId("DEEPSEEK-V4-PRO")
        assertEquals(deepseek.id, sameProvider.activeProviderId)
        assertEquals("deepseek-v4-pro", sameProvider.currentModel)

        val otherProvider = state.selectModelId("gpt-4o")
        assertEquals(openai.id, otherProvider.activeProviderId)
        assertEquals("gpt-4o", otherProvider.currentModel)

        val customModel = state.selectModelId("local-model")
        assertEquals(custom.id, customModel.activeProviderId)
        assertEquals("local-model", customModel.currentModel)

        // Неизвестный id остаётся у активного провайдера (ручной ввод).
        val manual = state.selectModelId("some-new-model")
        assertEquals(deepseek.id, manual.activeProviderId)
        assertEquals("some-new-model", manual.currentModel)
        assertSame(state, state.selectModelId("  "))
    }

    @Test
    fun selectModelIdPrefersActiveProviderWhenModelExistsInBoth() {
        val state = ModelPickerState.create(
            providers = listOf(deepseek, openai),
            activeProviderId = openai.id,
            selectedModels = emptyMap(),
            modelsByProvider = mapOf(
                deepseek.id to listOf("shared"),
                openai.id to listOf("shared"),
            ),
        )
        val result = state.selectModelId("shared")
        assertEquals(openai.id, result.activeProviderId)
        assertEquals("shared", result.currentModel)
    }

    @Test
    fun createNormalizesProvidersModelsAndExpanded() {
        val state = ModelPickerState.create(
            providers = listOf(deepseek, deepseek, openai, custom),
            activeProviderId = "missing",
            selectedModels = mapOf(
                deepseek.id to "  deepseek-flash  ",
                openai.id to " ",
                "ghost" to "x",
            ),
            modelsByProvider = mapOf(
                deepseek.id to listOf(" a ", "", "a", "b"),
                "ghost" to listOf("x"),
            ),
            expandedProviderIds = setOf(deepseek.id, custom.id, "ghost"),
        )
        assertEquals(listOf(deepseek, openai, custom), state.providers)
        // Несуществующий активный провайдер заменяется первым из списка.
        assertEquals(deepseek.id, state.activeProviderId)
        assertEquals(mapOf(deepseek.id to "deepseek-flash"), state.selectedModels)
        assertEquals(listOf("a", "b"), state.currentModels)
        assertEquals(mapOf(deepseek.id to listOf("a", "b")), state.modelsByProvider)
        // Активный провайдер не может быть в expanded, ghost удалён.
        assertEquals(setOf(custom.id), state.expandedProviderIds)
        assertTrue(state.isExpanded(custom.id))
        assertFalse(state.isExpanded(deepseek.id))
    }

    @Test
    fun emptyProvidersAreSafe() {
        val state = ModelPickerState.create(
            providers = emptyList(),
            activeProviderId = "x",
        )
        assertNull(state.activeProvider)
        assertNull(state.currentModel)
        assertEquals(emptyList<String>(), state.currentModels)
        assertEquals(emptyList<ProviderConfig>(), state.otherProviders)
        assertSame(state, state.selectModel("x", "m"))
        assertSame(state, state.selectModelId("m"))
    }

    @Test
    fun withDataRefreshesModelsAndKeepsExpandedState() {
        val opened = baseState(expanded = setOf(openai.id))
        val refreshed = opened.withData(
            modelsByProvider = opened.modelsByProvider + (openai.id to listOf("gpt-4o", "gpt-5", "gpt-6")),
        )
        assertTrue(refreshed.isExpanded(openai.id))
        assertEquals(listOf("gpt-4o", "gpt-5", "gpt-6"), refreshed.modelsFor(openai.id))
        assertEquals(opened.selectedModels, refreshed.selectedModels)
    }
}
