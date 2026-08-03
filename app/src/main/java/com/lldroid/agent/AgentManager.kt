package com.lldroid.agent

import kotlinx.coroutines.*

class AgentManager {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var currentStep = ""

    fun runTask(task: String, onStep: (String) -> Unit, onResult: (String) -> Unit) {
        scope.launch {
            try {
                val result = AgentCore.execute(task) { step ->
                    currentStep = step
                    launch(Dispatchers.Main) { onStep(step) }
                }
                launch(Dispatchers.Main) { onResult(result) }
            } catch (e: Exception) {
                launch(Dispatchers.Main) {
                    onResult("Error: ${e.message}\n${e.stackTraceToString()}")
                }
            }
        }
    }
}
