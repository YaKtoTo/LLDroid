package com.lldroid.agent.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.URL

private class TransportFake : McpLacpTransport {
    val calls = mutableListOf<Pair<String, JSONObject>>()
    var accessibilityAvailable = true
    var failPing = false

    override suspend fun request(method: String, params: JSONObject): JSONObject {
        calls.add(method to JSONObject(params.toString()))
        if (method == "connector.ping" && failPing) throw RuntimeException("offline")
        return when (method) {
            "connector.ping" -> JSONObject().put("time", "2026-12-26T00:00:00Z").put("uptimeMs", 10)
            "accessibility.status" -> JSONObject()
                .put("available", accessibilityAvailable)
                .put("canRead", accessibilityAvailable)
            "device.info" -> JSONObject().put("model", "Test").put("sdkInt", 35)
            "app.current" -> JSONObject().put("package", "com.android.settings").put("activity", JSONObject.NULL)
            "ui.snapshot" -> JSONObject().put("snapshotId", 3)
            "input.tap" -> JSONObject().put("ok", true)
            "app.launch" -> JSONObject().put("ok", true).put("package", params.optString("package"))
            "shell.exec" -> JSONObject().put("stdout", "14").put("exitCode", 0)
            "connector.stop" -> JSONObject().put("stopped", true)
            else -> JSONObject().put("ok", true)
        }
    }
}

class McpBridgeHttpTest {
    @Test
    fun lacpBridgeMapsToolsToProtocolMethods() = runBlocking {
        val transport = TransportFake()
        val bridge = LacpDeviceBridge(transport)
        bridge.uiSnapshot(
            JSONObject().put("includeInvisible", true).put("maxNodes", 50).put("focusedPackage", "com.android.settings"),
        )
        assertEquals("ui.snapshot", transport.calls.last().first)
        val snapshotParams = transport.calls.last().second
        assertTrue(snapshotParams.getBoolean("includeInvisible"))
        assertEquals(50, snapshotParams.getInt("maxNodes"))
        assertEquals("com.android.settings", snapshotParams.getString("focusedPackage"))

        bridge.tap(JSONObject().put("snapshotId", 3).put("x", 10).put("y", 20).put("durationMs", 100))
        assertEquals("input.tap", transport.calls.last().first)
        val tapParams = transport.calls.last().second
        assertEquals(3L, tapParams.getLong("snapshotId"))
        assertEquals(10, tapParams.getInt("x"))
        assertEquals(20, tapParams.getInt("y"))
        assertEquals(100, tapParams.getInt("durationMs"))

        bridge.launchApp(JSONObject().put("snapshotId", 3).put("package", "com.android.settings"))
        assertEquals("app.launch", transport.calls.last().first)
        assertEquals("com.android.settings", transport.calls.last().second.getString("package"))

        bridge.shellReadonly(JSONObject().put("snapshotId", 3).put("command", "getprop ro.build.version.release"))
        assertEquals("shell.exec", transport.calls.last().first)
        assertEquals("getprop ro.build.version.release", transport.calls.last().second.getString("command"))
    }

    @Test
    fun stopRoutesRunAndConnectorTargets() = runBlocking {
        val transport = TransportFake()
        var stoppedRunReason: String? = null
        val bridge = LacpDeviceBridge(transport) { reason ->
            stoppedRunReason = reason
            true
        }

        val all = bridge.stop(JSONObject().put("target", "all").put("reason", "user"))
        assertTrue(all.getBoolean("ok"))
        assertTrue(all.getBoolean("stopped"))
        assertTrue(all.getBoolean("runStopped"))
        assertTrue(all.getBoolean("connectorStopped"))
        assertEquals("user", stoppedRunReason)
        assertEquals("connector.stop", transport.calls.last().first)

        transport.calls.clear()
        stoppedRunReason = null
        val connectorOnly = bridge.stop(JSONObject().put("target", "connector"))
        assertEquals(1, transport.calls.size)
        assertEquals("connector.stop", transport.calls.single().first)
        assertNull(stoppedRunReason)
        assertFalse(connectorOnly.has("runStopped"))

        transport.calls.clear()
        val runOnly = bridge.stop(JSONObject().put("target", "run").put("reason", "cancel"))
        assertTrue(runOnly.getBoolean("runStopped"))
        assertEquals("cancel", stoppedRunReason)
        assertTrue(transport.calls.isEmpty())

        val runWithoutHook = LacpDeviceBridge(transport)
        val error = try {
            runBlocking { runWithoutHook.stop(JSONObject().put("target", "run")) }
            throw AssertionError("expected McpToolException")
        } catch (e: McpToolException) {
            e
        }
        assertEquals(McpErrorCodes.CODE_UNSUPPORTED, error.code)
    }

    @Test
    fun doctorAggregatesLacpChecks() = runBlocking {
        val transport = TransportFake()
        val bridge = LacpDeviceBridge(transport)
        val report = bridge.doctor(JSONObject())
        assertTrue(report.getBoolean("ok"))
        assertEquals(4, report.getJSONArray("checks").length())
        assertEquals("Test", report.getJSONObject("device").getString("model"))
        assertEquals("com.android.settings", report.getJSONObject("foregroundApp").getString("package"))
        assertTrue(report.getString("checkedAt").contains("T"))

        transport.accessibilityAvailable = false
        val degraded = bridge.doctor(JSONObject())
        assertFalse(degraded.getBoolean("ok"))

        transport.failPing = true
        val offline = bridge.doctor(JSONObject())
        assertFalse(offline.getBoolean("ok"))
        val first = offline.getJSONArray("checks").getJSONObject(0)
        assertEquals("ping", first.getString("name"))
        assertFalse(first.getBoolean("ok"))
    }

    @Test
    fun agentSkillRendersConnectionAndTools() {
        val text = McpAgentSkill.render(
            endpoint = "http://10.0.0.2:9000/mcp",
            statusEndpoint = "http://10.0.0.2:9000",
            authRequired = true,
            tools = McpToolCatalog.tools,
        )
        assertTrue(text.contains("http://10.0.0.2:9000/mcp"))
        assertTrue(text.contains("Authorization: Bearer"))
        assertTrue(text.contains("/health"))
        McpToolCatalog.names().forEach { name -> assertTrue(text.contains("**$name**")) }
        assertFalse(text.contains("{{"))
        val noAuth = McpAgentSkill.render(authRequired = false)
        assertTrue(noAuth.contains("auth is disabled"))
    }

    @Test
    fun httpHandlerRoutesStatusAndMcpWithAuth() = runBlocking {
        val transport = TransportFake()
        val bridge = LacpDeviceBridge(transport)
        val policy = McpPolicy(authToken = "secret", allowedTools = setOf("ui_snapshot", "doctor", "stop"))
        val server = McpServer(bridge, McpServerConfig(policy = policy), McpRuntimeState())
        val status = McpStatusService(server.bridge, server.state, server.policy)
        val handler = McpHttpHandler(server, status)
        val auth = mapOf("Authorization" to "Bearer secret")

        val health = handler.handle(McpHttpRequest("GET", "/health"))
        assertEquals(200, health.status)
        val healthJson = JSONObject(health.body)
        assertTrue(healthJson.getBoolean("ok"))
        assertEquals("ok", healthJson.getString("status"))

        val unauthorized = handler.handle(McpHttpRequest("GET", "/daemon"))
        assertEquals(401, unauthorized.status)
        assertEquals("UNAUTHORIZED", JSONObject(unauthorized.body).getJSONObject("error").getString("code"))
        assertTrue(unauthorized.headers.containsKey("WWW-Authenticate"))

        val daemon = handler.handle(McpHttpRequest("GET", "/daemon", auth))
        assertEquals(200, daemon.status)
        val daemonJson = JSONObject(daemon.body)
        assertEquals("lldroid-mcp", daemonJson.getJSONObject("daemon").getString("name"))
        assertTrue(daemonJson.getJSONObject("daemon").getBoolean("authRequired"))
        val allowed = daemonJson.getJSONObject("daemon").getJSONArray("allowedTools")
        assertEquals(
            listOf("ui_snapshot", "stop", "doctor"),
            (0 until allowed.length()).map { allowed.getString(it) },
        )

        server.state.startRun("r1", "open settings")
        server.state.updateRun(step = 1, note = "snapshot")
        val run = handler.handle(McpHttpRequest("GET", "/run", mapOf("X-LLDroid-Token" to "secret")))
        assertEquals(200, run.status)
        val runJson = JSONObject(run.body)
        assertTrue(runJson.getBoolean("running"))
        assertEquals("r1", runJson.getJSONObject("run").getString("id"))
        server.state.finishRun("done")

        val combined = handler.handle(McpHttpRequest("GET", "/status", auth))
        assertEquals(200, combined.status)
        val combinedJson = JSONObject(combined.body)
        assertTrue(combinedJson.has("daemon"))
        assertFalse(combinedJson.getBoolean("running"))
        assertEquals("done", combinedJson.getJSONObject("run").getString("status"))

        val doctor = handler.handle(McpHttpRequest("GET", "/doctor", auth))
        assertEquals(200, doctor.status)
        assertTrue(JSONObject(doctor.body).getBoolean("ok"))

        val missing = handler.handle(McpHttpRequest("GET", "/nope", auth))
        assertEquals(404, missing.status)
        assertEquals("NOT_FOUND", JSONObject(missing.body).getJSONObject("error").getString("code"))

        val wrongMethod = handler.handle(McpHttpRequest("POST", "/health"))
        assertEquals(405, wrongMethod.status)
        assertEquals("GET", wrongMethod.headers["Allow"])

        val mcpNoAuth = handler.handle(McpHttpRequest("POST", "/mcp", body = """{"jsonrpc":"2.0","id":1,"method":"initialize"}"""))
        assertEquals(401, mcpNoAuth.status)

        val initialize = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2024-11-05"}}"""
        val mcp = handler.handle(McpHttpRequest("POST", "/mcp", auth, initialize))
        assertEquals(200, mcp.status)
        assertEquals(1, JSONObject(mcp.body).getInt("id"))
        assertNotNull(JSONObject(mcp.body).getJSONObject("result").getString("protocolVersion"))

        val notification = handler.handle(
            McpHttpRequest("POST", "/mcp", auth, """{"jsonrpc":"2.0","method":"notifications/initialized"}"""),
        )
        assertEquals(202, notification.status)
    }

    @Test
    fun httpServerServesLoopbackJson() {
        val transport = TransportFake()
        val bridge = LacpDeviceBridge(transport)
        val policy = McpPolicy(authToken = "secret")
        val state = McpRuntimeState()
        val server = McpServer(bridge, McpServerConfig(policy = policy), state)
        val status = McpStatusService(server.bridge, server.state, server.policy)
        val handler = McpHttpHandler(server, status)
        val http = McpHttpServer(handler)
        val port = http.start()
        assertTrue(port > 0)
        try {
            state.startRun("run-http", "test")
            val health = request(port, "GET", "/health", null)
            assertEquals(200, health.first)
            assertTrue(JSONObject(health.second).getBoolean("ok"))

            val noAuth = request(port, "GET", "/run", null)
            assertEquals(401, noAuth.first)
            assertEquals("UNAUTHORIZED", JSONObject(noAuth.second).getJSONObject("error").getString("code"))

            val run = request(port, "GET", "/run", "Authorization" to "Bearer secret")
            assertEquals(200, run.first)
            assertTrue(JSONObject(run.second).getBoolean("running"))

            val daemon = request(port, "GET", "/daemon", "X-LLDroid-Token" to "secret")
            assertEquals(200, daemon.first)
            assertEquals("lldroid-mcp", JSONObject(daemon.second).getJSONObject("daemon").getString("name"))

            val initialize = request(
                port,
                "POST",
                "/mcp",
                "Authorization" to "Bearer secret",
                body = """{"jsonrpc":"2.0","id":4,"method":"initialize","params":{}}""",
            )
            assertEquals(200, initialize.first)
            val tools = request(
                port,
                "POST",
                "/mcp",
                "Authorization" to "Bearer secret",
                body = """{"jsonrpc":"2.0","id":5,"method":"tools/list"}""",
            )
            assertEquals(200, tools.first)
            assertEquals(6, JSONObject(tools.second).getJSONObject("result").getJSONArray("tools").length())
        } finally {
            http.stop()
        }
    }

    @Test
    fun stopReportsNotStoppedWhenNothingStopped() = runBlocking {
        val transport = TransportFake()
        val bridge = LacpDeviceBridge(transport) { false }
        val runOnly = bridge.stop(JSONObject().put("target", "run"))
        assertFalse(runOnly.getBoolean("stopped"))
        assertFalse(runOnly.getBoolean("runStopped"))
        assertFalse(runOnly.getBoolean("ok"))

        var response = JSONObject().put("stopped", false)
        val falseTransport = object : McpLacpTransport {
            override suspend fun request(method: String, params: JSONObject): JSONObject = response
        }
        val connectorOnly = LacpDeviceBridge(falseTransport).stop(
            JSONObject().put("target", "connector"),
        )
        assertFalse(connectorOnly.getBoolean("stopped"))
        assertFalse(connectorOnly.getBoolean("connectorStopped"))
        response = JSONObject().put("stopped", true)
        assertTrue(
            LacpDeviceBridge(falseTransport)
                .stop(JSONObject().put("target", "connector"))
                .getBoolean("stopped"),
        )
    }

    @Test
    fun httpServerAcceptsChunkedPost() {
        val transport = TransportFake()
        val bridge = LacpDeviceBridge(transport)
        val policy = McpPolicy(authToken = "secret")
        val server = McpServer(bridge, McpServerConfig(policy = policy), McpRuntimeState())
        val status = McpStatusService(server.bridge, server.state, server.policy)
        val http = McpHttpServer(McpHttpHandler(server, status))
        val port = http.start()
        try {
            val initBody = """{"jsonrpc":"2.0","id":1,"method":"initialize","params":{}}"""
            val init = chunkedRequest(port, initBody)
            assertEquals(200, init.first)
            val toolsBody = """{"jsonrpc":"2.0","id":2,"method":"tools/list"}"""
            val tools = chunkedRequest(port, toolsBody)
            assertEquals(200, tools.first)
            assertEquals(6, JSONObject(tools.second).getJSONObject("result").getJSONArray("tools").length())
        } finally {
            http.stop()
        }
    }

    private fun chunkedRequest(port: Int, body: String): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:$port/mcp").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = "POST"
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = false
            connection.doOutput = true
            connection.setChunkedStreamingMode(8)
            connection.setRequestProperty("Content-Type", "application/json")
            connection.setRequestProperty("Authorization", "Bearer secret")
            connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code < 400) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to text
        } finally {
            connection.disconnect()
        }
    }

    private fun request(
        port: Int,
        method: String,
        path: String,
        header: Pair<String, String>? = null,
        body: String? = null,
    ): Pair<Int, String> {
        val connection = URL("http://127.0.0.1:$port$path").openConnection() as HttpURLConnection
        try {
            connection.requestMethod = method
            connection.connectTimeout = 5000
            connection.readTimeout = 5000
            connection.instanceFollowRedirects = false
            if (header != null) connection.setRequestProperty(header.first, header.second)
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            val code = connection.responseCode
            val stream = if (code < 400) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            return code to text
        } finally {
            connection.disconnect()
        }
    }
}
