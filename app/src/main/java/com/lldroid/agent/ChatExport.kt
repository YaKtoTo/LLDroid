package com.lldroid.agent

import org.json.JSONArray
import org.json.JSONObject

/** Экспорт текущего чата в Markdown и JSON для share sheet / файла. */
object ChatExport {
    fun toMarkdown(title: String, messages: List<ChatMessage>): String {
        val out = StringBuilder()
        val safeTitle = title.trim().ifBlank { "LLDroid" }
        out.append("# ").append(safeTitle).append("\n\n")
        for (msg in messages) {
            if (msg.id == 0L) continue
            val role = if (msg.role == ChatRole.USER) "Пользователь" else "LLDroid"
            out.append("## ").append(role).append("\n\n")
            when (msg.role) {
                ChatRole.USER -> {
                    val text = msg.plainText()
                    if (text.isNotBlank()) out.append(text).append("\n\n")
                    msg.parts.filterIsInstance<ChatPart.AttachmentPart>().forEach { part ->
                        out.append("- Вложение: ").append(part.attachment.name).append("\n")
                    }
                    if (msg.parts.any { it is ChatPart.AttachmentPart }) out.append("\n")
                }
                ChatRole.AGENT -> {
                    val texts = msg.parts.filterIsInstance<ChatPart.Text>()
                        .map { it.text.trim() }
                        .filter { it.isNotEmpty() }
                    if (texts.isNotEmpty()) {
                        out.append(texts.joinToString("\n\n")).append("\n\n")
                    } else {
                        val think = msg.parts.filterIsInstance<ChatPart.Thinking>()
                            .map { it.text.trim() }
                            .filter { it.isNotEmpty() }
                        if (think.isNotEmpty()) out.append(think.joinToString("\n\n")).append("\n\n")
                    }
                }
            }
        }
        return out.toString().trimEnd() + "\n"
    }

    fun toJson(title: String, messages: List<ChatMessage>): String {
        val arr = JSONArray()
        for (msg in messages) {
            if (msg.id == 0L) continue
            val parts = JSONArray()
            for (part in msg.parts) {
                parts.put(
                    when (part) {
                        is ChatPart.Text -> JSONObject()
                            .put("type", "text")
                            .put("text", part.text)
                        is ChatPart.Thinking -> JSONObject()
                            .put("type", "thinking")
                            .put("text", part.text)
                        is ChatPart.Tool -> JSONObject()
                            .put("type", "tool")
                            .put("title", part.card.title)
                            .put("detail", part.card.detail)
                            .put("ok", part.card.ok)
                        is ChatPart.AttachmentPart -> JSONObject()
                            .put("type", "attachment")
                            .put("name", part.attachment.name)
                            .put("path", part.attachment.path)
                            .put("mime", part.attachment.mime)
                            .put("size", part.attachment.size)
                    },
                )
            }
            arr.put(
                JSONObject()
                    .put("id", msg.id)
                    .put("role", msg.role.name)
                    .put("createdAt", msg.createdAt)
                    .put("status", msg.status.name)
                    .put("model", msg.model)
                    .put("parts", parts),
            )
        }
        return JSONObject()
            .put("title", title.trim())
            .put("messages", arr)
            .toString(2)
    }

    fun singleMessageText(msg: ChatMessage): String = msg.plainText()
}
