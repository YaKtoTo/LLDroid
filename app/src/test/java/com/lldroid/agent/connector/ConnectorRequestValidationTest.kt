package com.lldroid.agent.connector

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class ConnectorRequestValidationTest {
    @Test
    fun requiredAndTypedParametersAreValidated() {
        val params = JSONObject()
        val missing = assertThrows(ConnectorException::class.java) {
            ConnectorRequestValidation.requireInt(params, "x")
        }
        assertEquals(ConnectorErrors.INVALID_PARAMS, missing.code)
        params.put("x", 1.0)
        assertEquals(1, ConnectorRequestValidation.requireInt(params, "x"))
        params.put("x", 1.5)
        assertThrows(ConnectorException::class.java) {
            ConnectorRequestValidation.requireInt(params, "x")
        }
        params.put("x", 5001)
        val bounds = assertThrows(ConnectorException::class.java) {
            ConnectorRequestValidation.requireInt(params, "x", 0, 5000)
        }
        assertTrue(bounds.message.orEmpty().contains("<= 5000"))

        params.put("flag", "yes")
        assertThrows(ConnectorException::class.java) {
            ConnectorRequestValidation.optionalBoolean(params, "flag", false)
        }
        params.put("text", 42)
        assertThrows(ConnectorException::class.java) {
            ConnectorRequestValidation.requireString(params, "text")
        }
        params.put("text", "ok")
        assertEquals("ok", ConnectorRequestValidation.requireString(params, "text"))
    }

    @Test
    fun unknownParametersAreRejected() {
        val params = JSONObject().put("snapshotId", 1).put("extra", true)
        val error = assertThrows(ConnectorException::class.java) {
            ConnectorRequestValidation.rejectUnknown(params, setOf("snapshotId"))
        }
        assertEquals(ConnectorErrors.INVALID_PARAMS, error.code)
        assertTrue(error.message.orEmpty().contains("extra"))
    }

    @Test
    fun parseErrorAndInvalidRequestFramesHaveData() {
        val parse = ConnectorErrors.toJson(
            null,
            ConnectorException(ConnectorErrors.PARSE_ERROR, "Parse error"),
        )
        val parseError = parse.getJSONObject("error")
        assertEquals(-32700, parseError.getInt("code"))
        val parseData = parseError.getJSONObject("data")
        assertEquals("PARSE_ERROR", parseData.getString("code"))
        assertEquals(false, parseData.getBoolean("retryable"))

        val invalid = ConnectorErrors.toJson(
            "req-1",
            ConnectorException(ConnectorErrors.INVALID_REQUEST, "Invalid request"),
        )
        val invalidError = invalid.getJSONObject("error")
        assertEquals(-32600, invalidError.getInt("code"))
        assertEquals("INVALID_REQUEST", invalidError.getJSONObject("data").getString("code"))
        assertEquals("req-1", invalid.getString("id"))
    }

    @Test
    fun announcedMaxFrameMatchesOutgoingLimit() {
        assertEquals(
            ConnectorProtocol.MAX_FRAME_BYTES,
            ConnectorProtocol.MAX_INCOMING_FRAME_BYTES,
        )
    }
}
