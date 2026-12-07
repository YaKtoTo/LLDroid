package com.lldroid.agent

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.concurrent.atomic.AtomicLong

@Stable
class TerminalSession(
    val id: String,
    val title: String,
    val command: String,
    val backend: String,
    val startedAt: Long = System.currentTimeMillis(),
) {
    private val buffer = TerminalBuffer()
    private var lastUiUpdate = 0L

    var text by mutableStateOf("")
        private set
    var running by mutableStateOf(true)
        private set
    var exitCode by mutableStateOf<Int?>(null)
        private set
    var timedOut by mutableStateOf(false)
        private set
    var truncated by mutableStateOf(false)
        private set
    var cancel: (() -> Unit)? = null

    @Synchronized
    fun append(chunk: CharSequence) {
        buffer.append(chunk)
        val now = System.currentTimeMillis()
        if (now - lastUiUpdate >= 80L) {
            lastUiUpdate = now
            text = buffer.text()
            truncated = buffer.truncated
        }
    }

    @Synchronized
    fun finish(code: Int, wasTimedOut: Boolean = false) {
        running = false
        exitCode = code
        timedOut = wasTimedOut
        text = buffer.text()
        truncated = buffer.truncated
        cancel = null
    }

    @Synchronized
    fun flush() {
        text = buffer.text()
        truncated = buffer.truncated
    }

    fun cancelRun() {
        cancel?.invoke()
    }
}

object TerminalStore {
    private val seq = AtomicLong(0)
    private const val MAX_SESSIONS = 20

    val sessions = mutableStateListOf<TerminalSession>()

    /** Set by a terminal screen request; consumed by LldroidApp. */
    var openRequest by mutableStateOf<String?>(null)
        private set

    var selectedId by mutableStateOf<String?>(null)

    fun start(
        title: String,
        command: String,
        backend: String,
    ): TerminalSession {
        val id = "term-${System.currentTimeMillis().toString(36)}-${seq.incrementAndGet()}"
        val session = TerminalSession(id, title, command, backend)
        if (sessions.size >= MAX_SESSIONS) {
            val removable = sessions.indexOfFirst { !it.running }
            if (removable >= 0) sessions.removeAt(removable) else sessions.removeAt(0)
        }
        sessions.add(session)
        return session
    }

    fun find(id: String?): TerminalSession? =
        if (id == null) null else sessions.firstOrNull { it.id == id }

    fun requestOpen(id: String) {
        selectedId = id
        openRequest = id
    }

    fun consumeOpenRequest() {
        openRequest = null
    }

    fun cancel(id: String) {
        find(id)?.cancelRun()
    }
}
