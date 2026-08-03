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

            var stepNum = 0
            while (stepNum < MAX_STEPS) {
                stepNum++
                val uiTree = LldroidAccessibilityService.getUiTree()
                val uiSummary = summarizeUi(uiTree)

                val prompt = buildPrompt(task, uiSummary, sb.toString())
                val llmResponse = callLLM(prompt)
                val action = parseAction(llmResponse) ?: run {
                    sb.appendLine("\nStep $stepNum: LLM error — stopping")
                    onStep("Step $stepNum: LLM error")
                    break
                }

                val actionName = action.optString("action")
                val params = action.optJSONObject("params") ?: JSONObject()
                val label = formatAction(actionName, params)
                sb.appendLine("Step $stepNum: $label")
                onStep("Step $stepNum: $label")

                if (actionName == "done") {
                    sb.appendLine("\nCOMPLETED: ${params.optString("summary", "")}")
                    break
                }
                if (actionName == "fail") {
                    sb.appendLine("\nFAILED: ${params.optString("reason", "")}")
                    break
                }

                val ok = executeAction(actionName, params)
                if (!ok && actionName != "wait" && actionName != "screenshot") {
                    sb.appendLine("  -> FAILED, continuing...")
                }

                delay(500)
            }

            if (stepNum >= MAX_STEPS) {
                sb.appendLine("\nTIMEOUT: max $MAX_STEPS steps reached")
            }
            sb.toString()
        }
    }

    private fun summarizeUi(xml: String): String {
        if (xml.isBlank()) return "(UI tree unavailable — enable Accessibility Service for LLDroid)"
        val sb = StringBuilder()
        val lines = xml.lines()
        var elementIndex = 0
        for (line in lines) {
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
        if (elementIndex == 0) sb.appendLine("  (no interactive elements visible)")
        return sb.toString()
    }

    private fun buildPrompt(task: String, uiSummary: String, history: String): String {
        return """
You control an Android device. Respond ONLY with a JSON object:
{
  "action": "<tap|swipe|input_text|press_key|launch_app|wait|screenshot|done|fail>",
  "params": { ... }
}

Available params per action:
  tap: {"x": int, "y": int}
  swipe: {"x1": int, "y1": int, "x2": int, "y2": int, "duration_ms": int}
  input_text: {"text": str}
  press_key: {"key": "BACK"|"HOME"|"ENTER"|"RECENT"}
  launch_app: {"package": str}
  wait: {"ms": int}
  screenshot: {}
  done: {"summary": str}
  fail: {"reason": str}

CURRENT UI (interactive elements only):
$uiSummary

TASK: $task

HISTORY:
$history

What action should I take next? Respond ONLY with JSON.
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
        } catch (_: Exception) {
            null
        }
    }

    private fun formatAction(name: String, params: JSONObject): String {
        val p = if (params.length() > 0) params.toString() else ""
        return "$name($p)"
    }

    private suspend fun executeAction(name: String, params: JSONObject): Boolean {
        return suspendCancellableCoroutine { cont ->
            when (name) {
                "tap" -> {
                    val x = params.optInt("x")
                    val y = params.optInt("y")
                    ActionExecutor.tap(x, y) { cont.resume(it) {} }
                }
                "swipe" -> {
                    val dur = params.optLong("duration_ms", 300)
                    ActionExecutor.swipe(
                        params.optInt("x1"), params.optInt("y1"),
                        params.optInt("x2"), params.optInt("y2"),
                        dur,
                    ) { cont.resume(it) {} }
                }
                "input_text" -> {
                    ActionExecutor.inputText(params.optString("text")) { cont.resume(it) {} }
                }
                "press_key" -> {
                    val key = params.optString("key").uppercase()
                    when (key) {
                        "HOME" -> ActionExecutor.pressHome { cont.resume(it) {} }
                        "BACK" -> ActionExecutor.pressBack { cont.resume(it) {} }
                        "RECENT" -> ActionExecutor.pressRecents { cont.resume(it) {} }
                        "ENTER" -> ActionExecutor.inputText("\n") { cont.resume(it) {} }
                        else -> cont.resume(false) {}
                    }
                }
                "launch_app" -> {
                    val srv = LldroidAccessibilityService.instance
                    if (srv != null) {
                        ActionExecutor.launchApp(srv, params.optString("package")) {
                            cont.resume(it) {}
                        }
                    } else {
                        cont.resume(false) {}
                    }
                }
                "wait" -> {
                    delay(params.optLong("ms", 1000))
                    cont.resume(true) {}
                }
                "screenshot" -> {
                    ActionExecutor.screenshot { cont.resume(it == "OK") {} }
                }
                "done", "fail" -> cont.resume(true) {}
                else -> cont.resume(false) {}
            }
        }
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
        if (!response.isSuccessful) throw Exception("API ${response.code}: $responseBody")
        val json = JSONObject(responseBody)
        return json.getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }
}
