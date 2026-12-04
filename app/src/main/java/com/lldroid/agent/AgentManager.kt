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
                AppText.t("Служба доступности не запущена. Включите её в настройках."),
            )
        }
    }

    fun stop() {
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.stopAgent()
        } else {
            AgentSession.markStopped(AppText.t("Сервис недоступен"))
        }
    }
}
