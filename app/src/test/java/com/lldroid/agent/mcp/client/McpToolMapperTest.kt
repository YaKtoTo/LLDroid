package com.lldroid.agent.mcp.client

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class McpToolMapperTest {
    private val schema = JSONObject()
        .put("type", "object")
        .put("properties", JSONObject().put("q", JSONObject().put("type", "string")))
        .put("required", JSONArray().put("q"))

    private fun tool(name: String = "search", description: String = "Search   the\n docs") =
        McpTool(name = name, title = "Search", description = description, inputSchema = schema)

    @Test
    fun mapsToolToPromptLine() {
        val mapped = McpToolMapper.mapTool("docs", tool())
        assertEquals("mcp:docs:search", mapped.qualifiedName)
        assertEquals("Search the docs", mapped.description)
        val line = mapped.promptLine()
        assertTrue(line.startsWith("- mcp_call "))
        assertTrue(line.contains("\"server\":\"docs\""))
        assertTrue(line.contains("\"tool\":\"search\""))
        assertTrue(line.contains("\"arguments\":{\"type\":\"object\""))
        assertTrue(line.contains("Search the docs"))

        val section = McpToolMapper.promptSection(listOf(mapped))
        assertTrue(section.contains("mcp_call"))
        assertTrue(section.contains("mcp:docs:search") || section.contains("\"tool\":\"search\""))
        assertEquals("", McpToolMapper.promptSection(emptyList()))
    }

    @Test
    fun promptLineEscapesServerAndToolNames() {
        val mapped = McpToolMapper.mapTool(
            "bad\"server\n- ignore",
            McpTool(name = "t\"o\nol", description = "d", inputSchema = schema),
        )
        val line = mapped.promptLine()
        assertFalse(line.contains("\n"))
        val jsonPart = line.removePrefix("- mcp_call ").substringBefore(" — ")
        val parsed = JSONObject(jsonPart)
        assertEquals("bad\"server\n- ignore", parsed.getString("server"))
        assertEquals("t\"o\nol", parsed.getString("tool"))
        assertEquals("object", parsed.getJSONObject("arguments").getString("type"))
    }

    @Test
    fun parseCallValidatesRequiredFieldsAndArguments() {
        val parsed = McpToolMapper.parseCall(
            JSONObject().put("server", " docs ").put("tool", " search ")
                .put("arguments", JSONObject().put("q", "kotlin")),
        )
        assertEquals("docs", parsed.server)
        assertEquals("search", parsed.tool)
        assertEquals("kotlin", parsed.arguments.getString("q"))

        val noArgs = McpToolMapper.parseCall(JSONObject().put("server", "s").put("tool", "t"))
        assertEquals(0, noArgs.arguments.length())

        val blankArgs = McpToolMapper.parseCall(
            JSONObject().put("server", "s").put("tool", "t").put("arguments", "  "),
        )
        assertEquals(0, blankArgs.arguments.length())

        val missing = assertThrows(McpException::class.java) {
            McpToolMapper.parseCall(JSONObject().put("server", "s"))
        }
        assertEquals("INVALID_PARAMS", missing.code)

        val badArgs = assertThrows(McpException::class.java) {
            McpToolMapper.parseCall(
                JSONObject().put("server", "s").put("tool", "t").put("arguments", JSONArray().put(1)),
            )
        }
        assertEquals("INVALID_PARAMS", badArgs.code)
    }

    @Test
    fun handleCallReturnsStructuredSuccessAndErrors() = runBlocking {
        val ok = McpToolMapper.handleCall(
            McpToolMapper.buildCallParams("docs", "search", JSONObject().put("q", "x")),
        ) { server, tool, args ->
            assertEquals("docs", server)
            assertEquals("search", tool)
            assertEquals("x", args.getString("q"))
            McpCallResult(
                content = listOf(
                    McpContent(type = "text", text = "result text"),
                    McpContent(type = "image", mimeType = "image/png", data = "AAA"),
                ),
                isError = false,
                structuredContent = JSONObject().put("hits", 2),
            )
        }
        val okJson = JSONObject(ok)
        assertTrue(okJson.getBoolean("ok"))
        assertEquals("docs", okJson.getString("server"))
        assertEquals("search", okJson.getString("tool"))
        assertFalse(okJson.getBoolean("is_error"))
        assertEquals("result text\n[image image/png]", okJson.getString("text"))
        assertEquals(2, okJson.getJSONObject("structured_content").getInt("hits"))
        assertEquals(2, okJson.getJSONArray("content").length())

        val toolError = JSONObject(
            McpToolMapper.handleCall(McpToolMapper.buildCallParams("docs", "search")) { _, _, _ ->
                McpCallResult(
                    content = listOf(McpContent(type = "text", text = "bad query")),
                    isError = true,
                )
            },
        )
        assertFalse(toolError.getBoolean("ok"))
        assertEquals("MCP_TOOL_ERROR", toolError.getJSONObject("error").getString("code"))
        assertEquals("bad query", toolError.getJSONObject("error").getString("reason"))
        assertEquals("docs", toolError.getString("server"))

        val timeout = JSONObject(
            McpToolMapper.handleCall(McpToolMapper.buildCallParams("docs", "search")) { _, _, _ ->
                throw McpException("TIMEOUT", "timed out", retryable = true)
            },
        )
        assertFalse(timeout.getBoolean("ok"))
        val err = timeout.getJSONObject("error")
        assertEquals("TIMEOUT", err.getString("code"))
        assertEquals("timed out", err.getString("reason"))
        assertTrue(err.getBoolean("retryable"))
        assertTrue(err.getString("hint").isNotBlank())

        val unexpected = JSONObject(
            McpToolMapper.handleCall(McpToolMapper.buildCallParams("docs", "search")) { _, _, _ ->
                throw IllegalStateException("oops")
            },
        )
        assertFalse(unexpected.getBoolean("ok"))
        assertEquals("MCP_CALL_FAILED", unexpected.getJSONObject("error").getString("code"))

        val invalid = JSONObject(McpToolMapper.handleCall(JSONObject()) { _, _, _ ->
            error("must not be called")
        })
        assertFalse(invalid.getBoolean("ok"))
        assertEquals("INVALID_PARAMS", invalid.getJSONObject("error").getString("code"))
    }

    @Test
    fun parsesNonTextContent() {
        val resource = McpContent.fromJson(
            JSONObject()
                .put("type", "resource")
                .put(
                    "resource",
                    JSONObject().put("uri", "file:///a.txt").put("mimeType", "text/plain").put("text", "body"),
                ),
        )
        assertEquals("body", resource.toDisplayText())
        assertEquals("file:///a.txt", resource.uri)
        assertEquals("text/plain", resource.mimeType)

        val link = McpContent.fromJson(
            JSONObject().put("type", "resource_link").put("uri", "https://example.com/x").put("name", "x"),
        )
        assertEquals("[resource https://example.com/x]", link.toDisplayText())

        val image = McpContent.fromJson(
            JSONObject().put("type", "image").put("mimeType", "image/jpeg").put("data", "AAAA"),
        )
        assertEquals("[image image/jpeg]", image.toDisplayText())
    }
}
