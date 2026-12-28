package com.lldroid.agent.connector

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.Instant

/**
 * JSON-lines аудит коннектора. Секретные параметры не пишутся в открытом
 * виде: текст, shell-команды и токены редактируются до записи.
 */
object ConnectorAudit {
    private const val MAX_FILE_BYTES = 1024 * 1024L
    private var file: File? = null

    fun init(context: Context) {
        if (file == null) {
            file = File(context.applicationContext.filesDir, "connector_audit.log")
        }
    }

    @Synchronized
    fun log(
        method: String,
        id: Any?,
        params: JSONObject?,
        ok: Boolean,
        error: String?,
        durationMs: Long,
    ) {
        val target = file ?: return
        try {
            rotateIfNeeded(target)
            val entry = JSONObject().apply {
                put("at", Instant.now().toString())
                put("method", method)
                put("id", id?.toString() ?: "")
                put("ok", ok)
                put("durationMs", durationMs)
                error?.let { put("error", it) }
                if (params != null) put("params", redact(params))
            }
            target.appendText(entry.toString() + "\n")
        } catch (_: Exception) {
            // Аудит не должен ломать обработку запроса.
        }
    }

    /** Решение пользователя по подтверждению shell/app launch. */
    @Synchronized
    fun logApproval(method: String, decision: String, durationMs: Long) {
        val target = file ?: return
        try {
            rotateIfNeeded(target)
            val entry = JSONObject().apply {
                put("at", Instant.now().toString())
                put("type", "approval")
                put("method", method)
                put("decision", decision)
                put("durationMs", durationMs)
            }
            target.appendText(entry.toString() + "\n")
        } catch (_: Exception) {
            // Аудит не должен ломать обработку запроса.
        }
    }

    private fun redact(params: JSONObject): JSONObject {
        val copy = JSONObject()
        val keys = params.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            when (key) {
                "text", "command", "cmd" -> {
                    val value = params.opt(key)?.toString() ?: ""
                    copy.put(key, "[len=${value.length}]")
                }
                "deviceToken", "pairingCode", "token" -> copy.put(key, "[redacted]")
                else -> copy.put(key, params.opt(key))
            }
        }
        return copy
    }

    private fun rotateIfNeeded(target: File) {
        if (!target.exists() || target.length() < MAX_FILE_BYTES) return
        val backup = File(target.parentFile, target.name + ".1")
        val backupReady = !backup.exists() || backup.delete()
        if (!backupReady || !target.renameTo(backup)) {
            Log.w("LLDroid", "connector audit rotation failed; truncating log")
            try {
                FileOutputStream(target, false).use { }
            } catch (e: Exception) {
                Log.w("LLDroid", "connector audit truncate failed: ${e.message}")
            }
        }
    }
}
