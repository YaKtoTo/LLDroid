package com.lldroid.agent

import android.content.Context

class AgentManager(private val context: Context) {
    fun runTask(task: String, history: List<AgentCore.ChatTurn>) {
        AgentSession.init(context)
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.runAgent(task, history)
        } else {
            AgentSession.addUserMessage(task)
            val id = AgentSession.startRun(task)
            AgentSession.finishRun(
                id,
                "Accessibility Service not running. Enable it in Settings.",
            )
        }
    }

    fun stop() {
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.stopAgent()
        } else {
            AgentSession.markStopped("Сервис недоступен")
        }
    }
}
