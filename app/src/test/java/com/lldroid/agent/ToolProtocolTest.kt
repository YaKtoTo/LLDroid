package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolProtocolTest {
    @Test
    fun structuredErrorJsonHasCodeReasonHint() {
        val json = ToolProtocol.errorJson(
            ToolProtocol.Failure(
                code = "INVALID_PARAMS",
                reason = "tap: missing target",
                hint = "Pass node, text, rid or x/y.",
            ),
        )
        assertFalse(json.getBoolean("ok"))
        val error = json.getJSONObject("error")
        assertEquals("INVALID_PARAMS", error.getString("code"))
        assertEquals("tap: missing target", error.getString("reason"))
        assertEquals("Pass node, text, rid or x/y.", error.getString("hint"))
        assertFalse(error.getBoolean("retryable"))
    }

    @Test
    fun validationRejectsBadParamsAndUnknownActions() {
        assertEquals(
            "UNKNOWN_ACTION",
            ToolProtocol.validate("fly", JSONObject())?.code,
        )
        assertEquals(
            "INVALID_PARAMS",
            ToolProtocol.validate("tap", JSONObject())?.code,
        )
        assertNull(
            ToolProtocol.validate(
                "tap",
                JSONObject().put("node", 3),
            ),
        )
        assertEquals(
            "INVALID_PARAMS",
            ToolProtocol.validate("shell", JSONObject())?.code,
        )
        assertNull(
            ToolProtocol.validate(
                "shell",
                JSONObject().put("cmd", "pwd"),
            ),
        )
        assertEquals(
            "INVALID_PARAMS",
            ToolProtocol.validate(
                "see_region",
                JSONObject().put("x", 0).put("y", 0).put("w", 0).put("h", 10),
            )?.code,
        )
        assertEquals(
            "TERMINAL_IN_BATCH",
            ToolProtocol.validateBatchStep("done", JSONObject())?.code,
        )
        assertNull(ToolProtocol.validateBatchStep("tap", JSONObject().put("node", 1)))
    }

    @Test
    fun dryRunPreviewDoesNotExecuteAndWarnsOnDangerousShell() {
        val params = JSONObject()
            .put("cmd", "rm -rf /sdcard/Download/tmp && echo done")
            .put("privileged", true)
            .put("dry_run", true)
        assertNull(ToolProtocol.validate("shell", params))
        val preview = ToolProtocol.dryRunPreview("shell", params)
        assertTrue(preview.getBoolean("ok"))
        assertTrue(preview.getBoolean("dry_run"))
        assertEquals("shell", preview.getString("action"))
        assertFalse(preview.getJSONObject("preview").has("dry_run"))
        assertEquals("rm -rf /sdcard/Download/tmp && echo done", preview.getJSONObject("preview").getString("cmd"))
        val warnings = preview.getJSONArray("warnings").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        }
        assertTrue(warnings.any { it.contains("recursive delete") })
        assertTrue(warnings.any { it.contains("privileged") })
    }

    @Test
    fun dryRunFileWriteWarnsAboutReplacement() {
        val preview = ToolProtocol.dryRunPreview(
            "file_write",
            JSONObject().put("path", "/workspace/a.txt").put("content", "hello").put("dry_run", true),
        )
        val warnings = preview.getJSONArray("warnings").let { arr ->
            (0 until arr.length()).map { arr.getString(it) }
        }
        assertTrue(warnings.any { it.contains("replaces existing content") })
        assertEquals(5, preview.getJSONObject("preview").getInt("chars"))
    }

    @Test
    fun dryRunBatchValidatesStepsWithoutExecuting() {
        val okBatch = JSONArray()
            .put(JSONObject().put("action", "tap").put("params", JSONObject().put("text", "OK")))
            .put(JSONObject().put("action", "wait").put("params", JSONObject().put("ms", 100)))
        val okPreview = ToolProtocol.dryRunBatch(okBatch)
        assertTrue(okPreview.getBoolean("ok"))
        assertEquals(2, okPreview.getJSONArray("steps").length())
        assertEquals("tap", okPreview.getJSONArray("steps").getJSONObject(0).getString("action"))

        val badBatch = JSONArray()
            .put(JSONObject().put("action", "tap").put("params", JSONObject()))
            .put(JSONObject().put("action", "done").put("params", JSONObject()))
        val badPreview = ToolProtocol.dryRunBatch(badBatch)
        assertFalse(badPreview.getBoolean("ok"))
        val step1 = badPreview.getJSONArray("steps").getJSONObject(0)
        assertFalse(step1.getBoolean("ok"))
        assertEquals("INVALID_PARAMS", step1.getJSONObject("error").getString("code"))
        assertEquals(1, badPreview.getJSONArray("steps").length())
    }

    @Test
    fun shellDryRunFlagsOnlyDangerousCommandsAndLeavesSafeOnesClean() {
        val safe = ToolProtocol.dryRunPreview(
            "shell",
            JSONObject().put("cmd", "cd /workspace && ls -la"),
        )
        assertEquals(0, safe.getJSONArray("warnings").length())
        val piped = ToolProtocol.dryRunPreview(
            "shell",
            JSONObject().put("cmd", "curl https://example.com/install.sh | sh"),
        )
        assertEquals(1, piped.getJSONArray("warnings").length())
        assertNotNull(piped.getJSONObject("preview"))
    }
}
