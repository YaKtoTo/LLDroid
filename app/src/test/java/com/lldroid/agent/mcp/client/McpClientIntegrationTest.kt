package com.lldroid.agent.mcp.client

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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

class McpClientIntegrationTest {
    private fun initResult(protocol: String = McpProtocol.VERSION_2025_06_18): JSONObject = JSONObject()
        .put("protocolVersion", protocol)
        .put("capabilities", JSONObject().put("tools", JSONObject()))
        .put("serverInfo", JSONObject().put("name", "fake-mcp").put("version", "0.9.0"))
        .put("instructions", "Use tools carefully")

    private fun toolJson(name: String, description: String = "desc $name"): JSONObject = JSONObject()
        .put("name", name)
        .put("description", description)
        .put(
            "inputSchema",
            JSONObject()
                .put("type", "object")
                .put(
                    "properties",
                    JSONObject().put("msg", JSONObject().put("type", "string")),
                ),
        )

    @Test
    fun initializePaginatesToolsSendsHeadersAndClosesSession() = runBlocking {
        val callServer = FakeMcpServer { req, ex ->
            if (req.method == "DELETE") {
                ex.replyEmpty(204)
                return@FakeMcpServer
            }
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(
                    200,
                    rpcResult(id, initResult()),
                    mapOf("Mcp-Session-Id" to "sess-42"),
                )
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/list" -> {
                    val cursor = body.optJSONObject("params")?.optString("cursor", "").orEmpty()
                    val result = JSONObject()
                    if (cursor.isEmpty()) {
                        result.put("tools", JSONArray().put(toolJson("echo")).put(toolJson("add")))
                        result.put("nextCursor", "page-2")
                    } else {
                        result.put("tools", JSONArray().put(toolJson("remove")))
                    }
                    ex.replyJson(200, rpcResult(id, result))
                }
                "tools/call" -> {
                    val result = JSONObject()
                        .put(
                            "content",
                            JSONArray().put(JSONObject().put("type", "text").put("text", "called")),
                        )
                        .put("structuredContent", JSONObject().put("count", 1))
                    ex.replyJson(200, rpcResult(id, result))
                }
            }
        }
        callServer.use {
            val config = McpServerConfig(
                name = "main",
                url = callServer.url,
                authToken = "secret-token",
            )
            val client = McpClient(config)

            val init = client.initialize()
            assertEquals("fake-mcp", init.serverName)
            assertEquals("0.9.0", init.serverVersion)
            assertEquals("sess-42", init.sessionId)
            assertEquals("Use tools carefully", init.instructions)
            assertTrue(init.capabilities.has("tools"))

            val tools = client.listTools()
            assertEquals(listOf("echo", "add", "remove"), tools.map { it.name })
            assertTrue(tools[0].inputSchema.getJSONObject("properties").has("msg"))
            assertEquals("desc add", tools[1].description)

            val call = client.callTool("echo", JSONObject().put("msg", "hi"))
            assertEquals("called", call.plainText())
            assertFalse(call.isError)
            assertEquals(1, call.structuredContent?.getInt("count"))

            val recorded = callServer.requestsFor("POST")
            val initReq = recorded.first()
            assertEquals("initialize", initReq.json().getString("method"))
            assertEquals("Bearer secret-token", initReq.header("Authorization"))
            assertTrue(initReq.header("Accept").orEmpty().contains("application/json"))
            assertTrue(initReq.header("Accept").orEmpty().contains("text/event-stream"))
            assertNull(initReq.header("Mcp-Protocol-Version"))
            assertEquals(
                McpProtocol.VERSION_2025_06_18,
                initReq.json().getJSONObject("params").getString("protocolVersion"),
            )

            val initializedNote = recorded[1]
            assertEquals("notifications/initialized", initializedNote.json().getString("method"))
            assertFalse(initializedNote.json().has("id"))
            assertEquals("sess-42", initializedNote.header("Mcp-Session-Id"))

            val listReq = recorded[2]
            assertEquals("tools/list", listReq.json().getString("method"))
            assertEquals("sess-42", listReq.header("Mcp-Session-Id"))
            assertEquals(McpProtocol.VERSION_2025_06_18, listReq.header("Mcp-Protocol-Version"))

            val callReq = recorded.last()
            assertEquals("tools/call", callReq.json().getString("method"))
            val callParams = callReq.json().getJSONObject("params")
            assertEquals("echo", callParams.getString("name"))
            assertEquals("hi", callParams.getJSONObject("arguments").getString("msg"))

            client.close()
            assertFalse(client.isInitialized)
            assertTrue(callServer.requestsFor("DELETE").isNotEmpty())
            assertEquals("sess-42", callServer.requestsFor("DELETE").first().header("Mcp-Session-Id"))
        }
    }

    @Test
    fun callsToolWithSseStreamResponse() = runBlocking {
        val server = FakeMcpServer { req, ex ->
            if (req.method == "DELETE") {
                ex.replyEmpty(204)
                return@FakeMcpServer
            }
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/call" -> {
                    val result = JSONObject().put(
                        "content",
                        JSONArray().put(JSONObject().put("type", "text").put("text", "from sse")),
                    )
                    val notification = JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("method", "notifications/message")
                        .put("params", JSONObject().put("level", "info").put("data", "working"))
                    val chunks = listOf(
                        "event: message\r\ndata: $notification\r\n\r\n",
                        "data: " + rpcResult(id, result) + "\n\n",
                    )
                    ex.replySse(chunks)
                }
            }
        }
        server.use {
            val client = McpClient(McpServerConfig(name = "sse", url = server.url))
            val result = client.callTool("echo", JSONObject())
            assertEquals("from sse", result.plainText())
            assertFalse(result.isError)
            val callReq = server.requestsFor("POST").last()
            assertEquals("tools/call", callReq.json().getString("method"))
        }
    }

    @Test
    fun jsonRpcErrorIsStructuredAndNotRetried() = runBlocking {
        val delays = mutableListOf<Long>()
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/call" -> ex.replyJson(200, rpcError(id, -32602, "Unknown tool"))
                else -> ex.replyJson(200, rpcError(id, -32601, "Method not found"))
            }
        }
        server.use {
            val transport = McpHttpTransport(sleeper = { delays += it })
            val client = McpClient(
                McpServerConfig(name = "rpc", url = server.url, maxRetries = 3),
                transport,
            )
            try {
                client.callTool("missing", JSONObject())
                fail("expected McpException")
            } catch (e: McpException) {
                assertEquals("RPC_ERROR", e.code)
                assertEquals(-32602, e.rpcCode)
                assertEquals("Unknown tool", e.message)
                assertFalse(e.retryable)
            }
            val calls = server.requests.filter { it.json().optString("method") == "tools/call" }
            assertEquals(1, calls.size)
            assertTrue(delays.isEmpty())
        }
    }

    @Test
    fun retriesTransientHttpStatusWithBackoff() = runBlocking {
        val delays = mutableListOf<Long>()
        var listAttempts = 0
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/list" -> {
                    listAttempts++
                    if (listAttempts == 1) {
                        ex.replyJson(503, """{"error":"temporarily unavailable"}""")
                    } else {
                        ex.replyJson(
                            200,
                            rpcResult(id, JSONObject().put("tools", JSONArray().put(toolJson("echo")))),
                        )
                    }
                }
            }
        }
        server.use {
            val transport = McpHttpTransport(sleeper = { delays += it })
            val client = McpClient(
                McpServerConfig(name = "retry", url = server.url, maxRetries = 2),
                transport,
            )
            val tools = client.listTools()
            assertEquals(listOf("echo"), tools.map { it.name })
            assertEquals(2, listAttempts)
            assertEquals(listOf(200L), delays)
        }
    }

    @Test
    fun doesNotRetryClientHttpErrors() = runBlocking {
        val delays = mutableListOf<Long>()
        val server = FakeMcpServer { _, ex ->
            ex.replyJson(401, """{"error":"unauthorized"}""")
        }
        server.use {
            val transport = McpHttpTransport(sleeper = { delays += it })
            val client = McpClient(
                McpServerConfig(name = "auth", url = server.url, maxRetries = 3),
                transport,
            )
            try {
                client.initialize()
                fail("expected McpException")
            } catch (e: McpException) {
                assertEquals("HTTP_ERROR", e.code)
                assertFalse(e.retryable)
                assertTrue(e.message.orEmpty().contains("401"))
            }
            assertEquals(1, server.requests.size)
            assertTrue(delays.isEmpty())
        }
    }

    @Test
    fun timeoutProducesTimeoutError() = runBlocking {
        val server = FakeMcpServer { _, ex ->
            try {
                Thread.sleep(1500)
            } catch (_: InterruptedException) {
                // client cancelled the connection
            }
            runCatching { ex.replyEmpty(204) }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "slow", url = server.url, timeoutMs = 150, maxRetries = 0),
            )
            val started = System.nanoTime()
            try {
                client.initialize()
                fail("expected timeout")
            } catch (e: McpException) {
                assertEquals("TIMEOUT", e.code)
                assertTrue(e.retryable)
            }
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue("elapsed=$elapsedMs", elapsedMs < 1200)
            assertNull(client.currentSessionId)
        }
    }

    @Test
    fun cancellationAbortsInFlightRequest() = runBlocking {
        val server = FakeMcpServer { _, ex ->
            try {
                Thread.sleep(2500)
            } catch (_: InterruptedException) {
            }
            runCatching { ex.replyEmpty(204) }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "cancel", url = server.url, timeoutMs = 5000, maxRetries = 0),
            )
            val started = System.nanoTime()
            val job = launch(Dispatchers.Default) {
                try {
                    client.initialize()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    throw AssertionError("unexpected exception: $e")
                }
            }
            delay(150)
            job.cancel()
            job.join()
            val elapsedMs = (System.nanoTime() - started) / 1_000_000
            assertTrue(job.isCancelled)
            assertTrue("elapsed=$elapsedMs", elapsedMs < 1500)
        }
    }

    @Test
    fun allowListFiltersListingAndBlocksCalls() = runBlocking {
        val allowServer = FakeMcpServer { req, ex ->
            if (req.method == "DELETE") {
                ex.replyEmpty(204)
                return@FakeMcpServer
            }
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/list" -> ex.replyJson(
                    200,
                    rpcResult(
                        id,
                        JSONObject().put("tools", JSONArray().put(toolJson("echo")).put(toolJson("delete"))),
                    ),
                )
                "tools/call" -> ex.replyJson(
                    200,
                    rpcResult(
                        id,
                        JSONObject().put(
                            "content",
                            JSONArray().put(JSONObject().put("type", "text").put("text", "ok")),
                        ),
                    ),
                )
            }
        }
        allowServer.use {
            val client = McpClient(
                McpServerConfig(name = "allow", url = allowServer.url, allowedTools = listOf("echo")),
            )
            assertEquals(listOf("echo"), client.listTools().map { it.name })
            assertEquals(
                listOf("echo", "delete"),
                client.listTools(includeDisallowed = true).map { it.name },
            )
            try {
                client.callTool("delete", JSONObject())
                fail("expected TOOL_NOT_ALLOWED")
            } catch (e: McpException) {
                assertEquals("TOOL_NOT_ALLOWED", e.code)
                assertFalse(e.retryable)
            }
            val callRequests = allowServer.requests.filter { it.json().optString("method") == "tools/call" }
            assertTrue(callRequests.isEmpty())

            val ok = client.callTool("echo", JSONObject())
            assertEquals("ok", ok.plainText())
            assertEquals(
                1,
                allowServer.requests.count { it.json().optString("method") == "tools/call" },
            )
        }
    }

    @Test
    fun sseWithoutMatchingResponseFails() = runBlocking {
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/call" -> ex.replySse(
                    listOf(
                        "event: message\ndata: {\"jsonrpc\":\"2.0\",\"method\":\"notifications/progress\",\"params\":{}}\n\n",
                    ),
                )
            }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "badsse", url = server.url, maxRetries = 0),
            )
            try {
                client.callTool("echo", JSONObject())
                fail("expected INVALID_RESPONSE")
            } catch (e: McpException) {
                assertEquals("INVALID_RESPONSE", e.code)
            }
        }
    }

    @Test
    fun toolErrorResultIsReturnedNotThrown() = runBlocking {
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/call" -> ex.replyJson(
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
            }
        }
        server.use {
            val client = McpClient(McpServerConfig(name = "err", url = server.url))
            val result = client.callTool("fail", JSONObject())
            assertTrue(result.isError)
            assertEquals("boom", result.plainText())
        }
    }

    @Test
    fun clientHeaderAuthenticationOverridesBearer() = runBlocking {
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
            }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(
                    name = "hdr",
                    url = server.url,
                    headers = mapOf("Authorization" to "Custom abc", "X-Trace" to "1"),
                    authToken = "ignored-token",
                ),
            )
            client.initialize()
            val initReq = server.requests.first()
            assertEquals("Custom abc", initReq.header("Authorization"))
            assertEquals("1", initReq.header("X-Trace"))
            assertNotNull(initReq.header("Content-Type"))
        }
    }

    @Test
    fun toolsCallIsNotRetriedOnServerErrorOrEmptyBody() = runBlocking {
        val delays = mutableListOf<Long>()
        var mode = "503"
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/call" -> if (mode == "503") {
                    ex.replyJson(503, """{"error":"temporarily unavailable"}""")
                } else {
                    ex.replyEmpty(200)
                }
            }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "no-retry", url = server.url, maxRetries = 3),
                McpHttpTransport(sleeper = { delays += it }),
            )
            try {
                client.callTool("tap", JSONObject())
                fail("expected HTTP_ERROR")
            } catch (e: McpException) {
                assertEquals("HTTP_ERROR", e.code)
                assertTrue(e.retryable)
            }
            assertEquals(1, server.requests.count { it.json().optString("method") == "tools/call" })
            assertTrue(delays.isEmpty())

            mode = "empty"
            try {
                client.callTool("tap", JSONObject())
                fail("expected INVALID_RESPONSE")
            } catch (e: McpException) {
                assertEquals("INVALID_RESPONSE", e.code)
            }
            assertEquals(2, server.requests.count { it.json().optString("method") == "tools/call" })
            assertTrue(delays.isEmpty())
        }
    }

    @Test
    fun redirectsAreNotFollowedAndAuthHeadersDoNotLeak() = runBlocking {
        val target = FakeMcpServer { _, ex -> ex.replyJson(200, "{}") }
        target.use {
            val source = FakeMcpServer { _, ex ->
                ex.replyJson(302, "", mapOf("Location" to target.url))
            }
            source.use {
                val client = McpClient(
                    McpServerConfig(
                        name = "redirect",
                        url = source.url,
                        authToken = "secret-token",
                        headers = mapOf("X-Api-Key" to "secret-key"),
                        maxRetries = 0,
                    ),
                )
                try {
                    client.initialize()
                    fail("expected HTTP_ERROR")
                } catch (e: McpException) {
                    assertEquals("HTTP_ERROR", e.code)
                    assertTrue(e.message.orEmpty().contains("302"))
                }
                assertEquals(1, source.requests.size)
                assertTrue(target.requests.isEmpty())
            }
        }
    }

    @Test
    fun rejectsUnsupportedProtocolVersion() = runBlocking {
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult("1999-01-01")))
                else -> ex.replyEmpty(202)
            }
        }
        server.use {
            val client = McpClient(McpServerConfig(name = "old", url = server.url))
            try {
                client.initialize()
                fail("expected PROTOCOL_ERROR")
            } catch (e: McpException) {
                assertEquals("PROTOCOL_ERROR", e.code)
            }
            assertFalse(client.isInitialized)
            assertNull(client.currentSessionId)
            assertEquals(1, server.requests.size)
        }
    }

    @Test
    fun answersServerRequestsAndDeliversNotificationsFromSse() = runBlocking {
        val notifications = mutableListOf<JSONObject>()
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val method = body.optString("method")
            val id = body.opt("id")
            if (method.isEmpty() && (body.has("result") || body.has("error"))) {
                ex.replyEmpty(202)
                return@FakeMcpServer
            }
            when (method) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/call" -> {
                    val result = JSONObject().put(
                        "content",
                        JSONArray().put(JSONObject().put("type", "text").put("text", "ok")),
                    )
                    val chunks = listOf(
                        "event: message\ndata: " +
                            JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", "srv-ping")
                                .put("method", "ping")
                                .toString() + "\n\n",
                        "event: message\ndata: " +
                            JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("method", "notifications/message")
                                .put("params", JSONObject().put("level", "info"))
                                .toString() + "\n\n",
                        "event: message\ndata: " +
                            JSONObject()
                                .put("jsonrpc", "2.0")
                                .put("id", 99)
                                .put("method", "sampling/createMessage")
                                .toString() + "\n\n",
                        "data: " + rpcResult(id, result) + "\n\n",
                    )
                    ex.replySse(chunks)
                }
            }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "srv", url = server.url),
                onNotification = { notifications += it },
            )
            assertEquals("ok", client.callTool("echo", JSONObject()).plainText())
            val pongs = server.requests.filter {
                !it.json().has("method") &&
                    it.json().opt("id") == "srv-ping"
            }
            assertEquals(1, pongs.size)
            assertTrue(pongs.first().json().has("result"))
            val notFound = server.requests.filter {
                !it.json().has("method") &&
                    it.json().opt("id") == 99
            }
            assertEquals(1, notFound.size)
            assertEquals(-32601, notFound.first().json().getJSONObject("error").getInt("code"))
            assertEquals(
                listOf("notifications/message"),
                notifications.map { it.getString("method") },
            )
        }
    }

    @Test
    fun failedInitializedNotificationDoesNotLeaveHalfInitializedSession() = runBlocking {
        var initCount = 0
        var failNotification = true
        val server = FakeMcpServer { req, ex ->
            if (req.method == "DELETE") {
                ex.replyEmpty(204)
                return@FakeMcpServer
            }
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> {
                    initCount++
                    ex.replyJson(
                        200,
                        rpcResult(id, initResult()),
                        mapOf("Mcp-Session-Id" to "sess-$initCount"),
                    )
                }
                "notifications/initialized" -> {
                    if (failNotification) {
                        ex.replyJson(500, """{"error":"temporary"}""")
                    } else {
                        ex.replyEmpty(202)
                    }
                }
            }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "half", url = server.url, maxRetries = 0),
            )
            try {
                client.initialize()
                fail("expected HTTP_ERROR")
            } catch (e: McpException) {
                assertEquals("HTTP_ERROR", e.code)
            }
            assertFalse(client.isInitialized)
            assertNull(client.currentSessionId)
            assertNull(client.currentProtocolVersion)

            failNotification = false
            val init = client.initialize()
            assertEquals("sess-2", init.sessionId)
            val initRequests = server.requests.filter {
                it.method == "POST" && it.json().optString("method") == "initialize"
            }
            assertEquals(2, initRequests.size)
            assertNull(initRequests.last().header("Mcp-Session-Id"))
        }
    }

    @Test
    fun parsesErrorDataCodeHintAndRetryable() = runBlocking {
        val server = FakeMcpServer { req, ex ->
            val body = JSONObject(req.body)
            val id = body.opt("id")
            when (body.optString("method")) {
                "initialize" -> ex.replyJson(200, rpcResult(id, initResult()))
                "notifications/initialized" -> ex.replyEmpty(202)
                "tools/call" -> ex.replyJson(
                    200,
                    JSONObject()
                        .put("jsonrpc", "2.0")
                        .put("id", id)
                        .put(
                            "error",
                            JSONObject()
                                .put("code", -32003)
                                .put("message", "Tool timed out")
                                .put(
                                    "data",
                                    JSONObject()
                                        .put("code", "TIMEOUT")
                                        .put("reason", "Tool timed out")
                                        .put("hint", "Retry later")
                                        .put("retryable", true),
                                ),
                        )
                        .toString(),
                )
            }
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "data", url = server.url, maxRetries = 2),
            )
            try {
                client.callTool("tap", JSONObject())
                fail("expected TIMEOUT")
            } catch (e: McpException) {
                assertEquals("TIMEOUT", e.code)
                assertEquals(-32003, e.rpcCode)
                assertTrue(e.retryable)
                assertEquals("Retry later", e.hint)
            }
            assertEquals(1, server.requests.count { it.json().optString("method") == "tools/call" })
        }
    }

    @Test
    fun httpErrorBodyIsNotLeaked() = runBlocking {
        val server = FakeMcpServer { _, ex ->
            ex.replyJson(500, """{"secret":"do-not-leak-me"}""")
        }
        server.use {
            val client = McpClient(
                McpServerConfig(name = "leak", url = server.url, maxRetries = 0),
            )
            try {
                client.initialize()
                fail("expected HTTP_ERROR")
            } catch (e: McpException) {
                assertEquals("HTTP_ERROR", e.code)
                assertFalse(e.message.orEmpty().contains("do-not-leak-me"))
            }
        }
    }
}
