package com.lldroid.agent

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Персистентность чата: история переживает сворачивание, настройки
 * и прибитие процесса. Хранится как JSON в filesDir.
 */
object ChatStore {
    private const val FILE_NAME = "chat_history.json"
    private const val MAX_MESSAGES = 60
    private const val MAX_PARTS = 120
    private const val MAX_TEXT = 2000
    private const val MAX_THINKING = 1200

    fun load(context: Context): MutableList<ChatMessage> {
        try {
            val f = File(context.filesDir, FILE_NAME)
            if (!f.exists()) return mutableListOf()
            val arr = JSONArray(f.readText())
            val out = mutableListOf<ChatMessage>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out.add(
                    ChatMessage(
                        id = o.optLong("id", i.toLong()),
                        role = try {
                            ChatRole.valueOf(o.optString("role", "AGENT"))
                        } catch (_: Exception) {
                            ChatRole.AGENT
                        },
                        parts = parseParts(o),
                        streaming = false,
                        createdAt = o.optLong("ts", 0L),
                    ),
                )
            }
            if (out.lastOrNull()?.role == ChatRole.AGENT &&
                out.last().parts.isEmpty() &&
                out.last().streaming
            ) {
                out.removeLast()
            }
            if (out.lastOrNull()?.role == ChatRole.AGENT &&
                out.last().plainText() in setOf("…", "...")
            ) {
                out.removeLast()
            }
            val seen = mutableSetOf<Long>()
            var max = out.maxOfOrNull { it.id } ?: 0L
            out.forEachIndexed { i, m -> if (!seen.add(m.id)) out[i] = m.copy(id = ++max) }
            if (out.isEmpty()) return mutableListOf()
            return out.takeLast(MAX_MESSAGES).toMutableList()
        } catch (e: Exception) {
            Log.w("LLDroid", "ChatStore load failed: ${e.message}")
            return mutableListOf()
        }
    }

    private fun parseParts(o: JSONObject): List<ChatPart> {
        val partsArr = o.optJSONArray("parts")
        if (partsArr != null) {
            val parts = mutableListOf<ChatPart>()
            for (j in 0 until partsArr.length()) {
                val p = partsArr.optJSONObject(j) ?: continue
                parts.add(
                    when (p.optString("type")) {
                        "thinking" -> ChatPart.Thinking(p.optString("text").take(MAX_THINKING))
                        "tool" -> ChatPart.Tool(
                            ToolCard(
                                p.optString("title").take(200),
                                p.optString("detail").take(500),
                                p.optBoolean("ok", true),
                            ),
                        )
                        else -> ChatPart.Text(p.optString("text").take(MAX_TEXT))
                    },
                )
            }
            return parts.takeLast(MAX_PARTS)
        }
        // Миграция старого формата: text + thinking + cards
        val parts = mutableListOf<ChatPart>()
        val legacyText = o.optString("text", "")
        if (legacyText.isNotBlank()) parts.add(ChatPart.Text(legacyText.take(MAX_TEXT)))
        val cardsArr = o.optJSONArray("cards")
        if (cardsArr != null) {
            for (j in 0 until cardsArr.length()) {
                val c = cardsArr.optJSONObject(j) ?: continue
                parts.add(
                    ChatPart.Tool(
                        ToolCard(c.optString("t"), c.optString("d"), c.optBoolean("ok", true)),
                    ),
                )
            }
        }
        val legacyThinking = o.optString("thinking", "")
        if (legacyThinking.isNotBlank()) {
            parts.add(ChatPart.Thinking(legacyThinking.take(MAX_THINKING)))
        }
        return parts
    }

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun save(context: Context, snapshot: List<ChatMessage>) {
        val copy = snapshot.map { it.copy(parts = it.parts.toList()) }
        val appDir = context.applicationContext.filesDir
        ioScope.launch {
            try {
                val arr = JSONArray()
                for (m in copy.takeLast(MAX_MESSAGES)) {
                    val partsArr = JSONArray()
                    for (part in m.parts.takeLast(MAX_PARTS)) {
                        partsArr.put(
                            when (part) {
                                is ChatPart.Text -> JSONObject()
                                    .put("type", "text")
                                    .put("text", part.text.take(MAX_TEXT))
                                is ChatPart.Thinking -> JSONObject()
                                    .put("type", "thinking")
                                    .put("text", part.text.take(MAX_THINKING))
                                is ChatPart.Tool -> JSONObject()
                                    .put("type", "tool")
                                    .put("title", part.card.title.take(200))
                                    .put("detail", part.card.detail.take(500))
                                    .put("ok", part.card.ok)
                            },
                        )
                    }
                    arr.put(
                        JSONObject()
                            .put("id", m.id)
                            .put("role", m.role.name)
                            .put("ts", m.createdAt)
                            .put("parts", partsArr),
                    )
                }
                val tmp = File(appDir, "$FILE_NAME.tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(File(appDir, FILE_NAME))
            } catch (e: Exception) {
                Log.w("LLDroid", "ChatStore save failed: ${e.message}")
            }
        }
    }
}
