package com.lldroid.agent

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.lldroid.agent.debian.DebianPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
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
    var finishedAt by mutableStateOf<Long?>(null)
        private set
    var cancel: (() -> Unit)? = null
    var onFinished: (() -> Unit)? = null

    @Synchronized
    fun append(chunk: CharSequence) {
        buffer.append(SecretRedactor.redact(chunk.toString()))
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
        finishedAt = System.currentTimeMillis()
        text = buffer.text()
        truncated = buffer.truncated
        cancel = null
        onFinished?.invoke()
    }

    /** Restores a session from an on-disk log after an app restart. */
    @Synchronized
    fun restore(
        restoredText: String,
        restoredExit: Int?,
        restoredTimeout: Boolean,
        restoredTruncated: Boolean,
        restoredFinishedAt: Long?,
    ) {
        running = false
        text = restoredText
        exitCode = restoredExit
        timedOut = restoredTimeout
        truncated = restoredTruncated
        finishedAt = restoredFinishedAt
        cancel = null
        onFinished = null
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
    private const val MAX_LOG_CHARS = 256_000
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var appContext: Context? = null

    val sessions = mutableStateListOf<TerminalSession>()

    /** Set by a terminal screen request; consumed by LldroidApp. */
    var openRequest by mutableStateOf<String?>(null)
        private set

    var selectedId by mutableStateOf<String?>(null)

    @Synchronized
    fun init(context: Context) {
        if (appContext != null) return
        appContext = context.applicationContext
        scope.launch { loadHistory() }
    }

    fun start(
        title: String,
        command: String,
        backend: String,
    ): TerminalSession {
        val id = "term-${System.currentTimeMillis().toString(36)}-${seq.incrementAndGet()}"
        val session = TerminalSession(
            id,
            SecretRedactor.redact(title).take(80),
            SecretRedactor.redact(command),
            backend,
        )
        session.onFinished = {
            val snapshot = session
            scope.launch { persist(snapshot) }
        }
        if (sessions.size >= MAX_SESSIONS) {
            val removable = sessions.indexOfFirst { !it.running }
            // Never drop a live session: keep it controllable in the UI even if
            // the table temporarily exceeds MAX_SESSIONS.
            if (removable >= 0) sessions.removeAt(removable)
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

    private fun persist(session: TerminalSession) {
        try {
            val dir = DebianPaths.terminalDir
            dir.mkdirs()
            val meta = JSONObject()
                .put("id", session.id)
                .put("title", session.title)
                .put("command", session.command)
                .put("backend", session.backend)
                .put("startedAt", session.startedAt)
                .put("finishedAt", session.finishedAt ?: System.currentTimeMillis())
                .put("timedOut", session.timedOut)
                .put("truncated", session.truncated)
            session.exitCode?.let { meta.put("exitCode", it) }
            File(dir, "${session.id}.json").writeText(meta.toString(2), Charsets.UTF_8)
            File(dir, "${session.id}.log").writeText(
                SecretRedactor.redact(session.text).take(MAX_LOG_CHARS),
                Charsets.UTF_8,
            )
            prune(dir)
        } catch (_: Throwable) {
        }
    }

    private suspend fun loadHistory() {
        val dir = DebianPaths.terminalDir
        val metas = dir.listFiles { file -> file.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?.take(MAX_SESSIONS)
            ?: return
        val loaded = mutableListOf<TerminalSession>()
        for (metaFile in metas) {
            try {
                val meta = JSONObject(metaFile.readText(Charsets.UTF_8))
                val id = meta.optString("id").ifBlank { metaFile.nameWithoutExtension }
                if (sessions.any { it.id == id }) continue
                val log = File(dir, "$id.log")
                val text = if (log.isFile) log.readText(Charsets.UTF_8).take(MAX_LOG_CHARS) else ""
                val startedAt = meta.optLong("startedAt", metaFile.lastModified())
                val session = TerminalSession(
                    id = id,
                    title = meta.optString("title", "shell"),
                    command = meta.optString("command", ""),
                    backend = meta.optString("backend", "debian"),
                    startedAt = startedAt,
                )
                session.restore(
                    restoredText = text,
                    restoredExit = if (meta.has("exitCode")) meta.optInt("exitCode") else null,
                    restoredTimeout = meta.optBoolean("timedOut", false),
                    restoredTruncated = meta.optBoolean("truncated", false),
                    restoredFinishedAt = if (meta.has("finishedAt")) meta.optLong("finishedAt") else null,
                )
                loaded.add(session)
            } catch (_: Throwable) {
            }
        }
        if (loaded.isNotEmpty()) {
            withContext(Dispatchers.Main) {
                val known = sessions.map { it.id }.toSet()
                val unique = loaded.filter { it.id !in known }
                sessions.addAll(0, unique)
                while (sessions.size > MAX_SESSIONS) {
                    val removable = sessions.indexOfFirst { !it.running }
                    if (removable >= 0) sessions.removeAt(removable) else break
                }
            }
        }
    }

    private fun prune(dir: File) {
        val metas = dir.listFiles { file -> file.name.endsWith(".json") }
            ?.sortedByDescending { it.lastModified() }
            ?: return
        for (old in metas.drop(MAX_SESSIONS)) {
            val log = File(dir, old.nameWithoutExtension + ".log")
            old.delete()
            log.delete()
        }
    }
}
