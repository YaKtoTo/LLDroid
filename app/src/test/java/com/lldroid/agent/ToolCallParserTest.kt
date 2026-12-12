package com.lldroid.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallParserTest {
    @Test
    fun parsesPlainJson() {
        val action = ToolCallParser.parse("""{"action":"tap","params":{"x":10,"y":20}}""")!!
        assertEquals("tap", action.optString("action"))
        assertEquals(10, action.optJSONObject("params")!!.optInt("x"))
    }

    @Test
    fun parsesDsmlSingleInvokeWithJsonParams() {
        val raw = """
            <｜｜DSML｜｜ calls>
            <｜｜DSML｜｜ invoke name="launch_app">
            <｜｜DSML｜｜ parameter name="params" string="false">{"package": "com.duolingo"}</｜｜DSML｜｜ parameter>
            </｜｜DSML｜｜ invoke>
            </｜｜DSML｜｜ calls>
        """.trimIndent()
        val action = ToolCallParser.parse(raw)!!
        assertEquals("launch_app", action.optString("action"))
        assertEquals("com.duolingo", action.optJSONObject("params")!!.optString("package"))
    }

    @Test
    fun parsesDsmlMultipleInvokesAsBatch() {
        val raw = """
            <｜｜DSML｜｜ calls>
            <｜｜DSML｜｜ invoke name="tap">
            <｜｜DSML｜｜ parameter name="node">12</｜｜DSML｜｜ parameter>
            </｜｜DSML｜｜ invoke>
            <｜｜DSML｜｜ invoke name="wait">
            <｜｜DSML｜｜ parameter name="ms">500</｜｜DSML｜｜ parameter>
            </｜｜DSML｜｜ invoke>
            </｜｜DSML｜｜ calls>
        """.trimIndent()
        val root = ToolCallParser.parse(raw)!!
        val actions = root.optJSONArray("actions")!!
        assertEquals(2, actions.length())
        assertEquals("tap", actions.optJSONObject(0)!!.optString("action"))
        assertEquals("wait", actions.optJSONObject(1)!!.optString("action"))
        assertEquals(500L, actions.optJSONObject(1)!!.optJSONObject("params")!!.optLong("ms"))
    }

    @Test
    fun decodesScalarTypes() {
        val raw = """
            <｜｜DSML｜｜ invoke name="tap">
            <｜｜DSML｜｜ parameter name="node">7</｜｜DSML｜｜ parameter>
            <｜｜DSML｜｜ parameter name="enabled">true</｜｜DSML｜｜ parameter>
            </｜｜DSML｜｜ invoke>
        """.trimIndent()
        val params = ToolCallParser.parse(raw)!!.optJSONObject("params")!!
        assertEquals(7L, params.optLong("node"))
        assertTrue(params.optBoolean("enabled"))
    }

    @Test
    fun parsesMalformedDsmlWithoutInvokeWrapper() {
        val raw = """
            <｜｜DSML｜｜ calls>
            <｜｜DSML｜｜ parameter name="action" string="true">shell</｜｜DSML｜｜>
            <｜｜DSML｜｜ parameter name="params" string="false">{"cmd": "echo hi"}</｜｜DSML｜｜>
            </｜｜DSML｜｜ calls>
        """.trimIndent()
        val action = ToolCallParser.parse(raw)!!
        assertEquals("shell", action.optString("action"))
        assertEquals("echo hi", action.optJSONObject("params")!!.optString("cmd"))
    }

    @Test
    fun garbageReturnsNull() {
        assertNull(ToolCallParser.parse("I think the answer is 42"))
        assertNull(ToolCallParser.parse("<not-a-tool-call/>"))
    }
}
