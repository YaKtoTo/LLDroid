package com.lldroid.agent

import android.content.Context
import android.widget.Toast

class AgentManager(private val context: Context) {
    fun runTask(
        task: String,
        history: List<AgentCore.ChatTurn>,
        attachments: List<Attachment> = emptyList(),
    ) {
        AgentSession.init(context)
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.runAgent(task, history, attachments)
        } else {
            AgentSession.addUserMessage(task, attachments)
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

    /** Продолжить run, прерванный гибелью процесса. */
    fun resumeCheckpoint(checkpoint: RunCheckpoint) {
        AgentSession.init(context)
        val srv = LldroidAccessibilityService.instance
        if (srv != null) {
            srv.resumeAgent(checkpoint)
        } else {
            Toast.makeText(
                context,
                AppText.t("Служба доступности недоступна"),
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    fun dismissCheckpoint() {
        RunCheckpointStore.clear()
    }

    /** Изменить сообщение пользователя, обрезать историю после него и запустить заново. */
    fun editAndResend(messageId: Long, newText: String) {
        if (AgentSession.isRunning) return
        val clean = newText.trim()
        if (clean.isBlank()) return
        val index = AgentSession.messages.indexOfFirst { it.id == messageId }
        if (index < 0) return
        RunCheckpointStore.clear()
        AgentSession.truncateFrom(index)
        runTask(clean, AgentSession.historyForLlm())
    }

    /** Удалить одно сообщение из текущего чата. */
    fun deleteMessage(messageId: Long) {
        if (AgentSession.isRunning) return
        RunCheckpointStore.clear()
        AgentSession.deleteMessage(messageId)
    }

    /** Удалить выбранные сообщения (мультивыбор). */
    fun deleteMessages(ids: Set<Long>) {
        if (AgentSession.isRunning) return
        RunCheckpointStore.clear()
        AgentSession.deleteMessages(ids)
    }

    /** Повторяет ответ агента: удаляет его и запускает предыдущую задачу заново. */
    fun retry(agentId: Long) {
        if (AgentSession.isRunning) return
        val idx = AgentSession.messages.indexOfFirst { it.id == agentId }
        if (idx < 0) return
        var userIdx = -1
        for (i in idx - 1 downTo 0) {
            if (AgentSession.messages[i].role == ChatRole.USER) {
                userIdx = i
                break
            }
        }
        if (userIdx < 0) return
        val userMsg = AgentSession.messages[userIdx]
        val task = userMsg.plainText()
        if (task.isBlank()) return
        val attachments = userMsg.parts.filterIsInstance<ChatPart.AttachmentPart>()
            .map { it.attachment }
        AgentSession.truncateFrom(userIdx)
        runTask(task, AgentSession.historyForLlm(), attachments)
    }

    /** Запускает первое сообщение из очереди, если run сейчас не идёт. */
    fun startQueue() {
        if (AgentSession.isRunning) return
        val srv = LldroidAccessibilityService.instance ?: return
        val next = AgentSession.takeNextQueued() ?: return
        srv.runAgent(next.text, AgentSession.historyForLlm())
    }

    /** Убирает сообщение из очереди и выполняет его сейчас (с остановкой текущего run). */
    fun sendQueuedNow(id: Long) {
        val item = AgentSession.queue.firstOrNull { it.id == id } ?: return
        val srv = LldroidAccessibilityService.instance ?: return
        AgentSession.removeQueued(id)
        if (AgentSession.isRunning) {
            srv.stopAgent(item.text)
        } else {
            srv.runAgent(item.text, AgentSession.historyForLlm())
        }
    }
}
