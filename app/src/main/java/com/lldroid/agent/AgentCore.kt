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
    private const val MAX_RETRIES = 5

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    data class ChatTurn(val role: String, val text: String)

    sealed interface AgentEvent {
        data class Plan(val steps: List<String>) : AgentEvent
        data class StepStart(val number: Int, val goal: String) : AgentEvent
        data class Thinking(val text: String) : AgentEvent
        data class Action(val label: String, val ok: Boolean, val changed: Boolean) : AgentEvent
        data class StepDone(val summary: String) : AgentEvent
        data class StepFailed(val reason: String) : AgentEvent
        data object Recovering : AgentEvent
    }

    suspend fun execute(
        task: String, history: List<ChatTurn> = emptyList(), onEvent: (AgentEvent) -> Unit,
    ): String {
        Log.d("LLDroid", "TASK: $task")
        return withContext(Dispatchers.IO) {
            runPlannerLoop(task, history, onEvent)
        }
    }

    private fun historyBlock(history: List<ChatTurn>): String {
        if (history.isEmpty()) return ""
        return history.takeLast(6).joinToString("\n") { turn ->
            val label = if (turn.role == "user") "User" else "Assistant"
            "$label: ${turn.text.take(500)}"
        }.take(1500)
    }

    private suspend fun runPlannerLoop(
        task: String, history: List<ChatTurn>, onEvent: (AgentEvent) -> Unit,
    ): String {
        var prevScreen = ""
        var stuckCount = 0
        var planAttempt = 0

        while (planAttempt < 8) {
            planAttempt++

            val uiXml = LldroidAccessibilityService.getUiTree()
            val currentApp = extractPackage(uiXml)
            val failedStep = if (planAttempt > 1) "PREVIOUS ATTEMPT FAILED. Try a COMPLETELY DIFFERENT approach." else ""
            val plan = callPlanner(task, currentApp, failedStep, historyBlock(history))
            val steps = parsePlan(plan)

            if (steps.isEmpty()) {
                Log.d("LLDroid", "ERROR: planner failed to create plan")
                return "⚠️ Не смог составить план. Попробуйте переформулировать задачу."
            }

            Log.d("LLDroid", "PLAN: ${steps.joinToString(" | ")}")
            onEvent(AgentEvent.Plan(steps))

            var allDone = true
            val outcomes = mutableListOf<String>()
            for ((idx, stepGoal) in steps.withIndex()) {
                val stepNum = idx + 1
                Log.d("LLDroid", "STEP: $stepGoal ($currentApp)")
                onEvent(AgentEvent.StepStart(stepNum, stepGoal))

                val summary = runExecutorStep(stepGoal, task, historyBlock(history), onEvent)
                if (summary == null) {
                    onEvent(AgentEvent.StepFailed(stepGoal))
                    allDone = false
                    break
                }
                outcomes.add("$stepGoal — $summary")
            }

            if (allDone) {
                return buildString {
                    appendLine("✅ Готово: $task")
                    outcomes.forEach { appendLine("• $it") }
                }.trimEnd()
            }

            val newUiXml = LldroidAccessibilityService.getUiTree()
            val screenChanged = extractPackage(newUiXml) != extractPackage(prevScreen) ||
                    newUiXml.length != prevScreen.length
            if (!screenChanged) {
                stuckCount++
                if (stuckCount >= 3) {
                    Log.d("LLDroid", "ERROR: Hard stuck after 3 attempts — forcing HOME")
                    onEvent(AgentEvent.Recovering)
                    ActionExecutor.pressHome { }
                    delay(1000L)
                    stuckCount = 0
                }
            } else {
                stuckCount = 0
            }
            prevScreen = newUiXml
        }
        return "⚠️ Не справился за 8 попыток. Попробуйте разбить задачу на части."
    }

    private suspend fun callPlanner(
        task: String, currentApp: String, hint: String, history: String,
    ): String {
        val hintLine = if (hint.isNotEmpty()) "$hint\n" else ""
        val historyLine = if (history.isNotEmpty()) "Conversation so far:\n$history\n" else ""
        val prompt = """
You are an Android automation agent. Your goal: $task
You are currently in: ${currentApp.ifBlank { "unknown" }}
$hintLine$historyLine
Analyze what needs to happen. Break it into high-level steps.
Use conversation history for context (follow-ups refer to previous results).
If a previous plan failed, try a different strategy (e.g. search instead of launch, scroll instead of tap).

Respond with JSON: {"plan": ["step1", "step2", ...]}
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
        stepGoal: String, task: String, history: String, onEvent: (AgentEvent) -> Unit,
    ): String? {
        var lastAction = ""
        var lastParams = ""
        var repeatCount = 0
        var prevScreen = LldroidAccessibilityService.getUiTree()
        var actionResultCtx = ""

        for (attempt in 1..MAX_RETRIES) {
            val uiXml = LldroidAccessibilityService.getUiTree()
            val currentApp = extractPackage(uiXml)
            val uiSummary = LldroidAccessibilityService.getUiSummary()
            Log.d("LLDroid", "RAW_XML: ${uiXml.replace("\n", "").take(400)}")
            Log.d("LLDroid", "RAW: ${uiXml.replace("\n", " ").take(400)}")

            val stuckNote: String = when {
                repeatCount >= 2 -> "Action repeated $repeatCount times. Try BACK or HOME."
                else -> ""
            }

            if (stuckNote.isNotEmpty()) {
                Log.d("LLDroid", "STUCK: $stuckNote")
            }

            Log.d("LLDroid", "UI: ${uiSummary.take(300)}")

            val actionJson = callExecutor(stepGoal, task, currentApp, uiSummary, stuckNote, actionResultCtx, history)
            Log.d("LLDroid", "LLM: ${actionJson.take(200)}")
            val action = parseAction(actionJson)

            if (action == null) {
                Log.d("LLDroid", "ERROR: parse error on attempt $attempt")
                continue
            }

            val actionName = action.optString("action")
            val params = action.optJSONObject("params") ?: JSONObject()
            val thinking = action.optString("thinking", "")
            if (thinking.isNotEmpty()) {
                Log.d("LLDroid", "THINK: $thinking")
                onEvent(AgentEvent.Thinking(thinking))
            }
            val paramsStr = params.toString()

            if (actionName == lastAction && paramsStr == lastParams) {
                repeatCount++
            } else {
                repeatCount = 0
            }
            lastAction = actionName
            lastParams = paramsStr

            if (actionName == "done_step") {
                val summary = params.optString("summary", "OK").ifBlank { "OK" }
                onEvent(AgentEvent.StepDone(summary))
                return summary
            }
            if (actionName == "fail_step") {
                Log.d("LLDroid", "STEPFAIL: ${params.optString("reason")}")
                return null
            }
            if (actionName == "wait") {
                val ms = params.optLong("ms", 1000)
                onEvent(AgentEvent.Action("Пауза ${ms} мс", true, false))
                delay(ms)
                continue
            }
            if (actionName == "stuck_retry") {
                return null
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
            val changed = extractPackage(newScreen) != extractPackage(prevScreen) ||
                    newScreen.length != prevScreen.length
            prevScreen = newScreen

            actionResultCtx = when {
                ok && changed -> "Previous action $actionName SUCCEEDED (screen changed)."
                ok && !changed -> "Previous action $actionName dispatched ok, but screen detection is degraded (may have worked)."
                !ok && changed -> "Previous action $actionName FAILED but screen changed anyway."
                else -> "Previous action $actionName FAILED, screen unchanged."
            }

            val status = if (ok) "OK" else "FAIL"
            Log.d("LLDroid", "ACTION: $actionName -> $ok; RESULT: $status changed=$changed")
            onEvent(AgentEvent.Action(formatAction(actionName, params), ok, changed))

            if (!ok && !changed && attempt >= 2) {
                Log.d("LLDroid", "STUCK: auto-correcting — press BACK")
                ActionExecutor.pressBack { }
                delay(500L)
            }

            val degraded = LldroidAccessibilityService.isUiTreeDegraded()
            val stepDone = when {
                actionName == "launch_app" -> ok && changed
                degraded -> ok
                else -> ok && changed
            }
            if (stepDone) return "OK"
        }
        return null
    }

    private suspend fun callExecutor(
        stepGoal: String, task: String, currentApp: String,
        uiSummary: String, stuckNote: String, actionResultCtx: String, history: String,
    ): String {
        val ctxLine = if (actionResultCtx.isNotEmpty()) "\n$actionResultCtx" else ""
        val historyLine = if (history.isNotEmpty()) "\nConversation so far:\n$history" else ""
        val prompt = """
You are controlling an Android phone.
Overall task: "$task"
What you need to accomplish now: $stepGoal
Current app: ${currentApp.ifBlank { "unknown"}}$historyLine

The UI elements visible on screen are listed below. Use THEIR exact coordinates.
If there's a search bar, tap it before typing. If there's a button, tap its coordinates.
IMPORTANT: After tapping a search field or text field, use `input_text` to type.$ctxLine

Respond ONLY with:
{"thinking": "describe what you see and your plan",
 "action": "tap|swipe|input_text|press_key|launch_app|press_recents|wait|done_step|fail_step",
 "params": {...}}

Available params per action:
  tap — {"x": int, "y": int}
  swipe — {"x1":int,"y1":int,"x2":int,"y2":int}
  input_text — {"text": str}
  press_key — {"key": "HOME"|"BACK"|"RECENTS"}
  launch_app — {"package": str}  
  press_recents — {}
  wait — {"ms": int}
  done_step — {"summary": str}
  fail_step — {"reason": str}

${if (stuckNote.isNotEmpty()) "NOTE: $stuckNote. Try a DIFFERENT approach." else ""}

UI elements:
$uiSummary""".trimIndent()
        return callLLM(prompt, 2048)
    }

    private fun summarizeUi(xml: String): String {
        if (xml.isBlank()) return "(UI tree unavailable)"
        val sb = StringBuilder()
        val lines = xml.lines()
        var idx = 0
        for (line in lines) {
            val bm = Regex("""bounds="\[(\d+),(\d+)]\[(\d+),(\d+)]"""").find(line) ?: continue
            val cx = (bm.groupValues[1].toInt() + bm.groupValues[3].toInt()) / 2
            val cy = (bm.groupValues[2].toInt() + bm.groupValues[4].toInt()) / 2

            val clickable = line.contains("clickable=\"true\"")
            val editable = line.contains("editable=\"true\"")
            val focusable = line.contains("focusable=\"true\"")

            val text = (Regex("""text="([^"]*)"""").find(line)?.groupValues?.getOrNull(1)
                ?: Regex("""text='([^']*)'""").find(line)?.groupValues?.getOrNull(1) ?: "")
            val desc = (Regex("""content-desc="([^"]*)"""").find(line)?.groupValues?.getOrNull(1)
                ?: Regex("""content-desc='([^']*)'""").find(line)?.groupValues?.getOrNull(1) ?: "")
            val rid = (Regex("""resource-id="([^"]*)"""").find(line)?.groupValues?.getOrNull(1)
                ?: Regex("""resource-id='([^']*)'""").find(line)?.groupValues?.getOrNull(1) ?: "")
            val cls = Regex("""class="[^.]*\.(\w+)"""").find(line)?.groupValues?.getOrNull(1)
                ?: Regex("""class='[^.]*\.(\w+)'""").find(line)?.groupValues?.getOrNull(1) ?: ""

            val type = when {
                editable -> "EDIT"
                clickable -> "BTN"
                focusable -> "FOCUS"
                text.isNotEmpty() -> "TXT"
                desc.isNotEmpty() -> "DESC"
                cls.isNotEmpty() -> cls.uppercase()
                else -> continue
            }
            val label = text.ifBlank { desc.ifBlank { "" } }
            val labelStr = if (label.length > 50) label.take(47) + "..." else label
            val ridShort = rid.takeLast(25).let { if (it.isNotEmpty()) " #$it" else "" }
            sb.appendLine("[$idx] $type \"$labelStr\"$ridShort @ ($cx,$cy)")
            idx++
            if (idx >= 40) { sb.appendLine("... (${lines.size} lines total, truncated)"); break }
        }
        if (idx == 0) sb.appendLine("(no elements)")
        return sb.toString()
    }

    private fun extractPackage(xml: String): String {
        return (Regex("""package="([^"]*)"""").find(xml)?.groupValues?.get(1)
            ?: Regex("""package='([^']*)'""").find(xml)?.groupValues?.get(1) ?: "")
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
        "press_recents" -> "press_recents"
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
            "press_recents" -> exec { ActionExecutor.pressRecents(it) }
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
        Log.d("LLDroid", "REQ: ${prompt.take(200)}")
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
