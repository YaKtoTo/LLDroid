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
    private const val API_KEY = ""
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
You control an Android device. Respond ONLY with a JSON object:
{
  "action": "<tap|swipe|input_text|press_key|launch_app|wait|screenshot|done|fail>",
  "params": { ... }
}

Params per action:
  tap: {"x": int, "y": int}
  swipe: {"x1": int, "y1": int, "x2": int, "y2": int, "duration_ms": int}
  input_text: {"text": str}
  press_key: {"key": "BACK"|"HOME"|"ENTER"|"RECENT"}
  launch_app: {"package": str}
  wait: {"ms": int}
  screenshot: {}
  done: {"summary": str}
  fail: {"reason": str}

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
        val p = if (params.length() > 0) params.toString() else ""
        return "$name($p)"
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
                val srv = LldroidAccessibilityService.instance ?: return false
                runBlockingExec { ActionExecutor.launchApp(srv, params.optString("package"), it) }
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
        val lock = Object()
        block { r ->
            synchronized(lock) {
                result = r
                lock.notify()
            }
        }
        synchronized(lock) { lock.wait(5000) }
        return result
    }

    private inline fun runBlockingExecStr(crossinline block: ((String) -> Unit) -> Unit): String {
        var result = ""
        val lock = Object()
        block { r ->
            synchronized(lock) {
                result = r
                lock.notify()
            }
        }
        synchronized(lock) { lock.wait(5000) }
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
