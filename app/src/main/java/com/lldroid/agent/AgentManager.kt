package com.lldroid.agent

class AgentManager {
    fun runTask(
        task: String, history: List<AgentCore.ChatTurn> = emptyList(),
        onEvent: (AgentCore.AgentEvent) -> Unit, onResult: (String) -> Unit,
    ) {
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.runAgent(task, history, onEvent, onResult)
        } else {
            onResult("Accessibility Service not running. Enable it in Settings.")
        }
    }

    fun stop() {
        LldroidAccessibilityService.instance?.stopAgent()
    }
}
