package com.lldroid.agent

import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

object AgentCore {
    private const val API_KEY = "sk-a2c96bdc22f2459aa953232a0439b628"
    private const val API_URL = "https://api.deepseek.com/chat/completions"
    private const val MODEL = "deepseek-chat"
    private const val MAX_STEPS = 10

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun execute(task: String, onStep: (String) -> Unit): String {
        return withContext(Dispatchers.IO) {
            val sb = StringBuilder()
            sb.appendLine("Task: $task")
            runLoop(task, sb, onStep)
            sb.toString()
        }
    }

    private suspend fun runLoop(
        task: String, sb: StringBuilder, onStep: (String) -> Unit,
    ) {
        for (stepNum in 1..MAX_STEPS) {
            val uiTree = LldroidAccessibilityService.getUiTree()
            val uiSummary = summarizeUi(uiTree)

            val prompt = buildPrompt(task, uiSummary, sb.toString())
            val llmResponse = callLLM(prompt)
            val action = parseAction(llmResponse)
            if (action == null) {
                sb.appendLine("\nStep $stepNum: LLM error — stopping")
                onStep("Step $stepNum: LLM error")
                return
            }

            val actionName = action.optString("action")
            val params = action.optJSONObject("params") ?: JSONObject()
            val label = formatAction(actionName, params)
            sb.appendLine("Step $stepNum: $label")
            onStep("Step $stepNum: $label")

            if (actionName == "done") {
                sb.appendLine("\nCOMPLETED: ${params.optString("summary", "")}")
                return
            }
            if (actionName == "fail") {
                sb.appendLine("\nFAILED: ${params.optString("reason", "")}")
                return
            }

            if (actionName == "wait") {
                delay(params.optLong("ms", 1000))
                continue
            }

            val ok = runAction(actionName, params)
            if (!ok && actionName != "screenshot") {
                sb.appendLine("  -> FAILED, continuing...")
            }
            delay(500)
        }
        sb.appendLine("\nTIMEOUT: max $MAX_STEPS steps reached")
    }

    private fun summarizeUi(xml: String): String {
        if (xml.isBlank()) return "(UI tree unavailable)"
        val sb = StringBuilder()
        var elementIndex = 0
        for (line in xml.lines()) {
            val clickable = line.contains("clickable=\"true\"")
            val textMatch = Regex("""text="([^"]*)"""").find(line)
            val text = textMatch?.groupValues?.getOrNull(1) ?: ""
            val resourceMatch = Regex("""resource-id="([^"]*)"""").find(line)
            val resourceId = resourceMatch?.groupValues?.getOrNull(1) ?: ""
            val boundsMatch = Regex("""bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"""").find(line)
            val cx = if (boundsMatch != null) {
                (boundsMatch.groupValues[1].toInt() + boundsMatch.groupValues[3].toInt()) / 2
            } else 0
            val cy = if (boundsMatch != null) {
                (boundsMatch.groupValues[2].toInt() + boundsMatch.groupValues[4].toInt()) / 2
            } else 0

            if (clickable || text.isNotBlank()) {
                val label = if (text.isNotBlank()) "\"$text\"" else "[clickable]"
                val rid = if (resourceId.isNotBlank()) " #$resourceId" else ""
                sb.appendLine("  [$elementIndex] $label$rid @ ($cx,$cy)")
                elementIndex++
            }
        }
        if (elementIndex == 0) sb.appendLine("  (no interactive elements)")
        return sb.toString()
    }

    private fun buildPrompt(task: String, uiSummary: String, history: String): String {
        return """
You control an Android device (Xiaomi, 1220x2712, Play Store = com.android.vending).
Use these actions via AccessibilityService. Respond ONLY with a JSON object:
{
  "action": "<tap|swipe|input_text|press_key|launch_app|wait|screenshot|done|fail>",
  "params": { ... }
}

Params:
  tap: {"x": int, "y": int} — tap at coordinates from CURRENT UI list
  swipe: {"x1": int, "y1": int, "x2": int, "y2": int, "duration_ms": int}
  input_text: {"text": str} — type into already-focused field
  press_key: {"key": "BACK"|"HOME"}
  launch_app: {"package": str}
  wait: {"ms": int}
  done: {"summary": str}
  fail: {"reason": str}

IMPORTANT:
- Use element coordinates from CURRENT UI below
- To open an app: use launch_app with its package name
- To search in Play Store: launch_app("com.android.vending"), wait(2000), tap on search bar (find its coords in CURRENT UI), wait(500), input_text("query")
- If you don't see the app icon: press HOME to go home, then find it
- If an action fails, try a different approach

CURRENT UI:
$uiSummary

TASK: $task

HISTORY:
$history

Respond ONLY with JSON.
""".trimIndent()
    }

    private fun parseAction(jsonText: String): JSONObject? {
        return try {
            val text = jsonText.trim()
            val start = text.indexOf('{')
            val end = text.lastIndexOf('}')
            if (start >= 0 && end > start) {
                JSONObject(text.substring(start, end + 1))
            } else null
        } catch (_: Exception) { null }
    }

    private fun formatAction(name: String, params: JSONObject): String {
        val pkg = params.optString("package", "")
        val text = params.optString("text", "")
        val key = params.optString("key", "")
        val x = params.optInt("x", -1)
        val y = params.optInt("y", -1)
        return when (name) {
            "launch_app" -> "launch_app($pkg)"
            "input_text" -> "input_text(\"$text\")"
            "press_key" -> "press_key($key)"
            "tap" -> "tap($x, $y)"
            "swipe" -> {
                val x1 = params.optInt("x1"); val y1 = params.optInt("y1")
                val x2 = params.optInt("x2"); val y2 = params.optInt("y2")
                "swipe($x1,$y1 -> $x2,$y2)"
            }
            "wait" -> "wait(${params.optLong("ms")}ms)"
            "done" -> "done(${params.optString("summary")})"
            "fail" -> "fail(${params.optString("reason")})"
            else -> "$name(${params})"
        }
    }

    private fun runAction(name: String, params: JSONObject): Boolean {
        return when (name) {
            "tap" -> {
                val x = params.optInt("x")
                val y = params.optInt("y")
                runBlockingExec { ActionExecutor.tap(x, y, it) }
            }
            "swipe" -> {
                val dur = params.optLong("duration_ms", 300)
                runBlockingExec {
                    ActionExecutor.swipe(
                        params.optInt("x1"), params.optInt("y1"),
                        params.optInt("x2"), params.optInt("y2"), dur, it,
                    )
                }
            }
            "input_text" -> {
                runBlockingExec { ActionExecutor.inputText(params.optString("text"), it) }
            }
            "press_key" -> {
                val key = params.optString("key").uppercase()
                runBlockingExec {
                    when (key) {
                        "HOME" -> ActionExecutor.pressHome(it)
                        "BACK" -> ActionExecutor.pressBack(it)
                        "RECENT" -> ActionExecutor.pressRecents(it)
                        "ENTER" -> ActionExecutor.inputText("\n", it)
                        else -> it(false)
                    }
                }
            }
            "launch_app" -> {
                val pkg = params.optString("package")
                val srv = LldroidAccessibilityService.instance
                if (srv == null || pkg.isEmpty()) return false
                runBlockingExec { ActionExecutor.launchApp(srv, pkg, it) }
            }
            "screenshot" -> {
                runBlockingExecStr { ActionExecutor.screenshot(it) } == "OK"
            }
            "done", "fail" -> true
            else -> false
        }
    }

    private inline fun runBlockingExec(crossinline block: ((Boolean) -> Unit) -> Unit): Boolean {
        var result = false
        var done = false
        val lock = Object()
        block { r ->
            synchronized(lock) {
                result = r
                done = true
                lock.notify()
            }
        }
        synchronized(lock) {
            if (!done) lock.wait(3000)
        }
        return result
    }

    private inline fun runBlockingExecStr(crossinline block: ((String) -> Unit) -> Unit): String {
        var result = ""
        var done = false
        val lock = Object()
        block { r ->
            synchronized(lock) {
                result = r
                done = true
                lock.notify()
            }
        }
        synchronized(lock) {
            if (!done) lock.wait(3000)
        }
        return result
    }

    private suspend fun callLLM(prompt: String): String {
        val messages = JSONObject().apply {
            put("model", MODEL)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", prompt)
                })
            })
            put("max_tokens", 1024)
        }

        val body = messages.toString().toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url(API_URL)
            .addHeader("Authorization", "Bearer $API_KEY")
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()

        val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
        val responseBody = response.body?.string() ?: throw Exception("Empty response")
        if (!response.isSuccessful) throw Exception("API ${response.code}")
        val json = JSONObject(responseBody)
        return json.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }
}
