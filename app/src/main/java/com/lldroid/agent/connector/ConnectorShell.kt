package com.lldroid.agent.connector

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Безопасный запуск shell-команд коннектора: без `sh -c`, без подстановок,
 * только allowlist read-only команд. Аргументы передаются в ProcessBuilder
 * как есть, поэтому quotes/IFS/`$()` не исполняются.
 */
object ConnectorShell {
    private val ALLOWED = setOf(
        "id",
        "getprop",
        "dumpsys",
        "logcat",
        "date",
        "uptime",
        "df",
        "du",
        "ps",
        "uname",
        "which",
        "pwd",
        "whoami",
        "echo",
        "printf",
        "pm",
        "settings",
    )
    private val PM_ALLOWED = setOf("list", "path")
    private val SETTINGS_ALLOWED = setOf("get", "list")
    private val DUMPSYS_DENIED = setOf(
        "notification",
        "statusbar",
        "device_policy",
        "account",
        "media_session",
        "audio",
        "bluetooth_manager",
    )
    private val GETPROP_DENIED_PREFIXES = listOf(
        "ro.serialno",
        "ro.boot.serialno",
        "gsm.",
        "ril.",
        "persist.radio",
    )

    data class Result(
        val stdout: String,
        val stderr: String,
        val exitCode: Int,
        val stdoutTruncated: Boolean = false,
        val stderrTruncated: Boolean = false,
    )

    fun parse(command: String): List<String> {
        val args = mutableListOf<String>()
        val current = StringBuilder()
        var quote: Char? = null
        var escaped = false
        var hasToken = false
        for (ch in command) {
            if (escaped) {
                current.append(ch)
                escaped = false
                hasToken = true
                continue
            }
            if (ch == '\\' && quote != '\'') {
                escaped = true
                hasToken = true
                continue
            }
            if (quote != null) {
                if (ch == quote) quote = null else current.append(ch)
                hasToken = true
                continue
            }
            when {
                ch == '\'' || ch == '"' -> {
                    quote = ch
                    hasToken = true
                }
                ch.isWhitespace() -> {
                    if (hasToken) {
                        args += current.toString()
                        current.clear()
                        hasToken = false
                    }
                }
                else -> {
                    current.append(ch)
                    hasToken = true
                }
            }
        }
        if (escaped) throw invalid("Trailing escape in command")
        if (quote != null) throw invalid("Unclosed quote in command")
        if (hasToken) args += current.toString()
        if (args.isEmpty()) throw invalid("command must not be empty")
        return args
    }

    fun validate(argv: List<String>) {
        val name = argv.firstOrNull()?.substringAfterLast('/') ?: throw invalid("Empty command")
        if (name !in ALLOWED) {
            throw forbidden("Command is not allowed: $name")
        }
        when (name) {
            "pm" -> if (argv.getOrNull(1) !in PM_ALLOWED) {
                throw forbidden("Only 'pm list' and 'pm path' are allowed")
            }
            "settings" -> if (argv.getOrNull(1) !in SETTINGS_ALLOWED) {
                throw forbidden("Only 'settings get' and 'settings list' are allowed")
            }
            "dumpsys" -> {
                val service = argv.getOrNull(1)
                if (service.isNullOrBlank() || service.startsWith("-")) {
                    throw invalid("dumpsys requires a service name")
                }
                if (service in DUMPSYS_DENIED) {
                    throw forbidden("dumpsys $service is not allowed")
                }
            }
            "getprop" -> {
                if (argv.size != 2) {
                    throw invalid("getprop requires exactly one property name")
                }
                val prop = argv[1]
                if (prop.isBlank() || prop.startsWith("-")) {
                    throw invalid("getprop requires exactly one property name")
                }
                if (GETPROP_DENIED_PREFIXES.any { prop.startsWith(it) }) {
                    throw forbidden("Property is not allowed: $prop")
                }
            }
            "logcat" -> {
                val args = argv.drop(1)
                val hasDump = args.any { it == "-d" || it == "-t" || it.startsWith("-t") }
                if (!hasDump) throw invalid("logcat requires -d or -t")
                for (arg in args) {
                    // Пишущие/очищающие опции logcat: -f (файл), -c (clear),
                    // -r (rotate), -n (count), -G (set size). Длинные --regex
                    // и т.п. не трогаем.
                    if (arg.startsWith("-") && !arg.startsWith("--")) {
                        val flags = arg.substring(1)
                        if (flags.any { it in "fcrnG" }) {
                            throw forbidden("logcat option is not allowed: $arg")
                        }
                    }
                }
            }
        }
    }

    suspend fun exec(
        workDir: File,
        argv: List<String>,
        timeoutMs: Long,
        maxChars: Int = 16000,
    ): Result = withContext(Dispatchers.IO) {
        val proc = ProcessBuilder(argv)
            .directory(workDir)
            .redirectErrorStream(false)
            .start()
        val out = StringBuilder()
        val err = StringBuilder()
        var outTruncated = false
        var errTruncated = false

        fun drain(
            stream: java.io.InputStream,
            sb: StringBuilder,
            mark: () -> Unit,
        ): Thread = Thread {
            try {
                stream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                    synchronized(sb) {
                        if (sb.length < maxChars) {
                            sb.appendLine(line)
                            if (sb.length > maxChars) mark()
                        } else {
                            mark()
                        }
                    }
                }
            } catch (_: Exception) {
            } finally {
                try { stream.close() } catch (_: Exception) {}
            }
        }

        val t1 = drain(proc.inputStream, out) { outTruncated = true }
        val t2 = drain(proc.errorStream, err) { errTruncated = true }
        t1.start()
        t2.start()
        var timedOut = false
        try {
            val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs.coerceAtLeast(0L))
            while (true) {
                if (!isActive) {
                    throw CancellationException("Shell command cancelled")
                }
                val remaining = deadlineNanos - System.nanoTime()
                if (remaining <= 0L) {
                    timedOut = true
                    break
                }
                val sliceMs = minOf(TimeUnit.NANOSECONDS.toMillis(remaining).coerceAtLeast(1L), 50L)
                if (proc.waitFor(sliceMs, TimeUnit.MILLISECONDS)) break
            }
        } finally {
            if (proc.isAlive) {
                proc.destroyForcibly()
                try {
                    proc.waitFor(2000, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
        if (timedOut) {
            try { proc.inputStream.close() } catch (_: Exception) {}
            try { proc.errorStream.close() } catch (_: Exception) {}
            t1.join(2000)
            t2.join(2000)
            val note = "timed out after ${timeoutMs}ms"
            val rawOut = synchronized(out) { out.toString() }
            val rawErr = synchronized(err) { err.toString() }
            val fullErr = (rawErr.trim() + "\n" + note).trim()
            return@withContext Result(
                stdout = rawOut.take(maxChars),
                stderr = fullErr.take(maxChars),
                exitCode = 124,
                stdoutTruncated = outTruncated || rawOut.length > maxChars,
                stderrTruncated = errTruncated || fullErr.length > maxChars,
            )
        }
        t1.join()
        t2.join()
        val rawOut = synchronized(out) { out.toString() }
        val rawErr = synchronized(err) { err.toString() }
        Result(
            stdout = rawOut.take(maxChars),
            stderr = rawErr.take(maxChars),
            exitCode = proc.exitValue(),
            stdoutTruncated = outTruncated || rawOut.length > maxChars,
            stderrTruncated = errTruncated || rawErr.length > maxChars,
        )
    }

    private fun invalid(message: String): ConnectorException =
        ConnectorException(ConnectorErrors.INVALID_PARAMS, message)

    private fun forbidden(message: String): ConnectorException =
        ConnectorException(
            ConnectorErrors.FORBIDDEN,
            message,
            details = JSONObject().put("policy", "shell_allowlist"),
        )
}
