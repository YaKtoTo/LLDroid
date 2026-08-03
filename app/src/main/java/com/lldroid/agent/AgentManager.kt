package com.lldroid.agent

import kotlinx.coroutines.*

class AgentManager {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun runTask(task: String, onStep: (String) -> Unit, onResult: (String) -> Unit) {
        scope.launch {
            try {
                val result = AgentCore.execute(task) { step ->
                    withContext(Dispatchers.Main) { onStep(step) }
                }
                withContext(Dispatchers.Main) { onResult(result) }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    onResult("Error: ${e.message}\n${e.stackTraceToString()}")
                }
            }
        }
    }
}
