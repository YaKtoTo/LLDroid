package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class RunCheckpointTest {
    @Test
    fun roundTripKeepsContextAndCounters() {
        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", "sys"))
            .put(JSONObject().put("role", "user").put("content", "Goal: task"))
        val cp = RunCheckpoint(
            chatId = "chat-1",
            agentId = 7L,
            task = "task",
            goal = "task\n\nAttachments:\n- a.png",
            messagesJson = messages.toString(),
            evidence = "shell: exit=0",
            actionsDone = 12,
            iterations = 5,
            updatedAt = 123456L,
        )
        val restored = RunCheckpoint.fromJson(JSONObject(cp.toJson().toString()))
        assertNotNull(restored)
        restored!!
        assertEquals(cp.chatId, restored.chatId)
        assertEquals(cp.agentId, restored.agentId)
        assertEquals(cp.task, restored.task)
        assertEquals(cp.goal, restored.goal)
        assertEquals(cp.evidence, restored.evidence)
        assertEquals(cp.actionsDone, restored.actionsDone)
        assertEquals(cp.iterations, restored.iterations)
        assertEquals(messages.length(), JSONArray(restored.messagesJson).length())
    }

    @Test
    fun invalidCheckpointsAreRejected() {
        assertNull(
            RunCheckpoint.fromJson(
                JSONObject().put("task", "").put("messages", "[]"),
            ),
        )
        assertNull(
            RunCheckpoint.fromJson(
                JSONObject().put("task", "task").put("messages", "{not-json"),
            ),
        )
        assertNull(
            RunCheckpoint.fromJson(
                JSONObject().put("task", "task").put("messages", ""),
            ),
        )
    }
}
