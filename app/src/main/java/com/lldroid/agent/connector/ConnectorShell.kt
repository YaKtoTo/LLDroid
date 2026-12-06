package com.lldroid.agent.connector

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
                val prop = argv.getOrNull(1).orEmpty()
                if (GETPROP_DENIED_PREFIXES.any { prop.startsWith(it) }) {
                    throw forbidden("Property is not allowed: $prop")
                }
            }
            "logcat" -> {
                val hasDump = argv.drop(1).any { it == "-d" || it == "-t" || it.startsWith("-t") }
                if (!hasDump) throw invalid("logcat requires -d or -t")
            }
        }
    }

    fun exec(
        workDir: File,
        argv: List<String>,
        timeoutMs: Long,
        maxChars: Int = 16000,
    ): Result {
        val proc = ProcessBuilder(argv)
            .directory(workDir)
            .redirectErrorStream(false)
            .start()
        val out = StringBuilder()
        val err = StringBuilder()
        var outTruncated = false
        var errTruncated = false

        fun drain(stream: java.io.InputStream, sb: StringBuilder, mark: (Boolean) -> Unit): Thread =
            Thread {
                try {
                    stream.bufferedReader(Charsets.UTF_8).forEachLine { line ->
                        synchronized(sb) {
                            if (sb.length < maxChars) {
                                sb.appendLine(line)
                                if (sb.length >= maxChars) mark(true)
                            } else {
                                mark(true)
                            }
                        }
                    }
                } catch (_: Exception) {
                } finally {
                    try { stream.close() } catch (_: Exception) {}
                }
            }

        val t1 = drain(proc.inputStream, out) { outTruncated = it }
        val t2 = drain(proc.errorStream, err) { errTruncated = it }
        t1.start()
        t2.start()
        if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
            proc.destroyForcibly()
            try { proc.inputStream.close() } catch (_: Exception) {}
            try { proc.errorStream.close() } catch (_: Exception) {}
            t1.join(2000)
            t2.join(2000)
            val note = "timed out after ${timeoutMs}ms"
            return Result(
                out.toString().take(maxChars),
                (err.toString().trim() + "\n" + note).trim(),
                124,
                outTruncated,
                true,
            )
        }
        t1.join()
        t2.join()
        return Result(
            out.toString().take(maxChars),
            err.toString().take(maxChars),
            proc.exitValue(),
            outTruncated,
            errTruncated,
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
