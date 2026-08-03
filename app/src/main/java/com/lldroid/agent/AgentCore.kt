package com.lldroid.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

object AgentCore {
    private const val SERVER_URL = "http://127.0.0.1:8765/run"

    private val client = OkHttpClient()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun execute(task: String): String {
        return withContext(Dispatchers.IO) {
            try {
                val body = JSONObject().apply {
                    put("task", task)
                }.toString().toRequestBody(jsonMediaType)

                val request = Request.Builder()
                    .url(SERVER_URL)
                    .post(body)
                    .build()

                val response = client.newCall(request).execute()
                val responseBody = response.body?.string() ?: "No response"

                if (!response.isSuccessful) {
                    return@withContext "Server error: ${response.code}"
                }

                val json = JSONObject(responseBody)
                val sb = StringBuilder()
                sb.appendLine("Task: $task")
                sb.appendLine()
                sb.appendLine("Status: ${if (json.optBoolean("success")) "SUCCESS" else "FAILED"}")
                sb.appendLine("State: ${json.optString("state")}")
                sb.appendLine("Steps: ${json.optInt("steps")}")
                sb.appendLine("Time: ${"%.1f".format(json.optDouble("duration_ms") / 1000.0)}s")
                val error = json.optString("error", "")
                if (error.isNotEmpty()) sb.appendLine("Error: $error")
                sb.appendLine()
                sb.appendLine(json.optString("output", ""))
                sb.toString()
            } catch (e: Exception) {
                "Connection failed: ${e.message}\n\nMake sure the Python agent is running in Termux:\n  python -m src.main --server"
            }
        }
    }
}
