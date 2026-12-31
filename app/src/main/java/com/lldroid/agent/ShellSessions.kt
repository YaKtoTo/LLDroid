package com.lldroid.agent

import android.util.Log
import java.io.BufferedWriter
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Долгоживущие shell-сессии: один процесс (Debian bash / Android sh / root sh)
 * читает команды со stdin, поэтому `cd`, `export` и переменные сохраняются
 * между вызовами `shell_session_send`.
 *
 * Протокол: после команды в stdin пишется `printf '\n__MARKER__:%s\n' "$?"`,
 * reader читает объединённый stdout+stderr и ждёт маркер с кодом выхода.
 */
object ShellSessions {
    private const val TAG = "LLDroid"
    private const val MAX_SESSIONS = 4
    private const val MAX_BUFFER = 256_000
    private val seq = AtomicLong(0)
    private val sessions = ConcurrentHashMap<String, Session>()

    data class OpenResult(
        val ok: Boolean,
        val id: String?,
        val backend: String,
        val cwd: String,
        val error: String = "",
    )

    data class SendResult(
        val ok: Boolean,
        val output: String,
        val exitCode: Int?,
        val error: String = "",
    )

    data class CloseResult(val ok: Boolean, val message: String)

    private class Session(
        val id: String,
        val backend: String,
        val cwd: String,
        val allowSudo: Boolean,
        val process: Process,
        val pid: Int?,
        val writer: BufferedWriter,
        val startedAt: Long,
    ) {
        val lock = Object()
        val buffer = StringBuilder()
        var closed: Boolean = false
        var exit: Int? = null
        var cmdSeq: Long = 0L
    }

    @Synchronized
    fun open(
        cwd: String? = null,
        backend: String = "auto",
        privileged: Boolean = false,
    ): OpenResult {
        sessions.values.forEach { s ->
            if (s.closed) sessions.remove(s.id, s)
        }
        if (sessions.size >= MAX_SESSIONS) {
            val oldest = sessions.values.minByOrNull { it.startedAt }
            if (oldest != null) closeInternal(oldest)
            if (sessions.size >= MAX_SESSIONS) {
                return OpenResult(
                    false, null, backend, "",
                    "too many active sessions (max $MAX_SESSIONS)",
                )
            }
        }
        val id = "sess-" + System.currentTimeMillis().toString(36) + "-" + seq.incrementAndGet()
        val launch = ActionExecutor.shellSessionLaunch(id, cwd, privileged, backend)
        val builder = launch.builder
            ?: return OpenResult(false, null, launch.backend, launch.cwd, launch.error)
        return try {
            val process = builder.start()
            val pid = runCatching { process.pid().toInt() }.getOrNull()
            // A session with a nonexistent cwd dies immediately; report it
            // instead of returning ok=true for an already dead process.
            val exited = runCatching { process.waitFor(100, TimeUnit.MILLISECONDS) }.getOrDefault(false)
            if (!process.isAlive || exited) {
                val code = runCatching { process.exitValue() }.getOrNull()
                val err = runCatching {
                    process.errorStream.bufferedReader(Charsets.UTF_8).use { it.readText().take(500).trim() }
                }.getOrNull().orEmpty()
                runCatching { process.destroyForcibly() }
                val detail = buildString {
                    append("session exited immediately (exit=")
                    append(code?.toString() ?: "?")
                    append(")")
                    if (err.isNotEmpty()) append(": $err")
                }
                return OpenResult(false, null, launch.backend, launch.cwd, detail)
            }
            val writer = BufferedWriter(
                OutputStreamWriter(process.outputStream, Charsets.UTF_8),
            )
            val session = Session(
                id = id,
                backend = launch.backend,
                cwd = launch.cwd,
                allowSudo = launch.allowSudo,
                process = process,
                pid = pid,
                writer = writer,
                startedAt = System.currentTimeMillis(),
            )
            sessions[id] = session
            Thread({ readLoop(session) }, "lldroid-sess-$id").apply {
                isDaemon = true
                start()
            }
            Log.d(TAG, "session opened id=$id backend=${launch.backend} cwd=${launch.cwd} pid=$pid")
            OpenResult(true, id, launch.backend, launch.cwd)
        } catch (e: Exception) {
            Log.w(TAG, "session open failed: ${e.message}")
            OpenResult(false, null, launch.backend, launch.cwd, "session start failed: ${e.message}")
        }
    }

    private fun readLoop(session: Session) {
        val chars = CharArray(4096)
        try {
            InputStreamReader(session.process.inputStream, Charsets.UTF_8).use { reader ->
                while (true) {
                    val n = reader.read(chars)
                    if (n <= 0) break
                    synchronized(session.lock) {
                        if (session.buffer.length > MAX_BUFFER) {
                            session.buffer.delete(0, session.buffer.length - MAX_BUFFER)
                        }
                        session.buffer.append(chars, 0, n)
                        session.lock.notifyAll()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            val code = runCatching {
                if (session.process.waitFor(2000, TimeUnit.MILLISECONDS)) {
                    session.process.exitValue()
                } else {
                    null
                }
            }.getOrNull()
            synchronized(session.lock) {
                session.closed = true
                session.exit = code
                Log.d(
                    TAG,
                    "session reader EOF id=${session.id} exit=$code len=${session.buffer.length} " +
                        "tail=${SecretRedactor.redact(session.buffer.toString()).takeLast(160).replace('\n', ' ')}",
                )
                session.lock.notifyAll()
            }
            sessions.remove(session.id, session)
        }
    }

    fun send(id: String, command: String, timeoutMs: Long = 15_000L): SendResult {
        val session = sessions[id.trim()]
            ?: return SendResult(false, "", null, "session not found: ${id.trim()}")
        if (command.isBlank()) return SendResult(false, "", null, "empty command")
        if (!ActionExecutor.isSessionCommandAllowed(command, session.allowSudo)) {
            return SendResult(false, "", null, "blocked by policy: ${SecretRedactor.redact(command).take(120)}")
        }
        val timeout = timeoutMs.coerceIn(500L, 120_000L)
        synchronized(session.lock) {
            if (session.closed) {
                return SendResult(false, "", session.exit, "session is closed (exit=${session.exit})")
            }
            session.cmdSeq += 1
            val marker = "__LLDROID_DONE_${session.id}_${session.cmdSeq}__"
            session.buffer.setLength(0)
            val script = buildString {
                append("{\n")
                append(command)
                if (!command.endsWith("\n")) append('\n')
                // Children must not consume the completion marker from stdin.
                append("} 2>&1 < /dev/null\n")
                append("printf '\\n").append(marker).append(":%s\\n' \"$?\"\n")
            }
            try {
                session.writer.write(script)
                session.writer.flush()
                Log.d(TAG, "session send id=${session.id} seq=${session.cmdSeq} cmd=${SecretRedactor.redact(command).take(120)}")
            } catch (e: Exception) {
                closeInternal(session)
                return SendResult(false, "", null, "write failed: ${e.message}")
            }
            val deadline = System.currentTimeMillis() + timeout
            while (true) {
                val idx = session.buffer.indexOf(marker)
                if (idx >= 0) {
                    val end = idx + marker.length
                    val nl = session.buffer.indexOf("\n", end)
                    if (nl > end) {
                        val code = session.buffer.substring(end + 1, nl).trim().toIntOrNull()
                        val output = session.buffer.substring(0, idx).trimEnd('\r', '\n')
                        return SendResult(true, output, code, if (code == null) "bad exit marker" else "")
                    }
                }
                if (session.closed) {
                    val output = session.buffer.toString().trimEnd('\r', '\n')
                    return SendResult(
                        false, output, session.exit,
                        "session closed (exit=${session.exit})",
                    )
                }
                val left = deadline - System.currentTimeMillis()
                if (left <= 0) {
                    val output = snapshot(session)
                    closeInternal(session)
                    return SendResult(
                        false, output, null,
                        "timeout after ${timeout}ms; session closed",
                    )
                }
                try {
                    session.lock.wait(minOf(left, 200L))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    val output = snapshot(session)
                    closeInternal(session)
                    return SendResult(false, output, null, "interrupted; session closed")
                }
            }
        }
    }

    private fun snapshot(session: Session): String {
        synchronized(session.lock) {
            return session.buffer.toString().trimEnd('\r', '\n')
        }
    }

    fun close(id: String): CloseResult {
        val trimmed = id.trim()
        val session = sessions[trimmed]
            ?: return CloseResult(false, "session not found: $trimmed")
        closeInternal(session)
        return CloseResult(true, "Closed session $trimmed")
    }

    private fun closeInternal(session: Session) {
        synchronized(session.lock) {
            session.closed = true
            session.lock.notifyAll()
        }
        sessions.remove(session.id, session)
        val pid = session.pid
        if (pid != null) ProcessTree.killTree(pid)
        runCatching { session.process.destroyForcibly() }
        runCatching { session.writer.close() }
        Log.d(TAG, "session closed id=${session.id} pid=$pid")
    }
}
