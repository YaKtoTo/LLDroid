package com.lldroid.agent

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class RunCheckpoint(
    val chatId: String,
    val agentId: Long,
    val task: String,
    val goal: String,
    val messagesJson: String,
    val evidence: String,
    val actionsDone: Int,
    val iterations: Int,
    val updatedAt: Long,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("chatId", chatId)
        .put("agentId", agentId)
        .put("task", task)
        .put("goal", goal)
        .put("messages", messagesJson)
        .put("evidence", evidence)
        .put("actionsDone", actionsDone)
        .put("iterations", iterations)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(o: JSONObject): RunCheckpoint? {
            val task = o.optString("task", "")
            val rawMessages = o.optString("messages", "")
            if (task.isBlank() || rawMessages.isBlank()) return null
            return try {
                JSONArray(rawMessages)
                RunCheckpoint(
                    chatId = o.optString("chatId", ""),
                    agentId = o.optLong("agentId", 0L),
                    task = task,
                    goal = o.optString("goal", ""),
                    messagesJson = rawMessages,
                    evidence = o.optString("evidence", ""),
                    actionsDone = o.optInt("actionsDone", 0),
                    iterations = o.optInt("iterations", 0),
                    updatedAt = o.optLong("updatedAt", 0L),
                )
            } catch (_: Exception) {
                null
            }
        }
    }
}

/**
 * Чекпоинт run: сохраняет контекст (JSON messages), evidence и счётчики
 * после каждого шага. После гибели процесса приложение предлагает
 * «Продолжить» в том же чате; при штатном завершении/остановке файл удаляется.
 */
object RunCheckpointStore {
    private const val TAG = "LLDroid"
    private var file: File? = null

    var pending by mutableStateOf<RunCheckpoint?>(null)
        private set

    fun init(context: Context) {
        file = File(context.applicationContext.filesDir, "run_checkpoint.json")
        pending = read()
        Log.d(TAG, "checkpoint init file=${file?.absolutePath} pending=${pending != null}")
    }

    private fun read(): RunCheckpoint? {
        val f = file ?: return null
        if (!f.isFile) return null
        return try {
            RunCheckpoint.fromJson(JSONObject(f.readText()))
        } catch (e: Exception) {
            Log.w(TAG, "checkpoint read failed: ${e.message}")
            null
        }
    }

    /** Копия messages без секретов: ask_user(secret) и очевидные ключи. */
    internal fun sanitizeMessages(messages: JSONArray): JSONArray {
        val out = JSONArray()
        for (i in 0 until messages.length()) {
            val m = messages.optJSONObject(i) ?: continue
            val content = m.optString("content")
            val safe = when {
                content.startsWith("Secret value:") -> "Secret value: [redacted]"
                else -> SecretRedactor.redact(content)
            }
            val copy = JSONObject(m.toString())
            copy.put("content", safe)
            out.put(copy)
        }
        return out
    }

    @Synchronized
    fun save(
        chatId: String,
        agentId: Long,
        task: String,
        goal: String,
        messages: JSONArray,
        evidence: String,
        actionsDone: Int,
        iterations: Int,
    ) {
        val cp = RunCheckpoint(
            chatId = chatId,
            agentId = agentId,
            task = SecretRedactor.redact(task),
            goal = SecretRedactor.redact(goal),
            messagesJson = sanitizeMessages(messages).toString(),
            evidence = SecretRedactor.redact(evidence.take(20_000)),
            actionsDone = actionsDone,
            iterations = iterations,
            updatedAt = System.currentTimeMillis(),
        )
        pending = cp
        val f = file ?: run {
            Log.w(TAG, "checkpoint save skipped: file is null")
            return
        }
        try {
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText(cp.toJson().toString())
            if (!tmp.renameTo(f)) {
                f.writeText(cp.toJson().toString())
                tmp.delete()
            }
            Log.d(TAG, "checkpoint saved iter=$iterations actions=$actionsDone")
        } catch (e: Exception) {
            Log.w(TAG, "checkpoint save failed: ${e.message}")
        }
    }

    @Synchronized
    fun clear() {
        pending = null
        val f = file ?: return
        runCatching { if (f.exists()) f.delete() }
    }
}
