package com.lldroid.agent.mcp

import com.lldroid.agent.connector.ConnectorException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeBridge : McpDeviceBridge {
    val calls = mutableListOf<Pair<String, JSONObject>>()
    var handler: suspend (String, JSONObject) -> JSONObject = { name, _ ->
        when (name) {
            "ui_snapshot" -> JSONObject().put("snapshotId", 7).put("foregroundPackage", "com.android.settings")
            "tap" -> JSONObject().put("ok", true)
            "launch_app" -> JSONObject().put("ok", true)
            "shell_readonly" -> JSONObject().put("stdout", "14").put("exitCode", 0)
            "stop" -> JSONObject().put("ok", true).put("stopped", true)
            "doctor" -> JSONObject().put("ok", true).put("checks", org.json.JSONArray())
            else -> JSONObject().put("ok", true)
        }
    }

    private suspend fun record(name: String, params: JSONObject): JSONObject {
        calls.add(name to JSONObject(params.toString()))
        return handler(name, params)
    }

    override suspend fun uiSnapshot(params: JSONObject): JSONObject = record("ui_snapshot", params)
    override suspend fun tap(params: JSONObject): JSONObject = record("tap", params)
    override suspend fun launchApp(params: JSONObject): JSONObject = record("launch_app", params)
    override suspend fun shellReadonly(params: JSONObject): JSONObject = record("shell_readonly", params)
    override suspend fun stop(params: JSONObject): JSONObject = record("stop", params)
    override suspend fun doctor(params: JSONObject): JSONObject = record("doctor", params)
}

class McpServerTest {
    private fun server(
        bridge: McpDeviceBridge = FakeBridge(),
        policy: McpPolicy = McpPolicy(),
        maxToolTimeoutMs: Long = 60_000L,
        state: McpRuntimeState = McpRuntimeState(),
    ): McpServer = McpServer(
        bridge = bridge,
        config = McpServerConfig(policy = policy, maxToolTimeoutMs = maxToolTimeoutMs),
        state = state,
    )

    private suspend fun McpServer.handshake(token: String? = null) {
        val init = handle(
            """{"jsonrpc":"2.0","id":0,"method":"initialize","params":{}}""",
            token,
        )!!
        assertTrue(init.has("result"))
    }

    private fun call(tool: String, arguments: JSONObject = JSONObject(), id: Any = 1): String {
        val params = JSONObject().put("name", tool).put("arguments", arguments)
        return JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", id)
            .put("method", "tools/call")
            .put("params", params)
            .toString()
    }

    @Test
    fun initializeHandshakePingAndNotifications() = runBlocking {
        val server = server()
        val init = server.handle(
            """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"test","version":"1"}}}""",
        )!!
        assertEquals("2.0", init.getString("jsonrpc"))
        assertEquals(1, init.getInt("id"))
        val result = init.getJSONObject("result")
        assertEquals("2025-03-26", result.getString("protocolVersion"))
        assertEquals(McpProtocol.SERVER_NAME, result.getJSONObject("serverInfo").getString("name"))
        assertEquals(McpProtocol.SERVER_VERSION, result.getJSONObject("serverInfo").getString("version"))
        val toolsCap = result.getJSONObject("capabilities").getJSONObject("tools")
        assertFalse(toolsCap.getBoolean("listChanged"))
        assertTrue(result.getString("instructions").contains("ui_snapshot"))

        val fallback = server.handle(
            """{"jsonrpc":"2.0","id":2,"method":"initialize","params":{"protocolVersion":"1999-01-01"}}""",
        )!!
        assertEquals(
            McpProtocol.DEFAULT_PROTOCOL_VERSION,
            fallback.getJSONObject("result").getString("protocolVersion"),
        )

        val ping = server.handle("""{"jsonrpc":"2.0","id":"p","method":"ping"}""")!!
        assertEquals("p", ping.getString("id"))
        assertTrue(ping.getJSONObject("result").isEmpty)

        assertNull(server.handle("""{"jsonrpc":"2.0","method":"notifications/initialized"}"""))
        assertNull(server.handle("""{"jsonrpc":"2.0","method":"notifications/cancelled","params":{"requestId":1}}"""))
    }

    @Test
    fun toolsRequireInitializeHandshake() = runBlocking {
        val server = server()
        val callResponse = server.handle(call("doctor"))!!
        val error = callResponse.getJSONObject("error")
        assertEquals(-32005, error.getInt("code"))
        assertEquals("NOT_READY", error.getJSONObject("data").getString("code"))

        val listResponse = server.handle("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")!!
        assertEquals("NOT_READY", listResponse.getJSONObject("error").getJSONObject("data").getString("code"))

        server.handshake()
        assertTrue(
            server.handle(call("doctor", JSONObject(), id = 3))!!.has("result"),
        )
    }

    @Test
    fun parseAndProtocolErrorsAreStructured() = runBlocking {
        val server = server()

        val parse = server.handle("not json")!!
        assertEquals(-32700, parse.getJSONObject("error").getInt("code"))
        assertEquals("PARSE_ERROR", parse.getJSONObject("error").getJSONObject("data").getString("code"))
        assertEquals(JSONObject.NULL, parse.get("id"))

        val badVersion = server.handle("""{"jsonrpc":"1.0","id":1,"method":"ping"}""")!!
        assertEquals(-32600, badVersion.getJSONObject("error").getInt("code"))
        assertEquals("INVALID_REQUEST", badVersion.getJSONObject("error").getJSONObject("data").getString("code"))

        val emptyMethod = server.handle("""{"jsonrpc":"2.0","id":2,"method":""}""")!!
        assertEquals(-32600, emptyMethod.getJSONObject("error").getInt("code"))

        val badParams = server.handle("""{"jsonrpc":"2.0","id":3,"method":"ping","params":[]}""")!!
        assertEquals(-32600, badParams.getJSONObject("error").getInt("code"))

        val badId = server.handle("""{"jsonrpc":"2.0","id":true,"method":"ping"}""")!!
        assertEquals(-32600, badId.getJSONObject("error").getInt("code"))

        val unknown = server.handle("""{"jsonrpc":"2.0","id":4,"method":"nope"}""")!!
        val error = unknown.getJSONObject("error")
        assertEquals(-32601, error.getInt("code"))
        val data = error.getJSONObject("data")
        assertEquals("METHOD_NOT_FOUND", data.getString("code"))
        assertTrue(data.has("reason"))
        assertTrue(data.has("hint"))
        assertFalse(data.getBoolean("retryable"))
    }

    @Test
    fun toolsListContainsCatalogAndRespectsAllowListAndReadOnly() = runBlocking {
        val allServer = server()
        allServer.handshake()
        val all = allServer.handle("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""")!!
        val tools = all.getJSONObject("result").getJSONArray("tools")
        assertEquals(6, tools.length())
        val names = (0 until tools.length()).map { tools.getJSONObject(it).getString("name") }
        assertEquals(
            listOf("ui_snapshot", "tap", "launch_app", "shell_readonly", "stop", "doctor"),
            names,
        )
        for (i in 0 until tools.length()) {
            val tool = tools.getJSONObject(i)
            assertTrue(tool.getString("title").isNotBlank())
            assertTrue(tool.getString("description").isNotBlank())
            val schema = tool.getJSONObject("inputSchema")
            assertEquals("object", schema.getString("type"))
            assertFalse(schema.getBoolean("additionalProperties"))
        }

        val limitedServer = server(policy = McpPolicy(allowedTools = setOf("ui_snapshot", "doctor")))
        limitedServer.handshake()
        val limited = limitedServer
            .handle("""{"jsonrpc":"2.0","id":2,"method":"tools/list"}""")!!
        val limitedNames = limited.getJSONObject("result").getJSONArray("tools").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
        }
        assertEquals(listOf("ui_snapshot", "doctor"), limitedNames)

        val readOnlyServer = server(policy = McpPolicy(readOnly = true))
        readOnlyServer.handshake()
        val readOnly = readOnlyServer
            .handle("""{"jsonrpc":"2.0","id":3,"method":"tools/list"}""")!!
        val readOnlyNames = readOnly.getJSONObject("result").getJSONArray("tools").let { arr ->
            (0 until arr.length()).map { arr.getJSONObject(it).getString("name") }
        }
        assertEquals(listOf("ui_snapshot", "stop", "doctor"), readOnlyNames)
    }

    @Test
    fun toolsCallReturnsStructuredContentAndPassesArguments() = runBlocking {
        val bridge = FakeBridge()
        val server = server(bridge)
        server.handshake()
        val snapshot = server.handle(call("ui_snapshot", JSONObject().put("maxNodes", 50)))!!
        val result = snapshot.getJSONObject("result")
        assertFalse(result.getBoolean("isError"))
        assertEquals(7, result.getJSONObject("structuredContent").getInt("snapshotId"))
        val text = result.getJSONArray("content").getJSONObject(0).getString("text")
        assertEquals(7, JSONObject(text).getInt("snapshotId"))
        assertEquals("ui_snapshot", bridge.calls.single().first)
        assertEquals(50, bridge.calls.single().second.getInt("maxNodes"))

        val tap = server.handle(
            call(
                "tap",
                JSONObject().put("snapshotId", 7).put("x", 100).put("y", 200).put("durationMs", 50),
            ),
        )!!
        assertFalse(tap.getJSONObject("result").getBoolean("isError"))
        val tapArgs = bridge.calls.last().second
        assertEquals(7L, tapArgs.getLong("snapshotId"))
        assertEquals(100, tapArgs.getInt("x"))
        assertEquals(200, tapArgs.getInt("y"))
        assertEquals(50, tapArgs.getInt("durationMs"))
    }

    @Test
    fun validationRejectsInvalidArgumentsAndUnknownTools() = runBlocking {
        val bridge = FakeBridge()
        val server = server(bridge)
        server.handshake()

        val cases = listOf(
            call("tap", JSONObject().put("snapshotId", 1).put("y", 2)) to "missing required parameter",
            call("tap", JSONObject().put("snapshotId", 1).put("x", 2).put("y", 3).put("bogus", 1)) to "unknown parameter",
            call("tap", JSONObject().put("snapshotId", 1).put("x", "2").put("y", 3)) to "must be an integer",
            call("tap", JSONObject().put("snapshotId", 1).put("x", 2).put("y", 3).put("durationMs", 9999)) to "must be <= 5000",
            call("ui_snapshot", JSONObject().put("maxNodes", 0)) to "must be >= 1",
            call("launch_app", JSONObject().put("snapshotId", 1).put("package", "../evil")) to "does not match",
            call("stop", JSONObject().put("target", "everything")) to "must be one of",
            call("doctor", JSONObject().put("extra", true)) to "unknown parameter",
        )
        for ((message, expected) in cases) {
            val response = server.handle(message)!!
            val error = response.getJSONObject("error")
            assertEquals(-32602, error.getInt("code"))
            val data = error.getJSONObject("data")
            assertEquals("INVALID_PARAMS", data.getString("code"))
            assertTrue(data.getString("reason"), data.getString("reason").contains(expected))
            assertTrue(data.has("hint"))
        }
        assertEquals(0, bridge.calls.size)

        val missingName = server.handle(
            """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"arguments":{}}}""",
        )!!
        assertEquals("INVALID_PARAMS", missingName.getJSONObject("error").getJSONObject("data").getString("code"))

        val badArguments = server.handle(
            """{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{"name":"doctor","arguments":[]}}""",
        )!!
        assertEquals("INVALID_PARAMS", badArguments.getJSONObject("error").getJSONObject("data").getString("code"))

        val unknownTool = server.handle(call("nope"))!!
        val unknownData = unknownTool.getJSONObject("error").getJSONObject("data")
        assertEquals(-32602, unknownTool.getJSONObject("error").getInt("code"))
        assertEquals("TOOL_NOT_FOUND", unknownData.getString("code"))
    }

    @Test
    fun shellReadonlyUsesReadOnlyAllowList() = runBlocking {
        val bridge = FakeBridge()
        val server = server(bridge)
        server.handshake()
        val ok = server.handle(
            call(
                "shell_readonly",
                JSONObject().put("snapshotId", 1).put("command", "getprop ro.build.version.release"),
            ),
        )!!
        assertFalse(ok.getJSONObject("result").getBoolean("isError"))
        assertEquals("shell_readonly", bridge.calls.single().first)
        assertEquals("getprop ro.build.version.release", bridge.calls.single().second.getString("command"))

        val forbiddenCommands = listOf(
            "rm -rf /",
            "settings put secure accessibility_enabled 0",
            "pm uninstall com.example.app",
            "su -c id",
            "dumpsys notification",
        )
        for (cmd in forbiddenCommands) {
            val response = server.handle(
                call("shell_readonly", JSONObject().put("snapshotId", 1).put("command", cmd)),
            )!!
            val error = response.getJSONObject("error")
            assertEquals(-32002, error.getInt("code"))
            assertEquals("FORBIDDEN", error.getJSONObject("data").getString("code"))
        }
        val multiline = server.handle(
            call(
                "shell_readonly",
                JSONObject().put("snapshotId", 1).put("command", "getprop ro.build.version.release\nid"),
            ),
        )!!
        assertEquals("INVALID_PARAMS", multiline.getJSONObject("error").getJSONObject("data").getString("code"))
        assertEquals(1, bridge.calls.size)
    }

    @Test
    fun authAndToolAllowListAreEnforced() = runBlocking {
        val bridge = FakeBridge()
        val server = server(bridge, policy = McpPolicy(authToken = "s3cret"))
        val initialize = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""

        val missing = server.handle(initialize)!!
        assertEquals(-32001, missing.getJSONObject("error").getInt("code"))
        assertEquals("UNAUTHORIZED", missing.getJSONObject("error").getJSONObject("data").getString("code"))

        val wrong = server.handle(initialize, "nope")!!
        assertEquals(-32001, wrong.getJSONObject("error").getInt("code"))

        val ok = server.handle(initialize, "s3cret")!!
        assertTrue(ok.has("result"))

        val open = server(server().bridge, policy = McpPolicy())
        assertTrue(open.handle(initialize, null)!!.has("result"))

        val disallowed = server(
            bridge,
            policy = McpPolicy(authToken = "s3cret", allowedTools = setOf("ui_snapshot")),
        )
        disallowed.handshake("s3cret")
        val callDoctor = disallowed.handle(call("doctor"), "s3cret")!!
        val error = callDoctor.getJSONObject("error")
        assertEquals(-32002, error.getInt("code"))
        assertEquals("TOOL_NOT_ALLOWED", error.getJSONObject("data").getString("code"))
        assertEquals(0, bridge.calls.size)

        assertThrows(IllegalArgumentException::class.java) {
            McpPolicy(authToken = " ", requireAuth = true)
        }
        Unit
    }

    @Test
    fun bridgeErrorsBecomeStructuredToolErrors() = runBlocking {
        val bridge = FakeBridge()
        bridge.handler = { name, _ ->
            if (name == "tap") {
                throw ConnectorException(
                    "SNAPSHOT_STALE",
                    "Snapshot is stale",
                    retryable = true,
                    details = JSONObject().put("snapshotId", 1),
                )
            }
            if (name == "doctor") throw IllegalStateException("boom")
            JSONObject().put("ok", true)
        }
        val state = McpRuntimeState()
        val server = server(bridge, state = state)
        server.handshake()
        val tap = server.handle(
            call("tap", JSONObject().put("snapshotId", 1).put("x", 1).put("y", 2)),
        )!!
        val tapResult = tap.getJSONObject("result")
        assertTrue(tapResult.getBoolean("isError"))
        val structured = tapResult.getJSONObject("structuredContent")
        assertFalse(structured.getBoolean("ok"))
        val error = structured.getJSONObject("error")
        assertEquals("SNAPSHOT_STALE", error.getString("code"))
        assertEquals("Snapshot is stale", error.getString("reason"))
        assertTrue(error.getBoolean("retryable"))
        assertEquals(1, error.getJSONObject("details").getInt("snapshotId"))
        val text = tapResult.getJSONArray("content").getJSONObject(0).getString("text")
        assertEquals("SNAPSHOT_STALE", JSONObject(text).getJSONObject("error").getString("code"))

        val doctor = server.handle(call("doctor"))!!
        val doctorError = doctor.getJSONObject("result").getJSONObject("structuredContent").getJSONObject("error")
        assertEquals("INTERNAL", doctorError.getString("code"))
        val daemon = state.daemonStatus()
        assertEquals(2L, daemon.getJSONObject("daemon").getLong("toolCalls"))
        assertEquals(2L, daemon.getJSONObject("daemon").getLong("errors"))
        assertEquals("doctor", daemon.getJSONObject("daemon").getString("lastTool"))
    }

    @Test
    fun toolTimeoutReturnsStructuredTimeoutError() = runBlocking {
        val bridge = FakeBridge()
        bridge.handler = { _, _ ->
            delay(500)
            JSONObject().put("ok", true)
        }
        val state = McpRuntimeState()
        val server = server(bridge = bridge, maxToolTimeoutMs = 50L, state = state)
        server.handshake()
        val response = server.handle(
            call("tap", JSONObject().put("snapshotId", 1).put("x", 1).put("y", 2)),
        )!!
        val error = response.getJSONObject("error")
        assertEquals(-32003, error.getInt("code"))
        val data = error.getJSONObject("data")
        assertEquals("TIMEOUT", data.getString("code"))
        assertTrue(data.getBoolean("retryable"))
        assertEquals(50L, data.getJSONObject("details").getLong("timeoutMs"))
        val daemon = state.daemonStatus().getJSONObject("daemon")
        assertEquals(1L, daemon.getLong("toolCalls"))
        assertEquals(1L, daemon.getLong("errors"))
        assertEquals("TIMEOUT", daemon.getString("lastError"))
    }

    @Test
    fun toolResultWithOkFalseIsMarkedAsError() = runBlocking {
        val bridge = FakeBridge()
        bridge.handler = { name, _ ->
            if (name == "doctor") {
                JSONObject().put("ok", false).put("checks", org.json.JSONArray())
            } else {
                JSONObject().put("ok", true)
            }
        }
        val server = server(bridge)
        server.handshake()
        val response = server.handle(call("doctor"))!!
        val result = response.getJSONObject("result")
        assertTrue(result.getBoolean("isError"))
        assertFalse(result.getJSONObject("structuredContent").getBoolean("ok"))
    }

    @Test
    fun runtimeStateTracksRunLifecycle() {
        var now = 1000L
        val state = McpRuntimeState { now }
        val server = server(state = state)
        assertFalse(state.runStatus().getBoolean("running"))
        assertEquals(JSONObject.NULL, state.runStatus().get("run"))

        state.startRun("run-1", "open settings")
        now = 1500L
        state.updateRun(step = 2, note = "tapping")
        val running = state.runStatus()
        assertTrue(running.getBoolean("running"))
        val run = running.getJSONObject("run")
        assertEquals("run-1", run.getString("id"))
        assertEquals("open settings", run.getString("task"))
        assertEquals(2, run.getInt("step"))
        assertEquals("tapping", run.getString("note"))
        assertEquals(1000L, run.getLong("startedAt"))

        now = 2000L
        state.finishRun("done", "ok")
        val finished = server.state.runStatus()
        assertFalse(finished.getBoolean("running"))
        assertEquals("done", finished.getJSONObject("run").getString("status"))
        assertEquals(2000L, finished.getJSONObject("run").getLong("finishedAt"))

        val daemon = server.state.daemonStatus(McpPolicy(authToken = "x", allowedTools = setOf("doctor")))
            .getJSONObject("daemon")
        assertEquals("lldroid-mcp", daemon.getString("name"))
        assertEquals(1000L, daemon.getLong("startedAt"))
        assertEquals(1000L, daemon.getLong("uptimeMs"))
        assertTrue(daemon.getBoolean("authRequired"))
        assertEquals(1, daemon.getJSONArray("allowedTools").length())
        assertNotNull(server.visibleTools().firstOrNull { it.name == "doctor" })
    }
}
