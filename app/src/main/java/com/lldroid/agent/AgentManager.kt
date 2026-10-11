package com.lldroid.agent

class AgentManager {
    fun runTask(
        task: String, history: List<AgentCore.ChatTurn> = emptyList(),
        onStep: (String) -> Unit, onResult: (String) -> Unit,
    ) {
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.runAgent(task, history, onStep, onResult)
        } else {
            onResult("Accessibility Service not running. Enable it in Settings.")
        }
    }

    fun stop() {
        LldroidAccessibilityService.instance?.stopAgent()
    }
}
