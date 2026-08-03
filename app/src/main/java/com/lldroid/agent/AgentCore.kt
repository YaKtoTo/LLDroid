package com.lldroid.agent

import android.util.Log
import kotlinx.coroutines.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

object AgentCore {
    private const val API_KEY = "sk-a2c96bdc22f2459aa953232a0439b628"
    private const val API_URL = "https://api.deepseek.com/chat/completions"
    private const val MODEL = "deepseek-chat"
    private const val MAX_RETRIES = 3

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun execute(task: String, onStep: (String) -> Unit): String {
        Log.d("LLDroid", "TASK: $task")
        return withContext(Dispatchers.IO) {
            val sb = StringBuilder()
            sb.appendLine("Task: $task")
            runPlannerLoop(task, sb, onStep)
            sb.toString()
        }
    }

    private suspend fun runPlannerLoop(
        task: String, sb: StringBuilder, onStep: (String) -> Unit,
    ) {
        var prevScreen = ""
        var stuckCount = 0
        var planAttempt = 0

        while (planAttempt < 5) {
            planAttempt++

            val uiXml = LldroidAccessibilityService.getUiTree()
            val currentApp = extractPackage(uiXml)
            val plan = callPlanner(task, currentApp)
            val steps = parsePlan(plan)

            if (steps.isEmpty()) {
                sb.appendLine("Planner failed to create plan")
                onStep("Plan failed")
                return
            }

            sb.appendLine("Plan (attempt $planAttempt):")
            steps.forEachIndexed { i, s -> sb.appendLine("  ${i + 1}. $s") }
            Log.d("LLDroid", "PLAN: ${steps.joinToString(" | ")}")
            onStep("Plan: ${steps.size} steps")

            var allDone = true
            for ((idx, stepGoal) in steps.withIndex()) {
                val stepNum = idx + 1
                sb.appendLine("\n--- Step $stepNum: $stepGoal ---")
                onStep("Step $stepNum: $stepGoal")
                Log.d("LLDroid", "STEP: $stepGoal ($currentApp)")

                val stepResult = runExecutorStep(stepGoal, task, sb)
                if (stepResult == "retry") {
                    sb.appendLine("  STUCK — resetting")
                    onStep("  Stuck, retrying...")
                    allDone = false
                    break
                }
            }

            if (allDone) {
                sb.appendLine("\nCOMPLETED")
                return
            }

            val newUiXml = LldroidAccessibilityService.getUiTree()
            val screenChanged = extractPackage(newUiXml) != extractPackage(prevScreen) ||
                    newUiXml.length != prevScreen.length
            if (!screenChanged) {
                stuckCount++
                if (stuckCount >= 3) {
                    Log.d("LLDroid", "ERROR: Hard stuck after 3 attempts — forcing HOME")
                    sb.appendLine("\nHard stuck — forcing recovery")
                    onStep("Forcing recovery...")
                    ActionExecutor.pressHome { }
                    delay(1000L)
                    stuckCount = 0
                }
            } else {
                stuckCount = 0
            }
            prevScreen = newUiXml
        }
        sb.appendLine("\nGave up after 5 plan attempts")
    }

    private suspend fun callPlanner(task: String, currentApp: String): String {
        val prompt = """
You are a planner for an Android automation agent. Create a SHORT plan.
Task: $task
Current app: ${currentApp.ifBlank { "unknown" }}

Rules:
- If not in the right app, first step MUST be press_home or open_app:pkg
- Break task into concrete, executable steps
- Each step must be ONE of: press_home, press_back, open_app:pkg, 
  search:query, type:text, tap_element:description, scroll_down, scroll_up
- Max 6 steps
- Be specific: "search:Spotify" not "search_for_app"

Respond ONLY with JSON:
{"plan": ["step1", "step2", ...]}
""".trimIndent()
        return callLLM(prompt, 512)
    }

    private fun parsePlan(response: String): List<String> {
        val start = response.indexOf('{')
        val end = response.lastIndexOf('}')
        if (start < 0 || end <= start) return emptyList()
        return try {
            val json = JSONObject(response.substring(start, end + 1))
            val arr = json.optJSONArray("plan") ?: return emptyList()
            (0 until arr.length()).map { arr.getString(it) }
        } catch (_: Exception) { emptyList() }
    }

    private suspend fun runExecutorStep(
        stepGoal: String, task: String, sb: StringBuilder,
    ): String {
        var lastAction = ""
        var lastParams = ""
        var repeatCount = 0
        var prevScreen = LldroidAccessibilityService.getUiTree()

        for (attempt in 1..MAX_RETRIES) {
            val uiXml = LldroidAccessibilityService.getUiTree()
            val currentApp = extractPackage(uiXml)
            val uiSummary = summarizeUi(uiXml)

            val stuckNote: String = when {
                repeatCount >= 2 ->
                    "STUCK: Action repeated $repeatCount times with no effect. Try BACK or HOME to reset."

                uiXml == prevScreen && attempt > 1 ->
                    "STUCK: Screen unchanged. Try different action."

                else -> ""
            }

            if (stuckNote.isNotEmpty()) {
                Log.d("LLDroid", "STUCK: $stuckNote")
            }

            Log.d("LLDroid", "UI: ${uiSummary.take(300)}")
            Log.d("LLDroid", "XML: ${uiXml.take(500)}")

            val actionJson = callExecutor(stepGoal, task, currentApp, uiSummary, stuckNote)
            Log.d("LLDroid", "LLM: ${actionJson.take(200)}")
            val action = parseAction(actionJson)

            if (action == null) {
                sb.appendLine("  Attempt $attempt: parse error")
                continue
            }

            val actionName = action.optString("action")
            val params = action.optJSONObject("params") ?: JSONObject()
            val paramsStr = params.toString()

            if (actionName == lastAction && paramsStr == lastParams) {
                repeatCount++
            } else {
                repeatCount = 0
            }
            lastAction = actionName
            lastParams = paramsStr

            if (actionName == "done_step") {
                sb.appendLine("  -> ${params.optString("summary", "OK")}")
                return "ok"
            }
            if (actionName == "fail_step") {
                sb.appendLine("  -> FAIL: ${params.optString("reason")}")
                return "ok"
            }
            if (actionName == "wait") {
                sb.appendLine("  wait(${params.optLong("ms")}ms)")
                delay(params.optLong("ms", 1000))
                continue
            }
            if (actionName == "stuck_retry") {
                return "retry"
            }

            val ok = executeAction(actionName, params)
            val waitMs = when (actionName) {
                "launch_app" -> 2500L
                "press_key" -> 800L
                "tap" -> 500L
                else -> 300L
            }
            delay(waitMs)

            val newScreen = LldroidAccessibilityService.getUiTree()
            val newPkg = extractPackage(newScreen)
            val oldPkg = extractPackage(prevScreen)
            val changed = newPkg != oldPkg ||
                    newScreen.length != prevScreen.length
            Log.d("LLDroid", "PKG: $oldPkg -> $newPkg $prevScreen.length->${newScreen.length}")
            prevScreen = newScreen

            val status = if (ok) "OK" else "FAIL"
            Log.d("LLDroid", "ACTION: $actionName -> $ok; RESULT: $status changed=$changed")

            sb.appendLine(
                "  Attempt $attempt: ${formatAction(actionName, params)} -> $status" +
                        if (changed) " (screen changed)" else ""
            )

            if (!ok && !changed && attempt >= 2) {
                Log.d("LLDroid", "STUCK: auto-correcting — press BACK")
                sb.appendLine("  Auto-correcting: pressing BACK...")
                ActionExecutor.pressBack { }
                delay(500L)
            }

            if (ok && changed) return "ok"
        }
        return "ok"
    }

    private suspend fun callExecutor(
        stepGoal: String, task: String, currentApp: String,
        uiSummary: String, stuckNote: String,
    ): String {
        val prompt = """
You execute ONE step on Android. Current task: "$task".
Goal for this step: $stepGoal
App: ${currentApp.ifBlank { "unknown" }}

ACTIONS:
  tap — {"action":"tap","params":{"x":int,"y":int}}
  swipe — {"action":"swipe","params":{"x1":int,"y1":int,"x2":int,"y2":int,"duration_ms":300}}
  input_text — {"action":"input_text","params":{"text":str}}
  press_key — {"action":"press_key","params":{"key":"HOME"|"BACK"}}
  launch_app — {"action":"launch_app","params":{"package":str}}
  wait — {"action":"wait","params":{"ms":int}}
  done_step — {"action":"done_step","params":{"summary":str}}
  fail_step — {"action":"fail_step","params":{"reason":str}}

CRITICAL RULES:
- If stepGoal starts with "press_home", use press_key HOME
- If stepGoal starts with "press_back", use press_key BACK  
- If stepGoal starts with "open_app:", extract package after colon, use launch_app
- If stepGoal starts with "search:", tap search field FIRST, wait(500), then input_text
- If stepGoal starts with "type:", just use input_text
- Use EXACT coordinates from CURRENT UI below
- If STUCK WARNING appears, try press_key BACK first, then different coordinates
- If step cannot be completed, use fail_step
- When step is done, use done_step

$stuckNote
CURRENT UI:
$uiSummary

Respond ONLY with JSON.
""".trimIndent()
        return callLLM(prompt, 1024)
    }

    private fun summarizeUi(xml: String): String {
        if (xml.isBlank()) return "(UI tree unavailable)"
        val sb = StringBuilder()
        var idx = 0
        var depth = 0
        for (line in xml.lines()) {
            if (line.contains("<node") && !line.contains("/>")) depth++
            val clickable = line.contains("clickable=\"true\"")
            val isClickable = line.contains(" clickable=\"true\"")
            val text = Regex("""text="([^"]*?)"""").find(line)?.groupValues?.getOrNull(1) ?: ""
            val desc = Regex("""content-desc="([^"]*?)"""").find(line)?.groupValues?.getOrNull(1) ?: ""
            val cls = Regex("""class="[^"]*\.(\w+)"""").find(line)?.groupValues?.getOrNull(1) ?: ""
            val bm = Regex("""bounds="\[(\d+),(\d+)]\[(\d+),(\d+)]"""").find(line)
            val cx = bm?.let { (it.groupValues[1].toInt() + it.groupValues[3].toInt()) / 2 } ?: 0
            val cy = bm?.let { (it.groupValues[2].toInt() + it.groupValues[4].toInt()) / 2 } ?: 0
            val label = text.ifBlank { desc.ifBlank { cls } }
            val editable = line.contains("editable=\"true\"") || line.contains("focusable=\"true\"")
            if (isClickable || editable || text.isNotEmpty() || desc.isNotEmpty()) {
                val indent = "  ".repeat(depth.coerceAtMost(4))
                val type = when {
                    editable -> "INPUT"
                    isClickable -> "BTN"
                    text.isNotEmpty() -> "TXT"
                    desc.isNotEmpty() -> "DESC"
                    else -> "NODE"
                }
                sb.appendLine("$indent[$idx] $type \"$label\" @ ($cx,$cy)")
                idx++
            }
            if (line.contains("/>")) depth--
            if (idx >= 30) { sb.appendLine("  ... (truncated)"); break }
        }
        if (idx == 0) sb.appendLine("  (no elements found — raw: ${xml.take(200)})")
        return sb.toString()
    }
            if (line.contains("/>")) depth--
        }
        if (idx == 0) sb.appendLine("  (no interactive elements)")
        return sb.toString()
    }

    private fun extractPackage(xml: String): String {
        return Regex("""package="([^"]*)"""").find(xml)?.groupValues?.get(1) ?: ""
    }

    private fun parseAction(jsonText: String): JSONObject? {
        val text = jsonText.trim()
        val start = text.indexOf('{')
        val end = text.lastIndexOf('}')
        if (start !in 0 until end) return null
        return try { JSONObject(text.substring(start, end + 1)) } catch (_: Exception) { null }
    }

    private fun formatAction(name: String, params: JSONObject): String = when (name) {
        "launch_app" -> "launch_app(${params.optString("package")})"
        "input_text" -> "input_text(\"${params.optString("text")}\")"
        "press_key" -> "press_key(${params.optString("key")})"
        "tap" -> "tap(${params.optInt("x")}, ${params.optInt("y")})"
        "swipe" -> "swipe(${params.optInt("x1")},${params.optInt("y1")}->" +
                "${params.optInt("x2")},${params.optInt("y2")})"
        "wait" -> "wait(${params.optLong("ms")}ms)"
        else -> "$name()"
    }

    private fun executeAction(name: String, params: JSONObject): Boolean {
        return when (name) {
            "tap" -> exec { ActionExecutor.tap(params.optInt("x"), params.optInt("y"), it) }
            "swipe" -> exec {
                ActionExecutor.swipe(
                    params.optInt("x1"), params.optInt("y1"),
                    params.optInt("x2"), params.optInt("y2"),
                    params.optLong("duration_ms", 300), it,
                )
            }
            "input_text" -> exec { ActionExecutor.inputText(params.optString("text"), it) }
            "press_key" -> exec {
                when (params.optString("key").uppercase()) {
                    "HOME" -> ActionExecutor.pressHome(it)
                    "BACK" -> ActionExecutor.pressBack(it)
                    else -> it(false)
                }
            }
            "launch_app" -> {
                val pkg = params.optString("package")
                if (pkg.isEmpty()) return false
                val srv = LldroidAccessibilityService.instance ?: return false
                exec { ActionExecutor.launchApp(srv, pkg, it) }
            }
            else -> false
        }
    }

    private fun exec(block: ((Boolean) -> Unit) -> Unit): Boolean {
        var result = false
        val latch = CountDownLatch(1)
        block { r -> result = r; latch.countDown() }
        latch.await(3, TimeUnit.SECONDS)
        return result
    }

    private suspend fun callLLM(prompt: String, maxTokens: Int): String {
        val body = JSONObject().apply {
            put("model", MODEL)
            put("messages", JSONArray().apply {
                put(JSONObject().apply { put("role", "user"); put("content", prompt) })
            })
            put("max_tokens", maxTokens)
        }.toString().toRequestBody(jsonMediaType)

        val request = Request.Builder().url(API_URL)
            .addHeader("Authorization", "Bearer $API_KEY")
            .addHeader("Content-Type", "application/json").post(body).build()
        val response = withContext(Dispatchers.IO) { client.newCall(request).execute() }
        val bodyStr = response.body?.string() ?: throw Exception("Empty")
        if (!response.isSuccessful) throw Exception("API ${response.code}")
        return JSONObject(bodyStr).getJSONArray("choices").getJSONObject(0)
            .getJSONObject("message").getString("content")
    }
}
