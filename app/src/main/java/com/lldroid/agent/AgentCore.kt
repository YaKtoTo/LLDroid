package com.lldroid.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

object AgentCore {
    private const val API_KEY = ""
    private const val API_URL = "https://api.deepseek.com/chat/completions"
    private const val MODEL = "deepseek-chat"

    private val client = OkHttpClient()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun execute(task: String): String {
        return withContext(Dispatchers.IO) {
            try {
                val content = callLLM(task)
                val plan = JSONObject(content)
                val sb = StringBuilder()
                sb.appendLine("Task: $task")
                sb.appendLine()
                sb.appendLine("Reasoning: ${plan.optString("reasoning", "")}")
                sb.appendLine()

                val steps = plan.optJSONArray("plan")
                if (steps == null) {
                    sb.appendLine("No plan returned.")
                    return@withContext sb.toString()
                }

                sb.appendLine("--- EXECUTING ---")
                for (i in 0 until steps.length()) {
                    val stepObj = steps.optJSONObject(i)
                    if (stepObj == null) continue
                    val keys = stepObj.keys()
                    var actionName = ""
                    var actionParam: Any? = null
                    while (keys.hasNext()) {
                        actionName = keys.next()
                        actionParam = stepObj.get(actionName)
                        break
                    }
                    if (actionName.isEmpty()) continue

                    val stepLabel = formatStep(actionName, actionParam)
                    sb.append("  ${i + 1}. $stepLabel ... ")
                    val result = executeAction(actionName, actionParam)
                    sb.appendLine(result)
                    if (result == "FAIL") {
                        sb.appendLine("Stopping execution due to failure.")
                        break
                    }
                }
                sb.toString()
            } catch (e: Exception) {
                "Error: ${e.message}\n${e.stackTraceToString()}"
            }
        }
    }

    private fun formatStep(action: String, param: Any?): String {
        return when {
            param is JSONObject -> {
                val items = mutableListOf<String>()
                param.keys().forEach { k -> items.add("$k=${param.get(k)}") }
                "$action(${items.joinToString(", ")})"
            }
            param != null -> "$action($param)"
            else -> action
        }
    }

    private fun executeAction(action: String, param: Any?): String {
        return try {
            when (action) {
                "done" -> "OK"
                "fail" -> "FAIL: $param"
                "wait" -> {
                    val ms = when (param) {
                        is Int -> param.toLong()
                        is Long -> param
                        is String -> param.toLongOrNull() ?: 1000
                        is Double -> param.toLong()
                        else -> 1000
                    }
                    Thread.sleep(ms)
                    "OK (${ms}ms)"
                }
                "screenshot" -> {
                    exec("screencap -p /sdcard/lldroid_ss_${System.currentTimeMillis()}.png")
                    "OK"
                }
                "launch_app" -> {
                    val pkg = param.toString().trim('\'', '"')
                    exec("monkey -p $pkg -c android.intent.category.LAUNCHER 1")
                    "OK"
                }
                "input_text" -> {
                    val text = param.toString().trim('\'', '"').replace(" ", "%s")
                    exec("input text \"$text\"")
                    "OK"
                }
                "press_key" -> {
                    val key = param.toString().trim('\'', '"')
                    val keycode = when (key.uppercase()) {
                        "HOME" -> 3; "BACK" -> 4; "ENTER" -> 66
                        "RECENT" -> 187; "MENU" -> 82
                        else -> return "FAIL: unknown key $key"
                    }
                    exec("input keyevent $keycode")
                    "OK"
                }
                "swipe" -> {
                    val p = param as? JSONObject ?: return "FAIL: bad params"
                    val x1 = p.optInt("x1", p.optInt("x", 0))
                    val y1 = p.optInt("y1", p.optInt("y", 0))
                    val x2 = p.optInt("x2", x1)
                    val y2 = p.optInt("y2", y1)
                    val dur = p.optInt("duration", p.optInt("duration_ms", 300))
                    exec("input swipe $x1 $y1 $x2 $y2 $dur")
                    "OK"
                }
                "tap" -> {
                    val x: Int
                    val y: Int
                    if (param is JSONObject) {
                        x = param.optInt("x", param.optInt("x1", 0))
                        y = param.optInt("y", param.optInt("y1", 0))
                    } else {
                        val parts = param.toString().split(",")
                        x = parts.getOrNull(0)?.trim()?.toIntOrNull() ?: 0
                        y = parts.getOrNull(1)?.trim()?.toIntOrNull() ?: 0
                    }
                    exec("input tap $x $y")
                    "OK"
                }
                else -> "SKIP: unknown action $action"
            }
        } catch (e: Exception) {
            "FAIL: ${e.message}"
        }
    }

    private fun exec(cmd: String): String {
        val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", cmd))
        val exitCode = process.waitFor()
        val out = process.inputStream.bufferedReader().readText()
        val err = process.errorStream.bufferedReader().readText()
        return if (exitCode == 0) out.trim() else "FAIL: ${err.trim()}"
    }

    private suspend fun callLLM(task: String): String {
        val systemPrompt = """
You are an Android automation agent. You control a mobile device.
You receive a task. Respond ONLY with a JSON object:
{
  "plan": [
    {"launch_app": "com.package.name"},
    {"wait": 2000},
    {"input_text": "text to type"},
    {"press_key": "ENTER"},
    {"tap": {"x": 540, "y": 960}},
    {"swipe": {"x1": 540, "y1": 1500, "x2": 540, "y2": 500, "duration": 300}},
    {"screenshot": "description"},
    {"done": "summary of what was accomplished"},
    {"fail": "reason why task is impossible"}
  ],
  "reasoning": "explain your approach briefly"
}
Use screen resolution 1220x2712 (Xiaomi).
For text input, specify the text to type.
After launch_app, wait 2-3 seconds for app to load.
""".trimIndent()

        val messages = JSONObject().apply {
            put("model", MODEL)
            put("messages", org.json.JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    put("content", systemPrompt)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", "Task: $task")
                })
            })
            put("max_tokens", 2048)
        }

        val body = messages.toString().toRequestBody(jsonMediaType)
        val request = Request.Builder()
            .url(API_URL)
            .addHeader("Authorization", "Bearer $API_KEY")
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()

        val response = client.newCall(request).execute()
        val responseBody = response.body?.string() ?: throw Exception("No response")
        if (!response.isSuccessful) throw Exception("API ${response.code}: $responseBody")

        val json = JSONObject(responseBody)
        val choice = json.getJSONArray("choices").getJSONObject(0)
        return choice.getJSONObject("message").getString("content")
    }
}
