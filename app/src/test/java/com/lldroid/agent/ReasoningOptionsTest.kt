package com.lldroid.agent

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReasoningOptionsTest {
    @Test
    fun parsesOpenCodeZenCapabilitiesReasoning() {
        val item = JSONObject(
            """
            {
              "id": "deepseek-v4.1-flash-free",
              "capabilities": {
                "reasoning": {
                  "supported": true,
                  "toggle": true,
                  "effort": ["low", "high", "max"]
                }
              }
            }
            """.trimIndent(),
        )
        val opts = ReasoningOptions.parseModel(item)
        assertNotNull(opts)
        assertTrue(opts!!.supported)
        assertTrue(opts.toggle)
        assertEquals(listOf("low", "high", "max"), opts.efforts)
        assertEquals(listOf("off", "low", "high", "max"), opts.levels.map { it.id })
        assertEquals("high", opts.normalize(ReasoningLevel.HIGH).id)
        // Если в сохранённом выборе уровень от другой модели — откатываемся на OFF.
        assertEquals("off", opts.normalize(ReasoningLevel.MEDIUM).id)
    }

    @Test
    fun parsesModelsDevReasoningOptionsIncludingCustomNames() {
        val item = JSONObject(
            """
            {
              "id": "m",
              "reasoning": true,
              "reasoning_options": [
                {"type": "toggle"},
                {"type": "effort", "values": ["fast", "long", "max"]},
                {"type": "budget_tokens", "min": 1024, "max": 32768}
              ]
            }
            """.trimIndent(),
        )
        val opts = ReasoningOptions.parseModel(item)!!
        assertTrue(opts.supported)
        assertTrue(opts.toggle)
        assertEquals(listOf("fast", "long", "max"), opts.efforts)
        assertEquals(1024, opts.budgetMin)
        assertEquals(32768, opts.budgetMax)
        val levels = opts.levels
        assertEquals(listOf("off", "fast", "long", "max"), levels.map { it.id })
        assertEquals("Fast", levels[1].label)
        assertEquals("Long", levels[2].label)
        assertEquals("fast", levels[1].effortValue)

        val reserialized = ReasoningOptions.fromCompactJson(opts.toCompactJson())!!
        assertEquals(opts.efforts, reserialized.efforts)
        assertEquals(opts.toggle, reserialized.toggle)
        assertEquals(opts.budgetMin, reserialized.budgetMin)
        assertEquals(opts.budgetMax, reserialized.budgetMax)
    }

    @Test
    fun toggleOnlyAndUnsupportedModels() {
        val toggle = ReasoningOptions.parseModel(
            JSONObject("""{"id":"x","reasoning":true,"reasoning_options":[{"type":"toggle"}]}"""),
        )!!
        assertTrue(toggle.supported)
        assertEquals(listOf("off", "on"), toggle.levels.map { it.id })
        assertEquals("Вкл", toggle.levels[1].label)
        assertEquals("medium", toggle.levels[1].effortValue)

        val empty = ReasoningOptions.parseModel(
            JSONObject("""{"id":"x","reasoning":true,"reasoning_options":[]}"""),
        )!!
        assertEquals(listOf("off", "on"), empty.levels.map { it.id })

        val unsupported = ReasoningOptions.parseModel(
            JSONObject("""{"id":"x","capabilities":{"reasoning":{"supported":false}}}"""),
        )!!
        assertFalse(unsupported.supported)
        assertEquals(listOf("off"), unsupported.levels.map { it.id })
        assertNull(ReasoningOptions.parseModel(JSONObject("""{"id":"x"}""")))
    }

    @Test
    fun modelsDevApiReasoningParsingAndLookup() {
        val json = """
            {
              "opencode": {
                "models": {
                  "m1": {"reasoning": true, "reasoning_options": [{"type":"effort","values":["low","high","max"]}]},
                  "m2": {"reasoning": false}
                }
              },
              "nvidia": {
                "models": {
                  "nvidia/nemotron": {"reasoning": true, "reasoning_options": [{"type":"toggle"}]}
                }
              }
            }
        """.trimIndent()
        val map = ModelsDevCatalog.parseModelsDevReasoning(json)
        assertEquals(3, map.size)
        assertEquals(listOf("off", "low", "high", "max"), map["opencode|m1"]!!.levels.map { it.id })
        assertFalse(map["opencode|m2"]!!.supported)
        assertTrue(map["nvidia|nvidia/nemotron"]!!.supported)

        val opencode = ProviderConfig.builtIn(LlmProvider.OPENCODE)
        assertEquals("low", ModelsDevCatalog.lookupReasoning(
            map, opencode, "m1")!!.levels[1].id)
        val nvidia = ProviderConfig.builtIn(LlmProvider.NVIDIA)
        assertTrue(ModelsDevCatalog.lookupReasoning(
            map, nvidia, "nvidia/nemotron")!!.supported)
    }

    @Test
    fun levelIdsAndLabelsSupportArbitraryApiValues() {
        val fast = ReasoningLevel.fromId("fast")
        assertEquals("fast", fast.id)
        assertEquals("Fast", fast.label)
        assertEquals(2, fast.rank)
        val long = ReasoningLevel.fromId("long")
        assertEquals("long", long.id)
        assertEquals("Long", long.label)
        assertEquals(4, long.rank)
        assertEquals(ReasoningLevel.OFF, ReasoningLevel.fromId("none"))
        assertEquals(ReasoningLevel.OFF, ReasoningLevel.fromId("disabled"))
        assertEquals("off", ReasoningLevel.OFF.id)
        assertTrue(ReasoningLevel.fromId(null).isOff)
        // Предопределённые уровни остаются доступны для фолбэка.
        assertTrue(ReasoningLevel.entries.any { it.id == "high" })
    }
}
