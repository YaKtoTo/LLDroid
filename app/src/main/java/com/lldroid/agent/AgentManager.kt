package com.lldroid.agent

import kotlinx.coroutines.*

class AgentManager {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun runTask(task: String, onResult: (String) -> Unit) {
        scope.launch {
            try {
                val result = AgentCore.execute(task)
                withContext(Dispatchers.Main) {
                    onResult(result)
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult("Error: ${e.message}")
                }
            }
        }
    }
}
