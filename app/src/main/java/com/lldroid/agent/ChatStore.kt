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
 * и прибитие процесса (Xiaomi). Хранится как JSON в filesDir.
 */
object ChatStore {
    private const val FILE_NAME = "chat_history.json"
    private const val MAX_MESSAGES = 60
    private const val MAX_TEXT = 2000
    private const val MAX_THINKING = 500
    private const val MAX_CARDS = 20

    fun load(context: Context): MutableList<ChatMessage> {
        try {
            val f = File(context.filesDir, FILE_NAME)
            if (!f.exists()) return mutableListOf()
            val arr = JSONArray(f.readText())
            val out = mutableListOf<ChatMessage>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val cards = mutableListOf<ToolCard>()
                val cardsArr = o.optJSONArray("cards")
                if (cardsArr != null) {
                    for (j in 0 until cardsArr.length()) {
                        val c = cardsArr.optJSONObject(j) ?: continue
                        cards.add(
                            ToolCard(
                                title = c.optString("t"),
                                detail = c.optString("d"),
                                ok = c.optBoolean("ok", true),
                            ),
                        )
                    }
                }
                out.add(
                    ChatMessage(
                        id = o.optLong("id", i.toLong()),
                        role = try {
                            ChatRole.valueOf(o.optString("role", "AGENT"))
                        } catch (_: Exception) {
                            ChatRole.AGENT
                        },
                        text = o.optString("text", ""),
                        streaming = false,
                        cards = cards.takeLast(MAX_CARDS),
                        thinking = o.optString("thinking", ""),
                    ),
                )
            }
            if (out.lastOrNull()?.role == ChatRole.AGENT &&
                out.last().text.trim() in setOf("…", "...")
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

    private val ioScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    fun save(context: Context, snapshot: List<ChatMessage>) {
        val copy = snapshot.map { it.copy(cards = it.cards.toList()) }
        val appDir = context.applicationContext.filesDir
        ioScope.launch {
            try {
                val arr = JSONArray()
                for (m in copy.takeLast(MAX_MESSAGES)) {
                    val cardsArr = JSONArray()
                    for (c in m.cards.takeLast(MAX_CARDS)) {
                        cardsArr.put(
                            JSONObject()
                                .put("t", c.title.take(200))
                                .put("d", c.detail.take(500))
                                .put("ok", c.ok),
                        )
                    }
                    arr.put(
                        JSONObject()
                            .put("id", m.id)
                            .put("role", m.role.name)
                            .put("text", m.text.take(MAX_TEXT))
                            .put("thinking", m.thinking.take(MAX_THINKING))
                            .put("cards", cardsArr),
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
