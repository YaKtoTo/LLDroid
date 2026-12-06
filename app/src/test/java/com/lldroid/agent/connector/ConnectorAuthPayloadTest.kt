package com.lldroid.agent.connector

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ConnectorAuthPayloadTest {
    @Test
    fun legacyHelloIsDetected() {
        assertTrue(ConnectorAuthPayload.isLegacyHello(JSONObject().put("deviceToken", "x")))
        assertTrue(ConnectorAuthPayload.isLegacyHello(JSONObject().put("pairingCode", "123456")))
        assertFalse(ConnectorAuthPayload.isLegacyHello(JSONObject().put("nonce", "n")))
    }

    @Test
    fun authIncludesOnlyPresentSecrets() {
        val both = ConnectorAuthPayload.buildAuth("123456", "tok")
        assertEquals("123456", both.optString("pairingCode"))
        assertEquals("tok", both.optString("deviceToken"))

        val codeOnly = ConnectorAuthPayload.buildAuth("123456", "")
        assertEquals("123456", codeOnly.optString("pairingCode"))
        assertFalse(codeOnly.has("deviceToken"))

        val empty = ConnectorAuthPayload.buildAuth("", "")
        assertEquals(0, empty.length())
    }

    @Test
    fun grantKeyIsStableAndScopedToValue() {
        val first = ConnectorAuthPayload.grantKey("shell.exec", "getprop ro.build.version.release")
        val second = ConnectorAuthPayload.grantKey("shell.exec", "getprop ro.build.version.release")
        val other = ConnectorAuthPayload.grantKey("shell.exec", "getprop ro.product.model")
        assertEquals(first, second)
        assertTrue(first != other)
        assertTrue(first.startsWith("shell.exec:"))
    }

    @Test
    fun scopesAreParsed() {
        val scopes = ConnectorAuthPayload.parseScopes(
            JSONArray().put("read").put(" input ").put("").put("shell"),
        )
        assertEquals(setOf("read", "input", "shell"), scopes)
        assertTrue(ConnectorAuthPayload.parseScopes(null).isEmpty())
    }

    @Test
    fun initialAuthRequiresTokenUnlessDeviceAlreadyHasOne() {
        assertTrue(ConnectorAuthPayload.initialTokenRequired(false, false, ""))
        assertFalse(ConnectorAuthPayload.initialTokenRequired(false, true, ""))
        assertFalse(ConnectorAuthPayload.initialTokenRequired(true, false, ""))
        assertFalse(ConnectorAuthPayload.initialTokenRequired(false, false, "tok"))
    }

    @Test
    fun emptyScopesMeanNoPermission() {
        assertFalse(ConnectorAuthPayload.hasScope(emptySet(), "input"))
        assertTrue(ConnectorAuthPayload.hasScope(setOf("read", "input"), "input"))
        assertFalse(ConnectorAuthPayload.hasScope(setOf("read"), "input"))
    }

    @Test
    fun tokenExpiryIsEnforced() {
        val now = Instant.parse("2026-01-01T00:00:00Z")
        assertFalse(ConnectorAuthPayload.isExpired("", now))
        assertFalse(ConnectorAuthPayload.isExpired("2026-01-01T00:00:01Z", now))
        assertTrue(ConnectorAuthPayload.isExpired("2025-12-31T23:59:59Z", now))
        assertTrue(ConnectorAuthPayload.isExpired("not-a-date", now))
    }
}
