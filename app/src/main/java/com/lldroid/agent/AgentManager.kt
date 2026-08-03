package com.lldroid.agent

import kotlinx.coroutines.*

class AgentManager {
    fun runTask(task: String, onStep: (String) -> Unit, onResult: (String) -> Unit) {
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.runAgent(task, onStep, onResult)
        } else {
            onResult("Accessibility Service not running. Enable it in Settings.")
        }
    }
}
