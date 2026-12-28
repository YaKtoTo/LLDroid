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
    fun parsesDsmlArrayParameter() {
        val raw = """
            <｜｜DSML｜｜ calls>
            <｜｜DSML｜｜ invoke name="shell_parallel">
            <｜｜DSML｜｜ parameter name="commands" string="false">["echo one", "echo two"]</｜｜DSML｜｜ parameter>
            </｜｜DSML｜｜ invoke>
            </｜｜DSML｜｜ calls>
        """.trimIndent()
        val action = ToolCallParser.parse(raw)!!
        assertEquals("shell_parallel", action.optString("action"))
        val commands = action.optJSONObject("params")!!.optJSONArray("commands")!!
        assertEquals(2, commands.length())
        assertEquals("echo one", commands.optString(0))
        assertEquals("echo two", commands.optString(1))
    }

    @Test
    fun stringAttributeKeepsJsonLookingText() {
        val raw = """
            <｜｜DSML｜｜ invoke name="input_text">
            <｜｜DSML｜｜ parameter name="text" string="true">[not a json array]</｜｜DSML｜｜ parameter>
            </｜｜DSML｜｜ invoke>
        """.trimIndent()
        val action = ToolCallParser.parse(raw)!!
        assertEquals("[not a json array]", action.optJSONObject("params")!!.optString("text"))
    }

    @Test
    fun parsesDsmlWithBrokenParameterBoundary() {
        val raw = """
            <｜｜DSML｜｜ calls>
            <｜｜DSML｜｜ invoke name="shell_session_send">
            <｜｜DSML｜｜ parameter name="id" string="true">sess-1</｜｜DSML｜｜ parameter name="cmd" string="true">pwd</｜｜DSML｜｜ parameter>
            </｜｜DSML｜｜ invoke>
            </｜｜DSML｜｜ calls>
        """.trimIndent()
        val action = ToolCallParser.parse(raw)!!
        assertEquals("shell_session_send", action.optString("action"))
        val params = action.optJSONObject("params")!!
        assertEquals("sess-1", params.optString("id"))
        assertEquals("pwd", params.optString("cmd"))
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
    fun repairsLiteralNewlinesAndTabsInsideStrings() {
        val raw = "{\"thinking\":\"line1\nline2\tindent\",\"action\":\"reply\"," +
            "\"params\":{\"text\":\"hello\nworld\"}}"
        val action = ToolCallParser.parse(raw)!!
        assertEquals("reply", action.optString("action"))
        assertEquals("hello\nworld", action.optJSONObject("params")!!.optString("text"))
    }

    @Test
    fun repairsTrailingCommasAndComments() {
        val raw = """
            {
              // plan
              "action": "tap",
              "params": {"x": 10, "y": 20,},
            }
        """.trimIndent()
        val action = ToolCallParser.parse(raw)!!
        assertEquals("tap", action.optString("action"))
        assertEquals(20, action.optJSONObject("params")!!.optInt("y"))
    }

    @Test
    fun repairsMissingClosingBracesOutsideString() {
        val raw = """{"action":"tap","params":{"x":10,"y":20}"""
        val action = ToolCallParser.parse(raw)!!
        assertEquals("tap", action.optString("action"))
        assertEquals(10, action.optJSONObject("params")!!.optInt("x"))
    }

    @Test
    fun doesNotGuessTruncatedValueInsideString() {
        assertNull(ToolCallParser.parse("""{"action":"shell","params":{"cmd":"rm -rf /sdc"""))
    }

    @Test
    fun repairsInvalidBackslashEscape() {
        val raw = """{"action":"reply","params":{"text":"C:\Users\proj"}}"""
        val action = ToolCallParser.parse(raw)!!
        assertEquals("C:\\Users\\proj", action.optJSONObject("params")!!.optString("text"))
    }

    @Test
    fun ignoresToolCardHistoryNotationButFindsRealAction() {
        val card = "[launch_app(com.android.settings)] (OK)"
        assertNull(ToolCallParser.parse(card))
        val raw = "Earlier: $card\nNow: {\"action\":\"shell\",\"params\":{\"cmd\":\"echo hi\"}}"
        val action = ToolCallParser.parse(raw)!!
        assertEquals("shell", action.optString("action"))
    }

    @Test
    fun garbageReturnsNull() {
        assertNull(ToolCallParser.parse("I think the answer is 42"))
        assertNull(ToolCallParser.parse("<not-a-tool-call/>"))
        assertNull(ToolCallParser.parse("[launch_app(com.android.settings)] (OK)"))
    }
}
