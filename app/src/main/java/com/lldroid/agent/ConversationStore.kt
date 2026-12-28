package com.lldroid.agent

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Хранилище разговоров: файл на чат в filesDir/conversations.
 * Импортирует легаси chat_history.json при первом запуске.
 */
object ConversationStore {
    private const val TAG = "LLDroid"
    private const val LEGACY_FILE = "chat_history.json"
    private const val LEGACY_ID = "legacy"
    private const val MAX_MESSAGES = 60
    private const val MAX_PARTS = 120
    private const val MAX_TEXT = 100_000
    private const val MAX_THINKING = 1200
    private const val MAX_QUEUE = 20
    private const val MAX_QUEUE_TEXT = 4000
    private const val MAX_DRAFT = 4000
    private const val TMP_MAX_AGE_MS = 60 * 60 * 1000L

    private fun clipText(text: String): String =
        if (text.length <= MAX_TEXT) text else text.take(MAX_TEXT) + "\n…[truncated]"

    private fun dir(ctx: Context) = File(ctx.filesDir, "conversations")

    fun create(ctx: Context): Conversation {
        val now = System.currentTimeMillis()
        // Файл появляется при первом сохранении (первое сообщение пользователя).
        return Conversation(
            id = UUID.randomUUID().toString(),
            title = "",
            createdAt = now,
            updatedAt = now,
            messages = listOf(
                ChatMessage(id = 0L, role = ChatRole.AGENT, parts = emptyList()),
            ),
        )
    }

    fun list(ctx: Context): List<ConvMeta> {
        migrateLegacy(ctx)
        val d = dir(ctx)
        val now = System.currentTimeMillis()
        d.listFiles { f -> f.extension == "tmp" }?.forEach { f ->
            if (now - f.lastModified() > TMP_MAX_AGE_MS) f.delete()
        }
        val metas = mutableListOf<ConvMeta>()
        d.listFiles { f -> f.extension == "json" }?.forEach { f ->
            try {
                val o = JSONObject(f.readText())
                // Явный флаг hasUser (пишется при save); fallback — скан сообщений.
                val hasUser = if (o.has("hasUser")) {
                    o.optBoolean("hasUser", false)
                } else {
                    o.optJSONArray("messages")?.let { arr ->
                        (0 until arr.length()).any {
                            arr.optJSONObject(it)?.optString("role") == "USER"
                        }
                    } ?: false
                }
                val hasDraft = o.optString("draft", "").isNotBlank()
                if (!hasUser && !hasDraft) {
                    return@forEach
                }
                metas.add(
                    ConvMeta(
                        id = o.optString("id", f.nameWithoutExtension),
                        title = o.optString("title", ""),
                        updatedAt = o.optLong("updatedAt", 0L),
                    ),
                )
            } catch (e: Exception) {
                Log.w(TAG, "conv parse failed: ${f.name} ${e.message}")
            }
        }
        return metas.sortedByDescending { it.updatedAt }
    }

    fun load(ctx: Context, id: String): Conversation? {
        val f = File(dir(ctx), "$id.json")
        if (!f.exists()) return null
        return try {
            val o = JSONObject(f.readText())
            val msgs = mutableListOf<ChatMessage>()
            val arr = o.optJSONArray("messages") ?: JSONArray()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val role = try {
                    ChatRole.valueOf(m.optString("role", "AGENT"))
                } catch (_: Exception) {
                    ChatRole.AGENT
                }
                val rawStatus = parseStatus(m.optString("status", "DONE"))
                val interrupted = rawStatus == MessageStatus.RUNNING ||
                    rawStatus == MessageStatus.QUEUED
                val parts = parseParts(m) +
                    if (interrupted && role == ChatRole.AGENT) {
                        listOf(ChatPart.Text(AppText.t("Прервано")))
                    } else {
                        emptyList()
                    }
                msgs.add(
                    ChatMessage(
                        id = m.optLong("id", i.toLong()),
                        role = role,
                        parts = parts,
                        streaming = false,
                        createdAt = m.optLong("ts", 0L),
                        status = if (interrupted) MessageStatus.STOPPED else rawStatus,
                        model = m.optString("model", ""),
                    ),
                )
            }
            val cleaned = msgs.toMutableList()
            if (cleaned.lastOrNull()?.role == ChatRole.AGENT &&
                cleaned.last().plainText() in setOf("…", "...")
            ) {
                cleaned.removeAt(cleaned.lastIndex)
            }
            val seen = mutableSetOf<Long>()
            var max = cleaned.maxOfOrNull { it.id } ?: 0L
            cleaned.forEachIndexed { i, m -> if (!seen.add(m.id)) cleaned[i] = m.copy(id = ++max) }
            val queued = mutableListOf<QueuedMessage>()
            o.optJSONArray("queued")?.let { queueArr ->
                for (i in 0 until queueArr.length()) {
                    val q = queueArr.optJSONObject(i) ?: continue
                    val text = q.optString("text", "").take(MAX_QUEUE_TEXT)
                    if (text.isBlank()) continue
                    queued.add(
                        QueuedMessage(
                            id = q.optLong("id", i.toLong()),
                            text = text,
                            createdAt = q.optLong("createdAt", 0L),
                        ),
                    )
                }
            }
            Conversation(
                id = o.optString("id", id),
                title = o.optString("title", ""),
                createdAt = o.optLong("createdAt", 0L),
                updatedAt = o.optLong("updatedAt", 0L),
                messages = cleaned.takeLast(MAX_MESSAGES),
                queued = queued.takeLast(MAX_QUEUE),
                draft = o.optString("draft", "").take(MAX_DRAFT),
                titleGenerated = o.optBoolean("titleGenerated", false),
                checkpoint = parseCheckpoint(o.optJSONObject("checkpoint")),
                contextUsedTokens = o.optInt("contextUsedTokens", 0).coerceAtLeast(0),
                contextLimitTokens = o.optInt("contextLimitTokens", 0).coerceAtLeast(0),
                contextExact = o.optBoolean("contextExact", false),
            )
        } catch (e: Exception) {
            Log.w(TAG, "conv load failed: $id ${e.message}")
            null
        }
    }

    @Synchronized
    fun save(ctx: Context, conv: Conversation): Boolean {
        try {
            dir(ctx).mkdirs()
            val hasUser = conv.messages.any { it.role == ChatRole.USER }
            val arr = JSONArray()
            for (m in conv.messages.takeLast(MAX_MESSAGES)) {
                val partsArr = JSONArray()
                for (part in m.parts.takeLast(MAX_PARTS)) {
                    partsArr.put(
                        when (part) {
                            is ChatPart.Text -> JSONObject()
                                .put("type", "text")
                                .put("text", clipText(part.text))
                            is ChatPart.Thinking -> JSONObject()
                                .put("type", "thinking")
                                .put("text", part.text.take(MAX_THINKING))
                            is ChatPart.Tool -> JSONObject()
                                .put("type", "tool")
                                .put("title", part.card.title.take(200))
                                .put("detail", part.card.detail.take(500))
                                .put("ok", part.card.ok)
                                .put("terminalId", part.card.terminalId)
                            is ChatPart.AttachmentPart -> JSONObject()
                                .put("type", "attachment")
                                .put("path", part.attachment.path)
                                .put("name", part.attachment.name.take(200))
                                .put("mime", part.attachment.mime)
                                .put("size", part.attachment.size)
                        },
                    )
                }
                arr.put(
                    JSONObject()
                        .put("id", m.id)
                        .put("role", m.role.name)
                        .put("ts", m.createdAt)
                        .put("status", m.status.name)
                        .put("model", m.model)
                        .put("parts", partsArr),
                )
            }
            val queuedArr = JSONArray()
            for (q in conv.queued.takeLast(MAX_QUEUE)) {
                queuedArr.put(
                    JSONObject()
                        .put("id", q.id)
                        .put("text", q.text.take(MAX_QUEUE_TEXT))
                        .put("createdAt", q.createdAt),
                )
            }
            val payload = JSONObject()
                .put("id", conv.id)
                .put("title", conv.title.take(80))
                .put("createdAt", conv.createdAt)
                .put("updatedAt", conv.updatedAt)
                .put("hasUser", hasUser)
                .put("messages", arr)
                .put("queued", queuedArr)
                .put("draft", conv.draft.take(MAX_DRAFT))
                .put("titleGenerated", conv.titleGenerated)
                .put("contextUsedTokens", conv.contextUsedTokens.coerceAtLeast(0))
                .put("contextLimitTokens", conv.contextLimitTokens.coerceAtLeast(0))
                .put("contextExact", conv.contextExact)
            conv.checkpoint?.let { payload.put("checkpoint", checkpointJson(it)) }
            val tmp = File(dir(ctx), "${conv.id}.${System.nanoTime()}.tmp")
            tmp.writeText(payload.toString())
            if (!tmp.renameTo(File(dir(ctx), "${conv.id}.json"))) {
                Log.w(TAG, "conv rename failed: ${conv.id}")
                tmp.delete()
                return false
            }
            return true
        } catch (e: Exception) {
            Log.w(TAG, "conv save failed: ${e.message}")
            return false
        }
    }

    @Synchronized
    fun delete(ctx: Context, id: String): Boolean {
        val d = dir(ctx)
        d.listFiles { f -> f.name.startsWith("$id.") && f.extension == "tmp" }?.forEach { it.delete() }
        return File(d, "$id.json").delete()
    }

    private fun migrateLegacy(ctx: Context) {
        val legacy = File(ctx.filesDir, LEGACY_FILE)
        val migrated = File(dir(ctx), "$LEGACY_ID.json")
        if (!legacy.exists() || migrated.exists()) return
        try {
            val arr = JSONArray(legacy.readText())
            val msgs = mutableListOf<ChatMessage>()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                msgs.add(
                    ChatMessage(
                        id = m.optLong("id", i.toLong()),
                        role = try {
                            ChatRole.valueOf(m.optString("role", "AGENT"))
                        } catch (_: Exception) {
                            ChatRole.AGENT
                        },
                        parts = parseParts(m),
                        createdAt = 0L,
                    ),
                )
            }
            if (msgs.isEmpty()) return
            val firstUser = msgs.firstOrNull { it.role == ChatRole.USER }
            val title = firstUser?.plainText()?.take(48).orEmpty().ifBlank { AppText.t("Первый чат") }
            val ok = save(
                ctx,
                Conversation(
                    id = LEGACY_ID,
                    title = title,
                    createdAt = 0L,
                    updatedAt = System.currentTimeMillis() - 1,
                    messages = msgs.takeLast(MAX_MESSAGES),
                ),
            )
            if (ok) {
                legacy.delete()
                Log.d(TAG, "legacy chat imported as $LEGACY_ID")
            } else {
                Log.w(TAG, "legacy migrate: save failed, keeping original")
            }
        } catch (e: Exception) {
            Log.w(TAG, "legacy migrate failed: ${e.message}")
        }
    }

    private fun parseStatus(raw: String): MessageStatus = try {
        MessageStatus.valueOf(raw)
    } catch (_: Exception) {
        MessageStatus.DONE
    }

    private fun parseCheckpoint(o: JSONObject?): ContextCheckpoint? {
        if (o == null) return null
        val summary = o.optString("summary", "").trim()
            .take(ContextHistory.MAX_SUMMARY_CHARS)
        if (summary.isBlank()) return null
        val covered = o.optLong("coveredThroughId", 0L)
        val keep = o.optLong("keepFromId", 1L)
        return ContextCheckpoint(
            summary = summary,
            keepFromId = keep.coerceIn(1L, maxOf(1L, covered)),
            coveredThroughId = covered,
            createdAt = o.optLong("createdAt", 0L),
            model = o.optString("model", "").take(120),
        )
    }

    private fun checkpointJson(cp: ContextCheckpoint): JSONObject = JSONObject()
        .put("summary", cp.summary.take(ContextHistory.MAX_SUMMARY_CHARS))
        .put("keepFromId", cp.keepFromId)
        .put("coveredThroughId", cp.coveredThroughId)
        .put("createdAt", cp.createdAt)
        .put("model", cp.model.take(120))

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
                                p.optString("terminalId").ifBlank { null },
                            ),
                        )
                        "attachment" -> ChatPart.AttachmentPart(
                            Attachment(
                                path = p.optString("path"),
                                name = p.optString("name").take(200),
                                mime = p.optString("mime"),
                                size = p.optLong("size", 0L),
                            ),
                        )
                        else -> ChatPart.Text(clipText(p.optString("text")))
                    },
                )
            }
            return parts.takeLast(MAX_PARTS)
        }
        // Старейший формат: text + thinking + cards
        val parts = mutableListOf<ChatPart>()
        val legacyText = o.optString("text", "")
        if (legacyText.isNotBlank()) parts.add(ChatPart.Text(clipText(legacyText)))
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
}
