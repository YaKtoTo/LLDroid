package com.lldroid.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

object AgentCore {
    private const val API_KEY = "sk-a2c96bdc22f2459aa953232a0439b628"
    private const val API_URL = "https://api.deepseek.com/chat/completions"
    private const val MODEL = "deepseek-chat"

    private val client = OkHttpClient()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun execute(task: String): String {
        return withContext(Dispatchers.IO) {
            try {
                val systemPrompt = """
You are an Android automation agent. You control a mobile device.
The user gives you a task. You respond with a plan — a sequence of actions
to accomplish the task. Use only these actions:
  tap(x, y), swipe(x1, y1, x2, y2), input_text("text"),
  press_key("HOME"|"BACK"|"ENTER"), launch_app("package"),
  wait(ms), screenshot, done(summary), fail(reason)

Respond ONLY with a JSON object: {"plan": [...], "reasoning": "..."}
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
                    put("max_tokens", 1024)
                }

                val body = messages.toString().toRequestBody(jsonMediaType)
                val request = Request.Builder()
                    .url(API_URL)
                    .addHeader("Authorization", "Bearer $API_KEY")
                    .addHeader("Content-Type", "application/json")
                    .post(body)
                    .build()

                val response = client.newCall(request).execute()
                val responseBody = response.body?.string() ?: "No response"

                if (!response.isSuccessful) {
                    "API Error ${response.code}: $responseBody"
                } else {
                    val json = JSONObject(responseBody)
                    val choice = json.getJSONArray("choices").getJSONObject(0)
                    val content = choice.getJSONObject("message").getString("content")
                    val sb = StringBuilder()
                    sb.appendLine("Task: $task")
                    sb.appendLine()
                    try {
                        val plan = JSONObject(content)
                        sb.appendLine("Reasoning: ${plan.optString("reasoning", "")}")
                        sb.appendLine()
                        val steps = plan.optJSONArray("plan")
                        if (steps != null) {
                            for (i in 0 until steps.length()) {
                                val stepObj = steps.optJSONObject(i)
                                if (stepObj != null) {
                                    val keys = stepObj.keys()
                                    var stepText = ""
                                    while (keys.hasNext()) {
                                        val k = keys.next()
                                        val v = stepObj.get(k)
                                        stepText = if (v is JSONObject) {
                                            val coords = mutableListOf<String>()
                                            v.keys().forEach { ck -> coords.add("$ck=${v.get(ck)}") }
                                            "$k(${coords.joinToString(", ")})"
                                        } else {
                                            "$k($v)"
                                        }
                                    }
                                    sb.appendLine("  ${i + 1}. $stepText")
                                } else {
                                    sb.appendLine("  ${i + 1}. ${steps.getString(i)}")
                                }
                            }
                        }
                    } catch (_: Exception) {
                        sb.appendLine(content)
                    }
                    sb.toString()
                }
            } catch (e: Exception) {
                "Error: ${e.message}"
            }
        }
    }
}
