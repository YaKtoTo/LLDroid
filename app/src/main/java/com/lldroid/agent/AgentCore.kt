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
    private const val MAX_STEPS = 15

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

    private suspend fun runLoop(task: String, sb: StringBuilder, onStep: (String) -> Unit) {
        var prevUi = ""
        var consecutiveFails = 0

        for (stepNum in 1..MAX_STEPS) {
            val uiXml = LldroidAccessibilityService.getUiTree()
            val uiSummary = summarizeUi(uiXml)
            val stateChange = detectChange(prevUi, uiXml)

            val context = buildPrompt(task, uiSummary, sb.toString(), stateChange)
            val llmResponse = callLLM(context)
            val action = parseAction(llmResponse)

            if (action == null) {
                sb.appendLine("\nStep $stepNum: LLM parse error")
                onStep("Step $stepNum: parse error")
                consecutiveFails++
                if (consecutiveFails >= 3) { sb.appendLine("Too many errors, stopping"); return }
                continue
            }

            val actionName = action.optString("action")
            val params = action.optJSONObject("params") ?: JSONObject()
            val label = formatAction(actionName, params)
            onStep("Step $stepNum: $label")

            if (actionName == "done") {
                sb.appendLine("\nStep $stepNum: $label")
                sb.appendLine("COMPLETED: ${params.optString("summary", "")}")
                return
            }
            if (actionName == "fail") {
                sb.appendLine("\nStep $stepNum: $label")
                sb.appendLine("FAILED: ${params.optString("reason", "")}")
                return
            }
            if (actionName == "wait") {
                sb.appendLine("Step $stepNum: $label")
                delay(params.optLong("ms", 1000))
                continue
            }

            val ok = runAction(actionName, params)
            val newUiXml = LldroidAccessibilityService.getUiTree()
            val newSummary = summarizeUi(newUiXml)
            val changeNote = detectChange(uiXml, newUiXml)

            val status = if (ok) "OK" else "FAIL"
            sb.appendLine("Step $stepNum: $label -> $status")
            if (changeNote.isNotEmpty()) sb.appendLine("  Screen: $changeNote")

            if (ok) {
                consecutiveFails = 0
            } else {
                consecutiveFails++
                sb.appendLine("  Action failed — try alternative approach")
                if (consecutiveFails >= 3) {
                    sb.appendLine("Too many consecutive failures, stopping")
                    return
                }
            }

            prevUi = newUiXml
            delay(800)
        }
        sb.appendLine("\nTIMEOUT: max $MAX_STEPS steps reached")
    }

    private fun summarizeUi(xml: String): String {
        if (xml.isBlank()) return "(UI tree unavailable — enable Accessibility Service)"
        val sb = StringBuilder()
        val packageName = Regex("""package="([^"]*)"""").find(xml)?.groupValues?.get(1) ?: ""
        if (packageName.isNotEmpty()) sb.appendLine("App: $packageName")

        var elementIndex = 0
        val lines = xml.lines()
        var depth = 0
        for (line in lines) {
            if (line.contains("/>")) depth--
            if (line.contains("<node") && !line.contains("/>")) depth++
            val clickable = line.contains("clickable=\"true\"")
            val textMatch = Regex("""text="([^"]*)"""").find(line)
            val text = textMatch?.groupValues?.getOrNull(1) ?: ""
            val contentDesc = Regex("""content-desc="([^"]*)"""").find(line)
                ?.groupValues?.getOrNull(1) ?: ""
            val resourceId = Regex("""resource-id="([^"]*)"""").find(line)
                ?.groupValues?.getOrNull(1) ?: ""
            val className = Regex("""class="[^.]*\.(\w+)"""").find(line)
                ?.groupValues?.getOrNull(1) ?: ""
            val boundsMatch = Regex("""bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"""").find(line)
            val cx = boundsMatch?.let {
                (it.groupValues[1].toInt() + it.groupValues[3].toInt()) / 2
            } ?: 0
            val cy = boundsMatch?.let {
                (it.groupValues[2].toInt() + it.groupValues[4].toInt()) / 2
            } ?: 0

            val label = text.ifBlank { contentDesc.ifBlank { className } }
            if (clickable || label.isNotBlank()) {
                val indent = "  ".repeat(depth.coerceAtMost(4))
                val rid = resourceId.takeLast(30).let { if (it.isNotEmpty()) " #$it" else "" }
                val type = if (clickable) "CLICK" else "TEXT"
                sb.appendLine("$indent[$elementIndex] $type \"$label\"$rid @ ($cx,$cy)")
                elementIndex++
            }
        }
        if (elementIndex == 0) sb.appendLine("  (no interactive elements visible)")
        return sb.toString()
    }

    private fun detectChange(before: String, after: String): String {
        if (before.isBlank() || after.isBlank()) return ""
        val pkgBefore = Regex("""package="([^"]*)"""").find(before)?.groupValues?.get(1) ?: ""
        val pkgAfter = Regex("""package="([^"]*)"""").find(after)?.groupValues?.get(1) ?: ""
        if (pkgBefore != pkgAfter) return "app changed: $pkgBefore -> $pkgAfter"
        val cntBefore = Regex("text=\"").findAll(before).count()
        val cntAfter = Regex("text=\"").findAll(after).count()
        if (cntBefore != cntAfter) return "elements changed: $cntBefore -> $cntAfter text"
        return if (before == after) "no visible change (action may have failed)" else "screen updated"
    }

    private fun buildPrompt(
        task: String, uiSummary: String, history: String, stateChange: String,
    ): String {
        val stateNote = if (stateChange.isNotEmpty()) "\nSCREEN CHANGE: $stateChange" else ""
        return """
You control a Xiaomi Android phone (1220x2712). Use AccessibilityService to interact.
Respond ONLY with a JSON object:
{"action": "...", "params": {...}}

AVAILABLE ACTIONS:
  tap — tap element by its [N] coordinates: {"x": int, "y": int}
  swipe — scroll: {"x1":int,"y1":int,"x2":int,"y2":int,"duration_ms":300}
  input_text — type into focused field: {"text": str}
  press_key — system key: {"key": "HOME"|"BACK"}
  launch_app — open app: {"package": str}
  wait — pause: {"ms": int}
  done — task complete: {"summary": str}
  fail — cannot complete: {"reason": str}

EXAMPLES:
  "Open Chrome": launch_app(com.android.chrome) -> done("opened")
  "Go home": press_key(HOME) -> done("at home screen")
  "Search Play Store for Spotify":
    launch_app(com.android.vending) -> wait(2000) ->
    tap(N of search bar) -> wait(500) -> input_text("Spotify") -> done("searched")
  "Scroll down": swipe(x1, 1500, x2, 500)

RULES:
- Use EXACT coordinates from CURRENT UI (the [N] elements with @ coordinates)
- To open app: launch_app, then if not found — press HOME first
- To search: tap search box FIRST, wait, then input_text
- If action fails: try different coordinates or approach
- If 2 taps fail: the element may have moved, get fresh UI next step
- Only use done() when confident task is complete

CURRENT UI:$stateNote
$uiSummary

TASK: $task

HISTORY:
$history

Next action JSON:
""".trimIndent()
    }

    private fun parseAction(jsonText: String): JSONObject? {
        val text = jsonText.trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try { JSONObject(text.substring(start, end + 1)) } catch (_: Exception) { null }
    }

    private fun formatAction(name: String, params: JSONObject): String = when (name) {
        "launch_app" -> "launch_app(${params.optString("package")})"
        "input_text" -> "input_text(\"${params.optString("text")}\")"
        "press_key" -> "press_key(${params.optString("key")})"
        "tap" -> "tap(${params.optInt("x")}, ${params.optInt("y")})"
        "swipe" -> {
            val x1 = params.optInt("x1"); val y1 = params.optInt("y1")
            val x2 = params.optInt("x2"); val y2 = params.optInt("y2")
            "swipe($x1,$y1->$x2,$y2)"
        }
        "wait" -> "wait(${params.optLong("ms")}ms)"
        "done" -> "done(${params.optString("summary")})"
        "fail" -> "fail(${params.optString("reason")})"
        else -> "$name()"
    }

    private fun runAction(name: String, params: JSONObject): Boolean = when (name) {
        "tap" -> runBlockingExec { ActionExecutor.tap(params.optInt("x"), params.optInt("y"), it) }
        "swipe" -> runBlockingExec {
            ActionExecutor.swipe(
                params.optInt("x1"), params.optInt("y1"),
                params.optInt("x2"), params.optInt("y2"),
                params.optLong("duration_ms", 300), it,
            )
        }
        "input_text" -> runBlockingExec { ActionExecutor.inputText(params.optString("text"), it) }
        "press_key" -> runBlockingExec {
            when (params.optString("key").uppercase()) {
                "HOME" -> ActionExecutor.pressHome(it)
                "BACK" -> ActionExecutor.pressBack(it)
                "RECENT" -> ActionExecutor.pressRecents(it)
                else -> it(false)
            }
        }
        "launch_app" -> {
            val pkg = params.optString("package")
            if (pkg.isEmpty()) return false
            val srv = LldroidAccessibilityService.instance ?: return false
            runBlockingExec { ActionExecutor.launchApp(srv, pkg, it) }
        }
        "screenshot" -> runBlockingExecStr { ActionExecutor.screenshot(it) } == "OK"
        "done", "fail" -> true
        else -> false
    }

    private inline fun runBlockingExec(crossinline block: ((Boolean) -> Unit) -> Unit): Boolean {
        var result = false
        var done = false
        val lock = Object()
        block { r -> synchronized(lock) { result = r; done = true; lock.notify() } }
        synchronized(lock) { if (!done) lock.wait(3000) }
        return result
    }

    private inline fun runBlockingExecStr(crossinline block: ((String) -> Unit) -> Unit): String {
        var result = ""
        var done = false
        val lock = Object()
        block { r -> synchronized(lock) { result = r; done = true; lock.notify() } }
        synchronized(lock) { if (!done) lock.wait(3000) }
        return result
    }

    private suspend fun callLLM(prompt: String): String {
        val body = JSONObject().apply {
            put("model", MODEL)
            put("messages", JSONArray().apply {
                put(JSONObject().apply { put("role", "user"); put("content", prompt) })
            })
            put("max_tokens", 1024)
        }.toString().toRequestBody(jsonMediaType)

        val request = Request.Builder().url(API_URL)
            .addHeader("Authorization", "Bearer $API_KEY")
            .addHeader("Content-Type", "application/json").post(body).build()
        val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
        val bodyStr = response.body?.string() ?: throw Exception("Empty response")
        if (!response.isSuccessful) throw Exception("API ${response.code}")
        return JSONObject(bodyStr).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }
}
