package com.lldroid.agent.mcp.client

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class McpConfigCodecTest {
    private fun sample() = McpServerConfig(
        name = "main",
        displayName = "Main server",
        url = "https://mcp.example.com/mcp",
        headers = mapOf("X-Api-Key" to "header-secret", "X-Trace" to "visible"),
        authToken = "token-secret",
        enabled = true,
        allowedTools = listOf("echo"),
        timeoutMs = 12_000,
        maxRetries = 1,
    )

    @Test
    fun encodeDecodeRoundTrip() {
        val original = listOf(sample(), sample().copy(name = "second", enabled = false, allowedTools = emptyList()))
        val encoded = McpConfigCodec.encode(original)
        val decoded = McpConfigCodec.decode(encoded)
        assertEquals(original, decoded)
        assertTrue(McpConfigCodec.decode(null).isEmpty())
        assertTrue(McpConfigCodec.decode("   ").isEmpty())
    }

    @Test
    fun acceptsBareArrayFormat() {
        val encoded = McpConfigCodec.encode(listOf(sample()))
        val array = JSONObject(encoded).getJSONArray("servers")
        val decoded = McpConfigCodec.decode(array.toString())
        assertEquals(1, decoded.size)
        assertEquals("main", decoded[0].name)
    }

    @Test
    fun secretsAreRedactedInLogsAndExport() {
        val server = sample()
        val text = server.toString()
        assertFalse(text.contains("token-secret"))
        assertFalse(text.contains("header-secret"))
        assertTrue(text.contains("visible"))

        val redacted = server.redactedJson()
        assertEquals("***", redacted.getJSONObject("headers").getString("X-Api-Key"))
        assertEquals("***", redacted.getString("authToken"))
        val redactedText = McpConfigCodec.encode(listOf(server), includeSecrets = false)
        assertFalse(redactedText.contains("token-secret"))
        assertFalse(redactedText.contains("header-secret"))
        assertTrue(redactedText.contains("visible"))
    }

    @Test
    fun redactsUrlCredentialsQueryAndFragment() {
        val redacted = McpRedaction.redactUrl("https://user:pass@mcp.example.com:8443/mcp?token=abc&x=1#frag")
        assertFalse(redacted.contains("user"))
        assertFalse(redacted.contains("pass"))
        assertFalse(redacted.contains("abc"))
        assertTrue(redacted.startsWith("https://mcp.example.com:8443/mcp"))
        assertTrue(redacted.contains("token=***"))
        assertEquals("https://mcp.example.com/mcp", McpRedaction.redactUrl("https://mcp.example.com/mcp"))
    }

    @Test
    fun detectsSensitiveHeaders() {
        assertTrue(McpRedaction.isSensitiveHeader("Authorization"))
        assertTrue(McpRedaction.isSensitiveHeader("X-Api-Key"))
        assertTrue(McpRedaction.isSensitiveHeader("Cookie"))
        assertTrue(McpRedaction.isSensitiveHeader("X-Session-Token"))
        assertFalse(McpRedaction.isSensitiveHeader("Accept"))
        assertFalse(McpRedaction.isSensitiveHeader("X-Trace"))
    }

    @Test
    fun rejectsInvalidJsonWithoutLeakingSecrets() {
        val e1 = assertThrows(McpConfigException::class.java) { McpConfigCodec.decode("{not json") }
        assertEquals("INVALID_JSON", e1.code)

        val raw = """{"servers":[{"name":"main","url":"ftp://bad","headers":{"X-Api-Key":"top-secret-value"}}]}"""
        val e2 = assertThrows(McpConfigException::class.java) { McpConfigCodec.decode(raw) }
        assertEquals("INVALID_URL", e2.code)
        assertFalse(e2.message.orEmpty().contains("top-secret-value"))
    }

    @Test
    fun validatesFieldsAndDuplicates() {
        assertEquals("INVALID_NAME", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode("""{"servers":[{"name":"bad name","url":"https://x.test/mcp"}]}""")
        }.code)
        assertEquals("INVALID_URL", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode("""{"servers":[{"name":"ok","url":"not a url"}]}""")
        }.code)
        assertEquals("INVALID_TIMEOUT", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode("""{"servers":[{"name":"ok","url":"https://x.test/mcp","timeoutMs":10}]}""")
        }.code)
        assertEquals("INVALID_RETRIES", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode("""{"servers":[{"name":"ok","url":"https://x.test/mcp","maxRetries":9}]}""")
        }.code)
        assertEquals("INVALID_HEADER", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode(
                """{"servers":[{"name":"ok","url":"https://x.test/mcp","headers":{"X-Test":"a\r\nb"}}]}""",
            )
        }.code)
        assertEquals("INVALID_AUTH", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode(
                """{"servers":[{"name":"ok","url":"https://x.test/mcp","authToken":"a\nb"}]}""",
            )
        }.code)
        assertEquals("INVALID_ALLOW_LIST", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode(
                """{"servers":[{"name":"ok","url":"https://x.test/mcp","allowedTools":"echo"}]}""",
            )
        }.code)
        assertEquals("DUPLICATE_SERVER", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode(
                """{"servers":[{"name":"dup","url":"https://a.test/mcp"},{"name":"DUP","url":"https://b.test/mcp"}]}""",
            )
        }.code)
        assertEquals("INVALID_CONFIG", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode("""{"servers":{}}""")
        }.code)
        assertEquals("INVALID_ENABLED", assertThrows(McpConfigException::class.java) {
            McpConfigCodec.decode("""{"servers":[{"name":"ok","url":"https://x.test/mcp","enabled":"yes"}]}""")
        }.code)
    }

    @Test
    fun allowListSemantics() {
        val all = sample().copy(allowedTools = emptyList())
        assertTrue(all.isToolAllowed("anything"))
        val star = sample().copy(allowedTools = listOf("*"))
        assertTrue(star.isToolAllowed("anything"))
        assertTrue(sample().isToolAllowed("echo"))
        assertFalse(sample().isToolAllowed("delete"))
    }

    @Test
    fun optionalFieldsGetDefaults() {
        val server = McpConfigCodec.decode("""{"servers":[{"name":"srv","url":"http://127.0.0.1:8080/mcp"}]}""").single()
        assertEquals("srv", server.displayName)
        assertNull(server.authToken)
        assertTrue(server.enabled)
        assertTrue(server.allowedTools.isEmpty())
        assertEquals(McpServerConfig.DEFAULT_TIMEOUT_MS, server.timeoutMs)
        assertEquals(McpServerConfig.DEFAULT_MAX_RETRIES, server.maxRetries)
        assertEquals(McpProtocol.VERSION_2025_06_18, server.protocolVersion)
    }

    @Test
    fun validateReportsAllIssues() {
        val bad = McpServerConfig(name = "bad name", url = "ftp://x", timeoutMs = 1, maxRetries = 99)
        val issues = McpConfigValidator.validate(bad)
        val codes = issues.map { it.code }.toSet()
        assertTrue(codes.containsAll(setOf("INVALID_NAME", "INVALID_URL", "INVALID_TIMEOUT", "INVALID_RETRIES")))
    }
}
