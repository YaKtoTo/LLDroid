package com.lldroid.agent

import com.chaquo.python.Python
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

object AgentCore {
    private const val API_KEY = ""
    private const val MODEL = "deepseek"

    suspend fun execute(task: String): String {
        return withContext(Dispatchers.IO) {
            try {
                val py = Python.getInstance()
                val module = py.getModule("bridge")
                module.callAttr("run_agent", task, API_KEY, MODEL).toString()
            } catch (e: Exception) {
                "Error: ${e.message}\n\n${e.stackTraceToString()}"
            }
        }
    }
}
