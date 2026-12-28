package com.lldroid.agent.mcp.client

import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class McpManagerTest {
    private fun initResult(): JSONObject = JSONObject()
        .put("protocolVersion", McpProtocol.VERSION_2025_06_18)
        .put("capabilities", JSONObject().put("tools", JSONObject()))
        .put("serverInfo", JSONObject().put("name", "main-server").put("version", "1.2.3"))

    private fun tool(name: String): JSONObject = JSONObject()
        .put("name", name)
        .put("title", name.replaceFirstChar { it.uppercase() })
        .put("description", "desc $name")
        .put(
            "inputSchema",
            JSONObject()
                .put("type", "object")
                .put("properties", JSONObject().put("msg", JSONObject().put("type", "string"))),
        )

    private fun server(): FakeMcpServer = FakeMcpServer { req, ex ->
        if (req.method == "DELETE") {
            ex.replyEmpty(204)
            return@FakeMcpServer
        }
        val body = JSONObject(req.body)
        val id = body.opt("id")
        when (body.optString("method")) {
            "initialize" -> ex.replyJson(200, rpcResult(id, initResult()), mapOf("Mcp-Session-Id" to "s1"))
            "notifications/initialized" -> ex.replyEmpty(202)
            "tools/list" -> ex.replyJson(
                200,
                rpcResult(
                    id,
                    JSONObject().put(
                        "tools",
                        JSONArray().put(tool("echo")).put(tool("delete")).put(tool("fail")),
                    ),
                ),
            )
            "tools/call" -> {
                val name = body.getJSONObject("params").getString("name")
                if (name == "fail") {
                    ex.replyJson(
                        200,
                        rpcResult(
                            id,
                            JSONObject()
                                .put("isError", true)
                                .put(
                                    "content",
                                    JSONArray().put(JSONObject().put("type", "text").put("text", "boom")),
                                ),
                        ),
                    )
                } else {
                    val msg = body.getJSONObject("params").getJSONObject("arguments").optString("msg", "")
                    ex.replyJson(
                        200,
                        rpcResult(
                            id,
                            JSONObject()
                                .put(
                                    "content",
                                    JSONArray().put(
                                        JSONObject().put("type", "text").put("text", "echo:$msg"),
                                    ),
                                )
                                .put("structuredContent", JSONObject().put("msg", msg)),
                        ),
                    )
                }
            }
        }
    }

    @Test
    fun connectsAllBuildsRedactedUiAndHandlesAgentCalls() = runBlocking {
        val fake = server()
        fake.use {
            val mainConfig = McpServerConfig(
                name = "main",
                displayName = "Main",
                url = "${fake.url}?api_key=query-secret",
                headers = mapOf("X-Api-Key" to "header-secret"),
                authToken = "token-secret",
                allowedTools = listOf("echo", "fail"),
                timeoutMs = 5000,
            )
            val offConfig = McpServerConfig(
                name = "off",
                url = "http://127.0.0.1:1/mcp",
                enabled = false,
            )
            val manager = McpManager(listOf(mainConfig, offConfig))

            val state = manager.connectAll()
            assertEquals(2, state.servers.size)
            val mainUi = state.server("main")!!
            assertEquals(McpServerStatus.READY, mainUi.status)
            assertEquals("main-server", mainUi.serverName)
            assertEquals("1.2.3", mainUi.serverVersion)
            assertEquals(McpProtocol.VERSION_2025_06_18, mainUi.protocolVersion)
            assertTrue(mainUi.authConfigured)
            assertEquals(1, mainUi.headerCount)
            assertEquals(3, mainUi.tools.size)
            assertEquals(2, mainUi.allowedToolCount)
            assertTrue(mainUi.tools.first { it.name == "echo" }.allowed)
            assertFalse(mainUi.tools.first { it.name == "delete" }.allowed)
            assertTrue(mainUi.url.contains("api_key=***"))
            assertFalse(mainUi.url.contains("query-secret"))
            assertEquals(McpServerStatus.DISABLED, state.server("off")!!.status)
            assertNull(state.server("off")!!.errorCode)
            assertEquals(1, state.readyServers)
            assertEquals(3, state.totalTools)
            assertEquals(2, state.allowedTools)
            val stateText = state.toString()
            assertFalse(stateText.contains("query-secret"))
            assertFalse(stateText.contains("header-secret"))
            assertFalse(stateText.contains("token-secret"))

            val agentTools = manager.agentTools()
            assertEquals(listOf("echo", "fail"), agentTools.map { it.tool.name })
            val prompt = manager.promptSection()
            assertTrue(prompt.contains("mcp_call"))
            assertTrue(prompt.contains("\"server\":\"main\""))
            assertTrue(prompt.contains("\"tool\":\"echo\""))
            assertTrue(prompt.contains("desc echo"))
            assertFalse(prompt.contains("delete"))

            val echo = JSONObject(manager.handleAgentCall(
                JSONObject().put("server", "main").put("tool", "echo")
                    .put("arguments", JSONObject().put("msg", "hi")),
            ))
            assertTrue(echo.getBoolean("ok"))
            assertEquals("echo:hi", echo.getString("text"))
            assertEquals("hi", echo.getJSONObject("structured_content").getString("msg"))

            val failJson = JSONObject(manager.handleAgentCall(
                JSONObject().put("server", "main").put("tool", "fail").put("arguments", JSONObject()),
            ))
            assertFalse(failJson.getBoolean("ok"))
            val failError = failJson.getJSONObject("error")
            assertEquals("MCP_TOOL_ERROR", failError.getString("code"))
            assertEquals("boom", failError.getString("reason"))
            assertFalse(failError.getBoolean("retryable"))

            val denied = JSONObject(manager.handleAgentCall(
                JSONObject().put("server", "main").put("tool", "delete").put("arguments", JSONObject()),
            ))
            assertFalse(denied.getBoolean("ok"))
            assertEquals("TOOL_NOT_ALLOWED", denied.getJSONObject("error").getString("code"))
            assertTrue(
                fake.requests.none {
                    it.json().optString("method") == "tools/call" &&
                        it.json().optJSONObject("params")?.optString("name") == "delete"
                },
            )

            val disabled = JSONObject(manager.handleAgentCall(
                JSONObject().put("server", "off").put("tool", "echo").put("arguments", JSONObject()),
            ))
            assertEquals("SERVER_DISABLED", disabled.getJSONObject("error").getString("code"))

            val unknown = JSONObject(manager.handleAgentCall(
                JSONObject().put("server", "missing").put("tool", "echo").put("arguments", JSONObject()),
            ))
            assertEquals("UNKNOWN_SERVER", unknown.getJSONObject("error").getString("code"))

            val invalid = JSONObject(manager.handleAgentCall(JSONObject().put("server", "main")))
            assertEquals("INVALID_PARAMS", invalid.getJSONObject("error").getString("code"))
            assertFalse(invalid.getJSONObject("error").getBoolean("retryable"))

            val disconnected = manager.disconnect("main").server("main")!!
            assertEquals(McpServerStatus.IDLE, disconnected.status)
            assertTrue(disconnected.tools.isEmpty())
            assertTrue(fake.requests.any { it.method == "DELETE" })

            manager.closeAll()
            val closed = manager.snapshot().server("main")!!
            assertEquals(McpServerStatus.CLOSED, closed.status)
            assertEquals(McpServerStatus.DISABLED, manager.snapshot().server("off")!!.status)
        }
    }

    @Test
    fun connectionErrorIsReportedInUiState() = runBlocking {
        val fake = FakeMcpServer { _, ex ->
            ex.replyJson(401, """{"error":"bad token"}""")
        }
        fake.use {
            val manager = McpManager(
                listOf(McpServerConfig(name = "broken", url = fake.url, maxRetries = 0)),
            )
            val state = manager.connectAll()
            val ui = state.server("broken")!!
            assertEquals(McpServerStatus.ERROR, ui.status)
            assertEquals("HTTP_ERROR", ui.errorCode)
            assertNotNull(ui.errorMessage)
            assertTrue(ui.tools.isEmpty())
            assertTrue(manager.agentTools().isEmpty())

            val call = JSONObject(
                manager.handleAgentCall(JSONObject().put("server", "broken").put("tool", "echo")),
            )
            assertEquals("HTTP_ERROR", call.getJSONObject("error").getString("code"))
        }
    }

    @Test
    fun lazyCallToolLoadsToolsForAgentPrompt() = runBlocking {
        val fake = server()
        fake.use {
            val manager = McpManager(
                listOf(McpServerConfig(name = "main", url = fake.url, allowedTools = listOf("echo"))),
            )
            val result = manager.callTool("main", "echo", JSONObject().put("msg", "hi"))
            assertEquals("echo:hi", result.plainText())
            val ui = manager.snapshot().server("main")!!
            assertEquals(McpServerStatus.READY, ui.status)
            assertEquals(listOf("echo", "delete", "fail"), ui.tools.map { it.name })
            assertEquals(listOf("echo"), manager.agentTools().map { it.tool.name })
            assertTrue(manager.promptSection().contains("\"server\":\"main\""))
        }
    }

    @Test
    fun reconnectErrorClearsStaleToolsAndInit() = runBlocking {
        var failList = false
        val fake = FakeMcpServer { req, ex ->
            if (req.method == "DELETE") {
                ex.replyEmpty(204)
                return@FakeMcpServer
            }
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/list" -> if (failList) {
                    ex.replyJson(503, """{"error":"down"}""")
                } else {
                    ex.replyJson(
                        200,
                        rpcResult(id, JSONObject().put("tools", JSONArray().put(tool("echo")))),
                    )
                }
            }
        }
        fake.use {
            val manager = McpManager(
                listOf(McpServerConfig(name = "main", url = fake.url, maxRetries = 0)),
            )
            assertTrue(manager.connectAll().server("main")!!.tools.isNotEmpty())
            failList = true
            try {
                manager.connect("main")
                fail("expected error")
            } catch (_: McpException) {
            }
            val ui = manager.snapshot().server("main")!!
            assertEquals(McpServerStatus.ERROR, ui.status)
            assertTrue(ui.tools.isEmpty())
            assertNull(ui.protocolVersion)
            assertNull(ui.serverInstructions)
            assertEquals(0, manager.snapshot().totalTools)
            assertTrue(manager.agentTools().isEmpty())
        }
    }

    @Test
    fun callToolRejectsUnknownAndDisabledWithoutNetwork() = runBlocking {
        val manager = McpManager(
            listOf(
                McpServerConfig(name = "disabled", url = "http://127.0.0.1:1/mcp", enabled = false),
            ),
        )
        try {
            manager.callTool("disabled", "echo", JSONObject())
            fail("expected SERVER_DISABLED")
        } catch (e: McpException) {
            assertEquals("SERVER_DISABLED", e.code)
        }
        try {
            manager.callTool("nope", "echo", JSONObject())
            fail("expected UNKNOWN_SERVER")
        } catch (e: McpException) {
            assertEquals("UNKNOWN_SERVER", e.code)
        }
        assertEquals(1, manager.snapshot().servers.size)
    }
}
