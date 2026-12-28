package com.lldroid.agent.mcp

import org.json.JSONObject
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSchemaTest {
    private val schema = JSONObject(
        """
        {
          "type": "object",
          "additionalProperties": false,
          "required": ["id", "name"],
          "properties": {
            "id": {"type": "integer", "minimum": 1, "maximum": 10},
            "name": {"type": "string", "minLength": 2, "maxLength": 5, "pattern": "^[a-z]+$"},
            "flag": {"type": "boolean"},
            "mode": {"type": "string", "enum": ["a", "b"]},
            "ratio": {"type": "number", "minimum": 0, "maximum": 1},
            "tags": {"type": "array", "items": {"type": "string"}, "minItems": 1, "maxItems": 2}
          }
        }
        """.trimIndent(),
    )

    @Test
    fun acceptsValidNestedValues() {
        val value = JSONObject()
            .put("id", 5)
            .put("name", "abc")
            .put("flag", true)
            .put("mode", "a")
            .put("ratio", 0.5)
            .put("tags", org.json.JSONArray().put("x"))
        assertNull(McpSchemaValidator.validate(schema, value))
    }

    @Test
    fun rejectsMissingUnknownWrongTypesAndBounds() {
        assertTrue(violation(JSONObject().put("id", 5)).contains("missing required parameter 'arguments.name'"))
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "abc").put("extra", 1))
                .contains("unknown parameter 'extra'"),
        )
        assertTrue(
            violation(JSONObject().put("id", "5").put("name", "abc")).contains("must be an integer"),
        )
        // Целые, пришедшие как Double (1.0), валидны по JSON Schema.
        assertNull(McpSchemaValidator.validate(schema, JSONObject().put("id", 5.0).put("name", "abc")))
        assertTrue(
            violation(JSONObject().put("id", 5.5).put("name", "abc")).contains("must be an integer"),
        )
        assertTrue(
            violation(JSONObject().put("id", 11).put("name", "abc")).contains("must be <= 10"),
        )
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "a")).contains("at least 2"),
        )
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "ABCD")).contains("does not match"),
        )
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "abc").put("mode", "c"))
                .contains("must be one of"),
        )
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "abc").put("flag", "true"))
                .contains("must be a boolean"),
        )
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "abc").put("ratio", 2))
                .contains("must be <= 1.0"),
        )
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "abc").put("tags", org.json.JSONArray()))
                .contains("at least 1"),
        )
        assertTrue(
            violation(JSONObject().put("id", 5).put("name", "abc").put("flag", JSONObject.NULL))
                .contains("must not be null"),
        )
        assertTrue(violation("not-an-object").contains("must be an object"))
    }

    @Test
    fun acceptsIntegralDoubleForIntegerSchema() {
        val value = JSONObject()
            .put("id", 5.0)
            .put("name", "abc")
            .put("flag", true)
            .put("mode", "a")
            .put("ratio", 0.5)
            .put("tags", org.json.JSONArray().put("x"))
        assertNull(McpSchemaValidator.validate(schema, value))
    }

    @Test
    fun policyRejectsInvalidConfiguration() {
        assertThrows(IllegalArgumentException::class.java) {
            McpPolicy(requireAuth = true, authToken = null)
        }
    }

    private fun violation(value: Any?): String {
        val result = McpSchemaValidator.validate(schema, value)
        return result?.reason ?: ""
    }
}
