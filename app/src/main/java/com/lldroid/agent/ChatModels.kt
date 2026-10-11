package com.lldroid.agent

enum class ChatRole {
    USER,
    AGENT,
    SYSTEM,
}

data class ChatMessage(
    val id: Long,
    val role: ChatRole,
    val text: String,
    val streaming: Boolean = false,
)
