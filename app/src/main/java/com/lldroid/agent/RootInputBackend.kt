package com.lldroid.agent

import android.util.Log
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.Base64
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

/**
 * Формирование shell-команд для Android `input` (альтернатива Accessibility:
 * tap/swipe/long press/key/text через root-шелл).
 *
 * Чистый Kotlin без Android API — используется в JVM-тестах и в [RootInputBackend].
 */
object RootInputCommands {
    const val DEFAULT_LONG_PRESS_MS = 600L
    private const val MAX_DURATION_MS = 60_000L
    private val KEY_NAME_RE = Regex("""[A-Za-z][A-Za-z0-9_]*""")

    /** Экранирование аргумента для POSIX sh: одиночные кавычки. */
    fun shellQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun tap(x: Int, y: Int): String {
        require(x >= 0 && y >= 0) { "tap coordinates must be non-negative: ($x, $y)" }
        return "input tap $x $y"
    }

    fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): String {
        require(x1 >= 0 && y1 >= 0 && x2 >= 0 && y2 >= 0) {
            "swipe coordinates must be non-negative: ($x1, $y1) -> ($x2, $y2)"
        }
        val duration = durationMs.coerceIn(1L, MAX_DURATION_MS)
        return "input swipe $x1 $y1 $x2 $y2 $duration"
    }

    /** Долгое нажатие = swipe с совпадающими начальной и конечной точкой. */
    fun longPress(x: Int, y: Int, durationMs: Long = DEFAULT_LONG_PRESS_MS): String =
        swipe(x, y, x, y, durationMs)

    fun keyEvent(keyCode: Int, longPress: Boolean = false): String {
        require(keyCode > 0) { "key code must be positive: $keyCode" }
        val flag = if (longPress) "--longpress " else ""
        return "input keyevent $flag$keyCode"
    }

    fun keyEvent(name: String, longPress: Boolean = false): String {
        val trimmed = name.trim()
        require(KEY_NAME_RE.matches(trimmed)) { "invalid key name: $name" }
        val flag = if (longPress) "--longpress " else ""
        return "input keyevent $flag${trimmed.uppercase()}"
    }

    /**
     * Разбивает текст на команды `input text`/`input keyevent`.
     *
     * Особенности Android `input text`:
     * - аргумент передаётся через sh, поэтому экранируем одиночными кавычками;
     * - `input` сам заменяет `%s` на пробел, поэтому литерал `%s` разбивается
     *   на отдельные команды `%` и `s...`;
     * - перевод строки и табуляция отправляются через keyevent;
     * - не-ASCII текст передаётся через base64 → `input text "$(...)"`,
     *   чтобы не зависеть от локали и кавычек в shell.
     */
    fun text(text: String): List<String> {
        val cleaned = text.replace("\u0000", "")
        if (cleaned.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        val current = StringBuilder()

        fun flush() {
            if (current.isNotEmpty()) {
                out += inputTextArg(current.toString())
                current.setLength(0)
            }
        }

        var i = 0
        while (i < cleaned.length) {
            val c = cleaned[i]
            when {
                c == '\r' -> {
                    if (i + 1 < cleaned.length && cleaned[i + 1] == '\n') i++
                    flush()
                    out += "input keyevent KEYCODE_ENTER"
                }

                c == '\n' -> {
                    flush()
                    out += "input keyevent KEYCODE_ENTER"
                }

                c == '\t' -> {
                    flush()
                    out += "input keyevent KEYCODE_TAB"
                }

                c == '%' && i + 1 < cleaned.length && cleaned[i + 1] == 's' -> {
                    // Не допускаем "%s" внутри одного аргумента input text.
                    flush()
                    out += inputTextArg("%")
                    current.append('s')
                    i++
                }

                else -> current.append(c)
            }
            i++
        }
        flush()
        return out
    }

    /** Текст одной shell-строкой (команды объединены `&&`); null для пустого текста. */
    fun textScript(text: String): String? {
        val commands = text(text)
        return if (commands.isEmpty()) null else commands.joinToString(" && ")
    }

    private fun inputTextArg(chunk: String): String {
        val ascii = chunk.all { it.code in 0x20..0x7E }
        if (ascii) return "input text ${shellQuote(chunk)}"
        val encoded = Base64.getEncoder().encodeToString(chunk.toByteArray(Charsets.UTF_8))
        return "input text \"\$(printf '%s' '$encoded' | base64 -d)\""
    }
}

/**
 * Протокол общения с постоянным root-шеллом: маркеры завершения, разбор
 * кода выхода и типичных ошибок `input`.
 */
object RootInputProtocol {
    const val MARKER_PREFIX = "__LLDROID_INPUT_DONE__"

    private val ERROR_PATTERNS = listOf(
        Regex("""^\s*error\s*:""", RegexOption.IGNORE_CASE),
        Regex("""^\s*exception\b""", RegexOption.IGNORE_CASE),
        Regex("""^\s*java\.[A-Za-z0-9_.$]+(?:Exception|Error)\b"""),
        Regex("""^\s*usage\s*:""", RegexOption.IGNORE_CASE),
        Regex("""^\s*unknown\s+(?:command|option|argument)""", RegexOption.IGNORE_CASE),
        Regex("""\bpermission denied\b""", RegexOption.IGNORE_CASE),
        Regex("""\bnot found\b""", RegexOption.IGNORE_CASE),
    )

    fun marker(nonce: String, seq: Long): String {
        require(nonce.matches(Regex("""[A-Za-z0-9]+"""))) { "invalid marker nonce: $nonce" }
        return "${MARKER_PREFIX}${nonce}_${seq}__"
    }

    /**
     * Оборачивает команды так, чтобы в объединённый stdout+stderr попал маркер
     * с кодом выхода последней команды (`&&` — остановка на первой ошибке).
     */
    fun buildScriptLine(commands: List<String>, marker: String): String {
        require(
            marker.isNotEmpty() &&
                marker.none { it == '\n' || it == '\r' || it == '\'' || it == ':' },
        ) { "invalid marker: $marker" }
        val body = if (commands.isEmpty()) "true" else commands.joinToString(" && ")
        return "{ $body; } 2>&1\nprintf '\\n$marker:%s\\n' \"\$?\""
    }

    data class MarkerHit(
        val output: String,
        val exitCode: Int?,
        val rawExit: String,
        val endIndex: Int,
    )

    /** Ищет полную строку маркера; null — данных пока недостаточно. */
    fun findMarker(buffer: String, marker: String): MarkerHit? {
        var from = 0
        while (true) {
            val idx = buffer.indexOf(marker, from)
            if (idx < 0) return null
            val after = idx + marker.length
            if (after >= buffer.length) return null
            if (buffer[after] != ':') {
                from = after
                continue
            }
            val exitStart = after + 1
            val nl = buffer.indexOf('\n', exitStart)
            if (nl < 0) return null
            val rawExit = buffer.substring(exitStart, nl).trim()
            var outEnd = idx
            if (outEnd > 0 && buffer[outEnd - 1] == '\n') outEnd--
            if (outEnd > 0 && buffer[outEnd - 1] == '\r') outEnd--
            val output = buffer.substring(0, outEnd)
            return MarkerHit(output, rawExit.toIntOrNull(), rawExit, nl + 1)
        }
    }

    data class Classification(
        val ok: Boolean,
        val exitCode: Int?,
        val output: String,
        val error: String,
    )

    fun classify(output: String, exitCode: Int?): Classification {
        if (exitCode == null) {
            return Classification(false, null, output, "malformed exit marker")
        }
        val error = extractError(output, exitCode)
        return Classification(error == null, exitCode, output, error ?: "")
    }

    fun extractError(output: String, exitCode: Int): String? {
        val lines = output.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val explicit = lines.firstOrNull { line ->
            ERROR_PATTERNS.any { it.containsMatchIn(line) }
        }
        if (explicit != null) return explicit.take(300)
        if (exitCode != 0) {
            val tail = lines.lastOrNull()?.take(200)
            return if (tail.isNullOrEmpty()) {
                "exit code $exitCode"
            } else {
                "exit code $exitCode: $tail"
            }
        }
        return null
    }
}

/** Абстракция процесса для JVM-тестов (fake process). */
interface RootInputProcess {
    fun inputStream(): InputStream
    fun outputStream(): OutputStream
    fun isAlive(): Boolean
    fun destroyForcibly()
    fun waitFor(timeoutMs: Long): Boolean
    fun exitValue(): Int
}

fun interface RootInputProcessFactory {
    fun start(): RootInputProcess
}

/** Реальный запуск постоянного root-шелла: `su -c "exec sh"`. */
class ProcessBuilderRootInputFactory(
    private val command: List<String> = listOf("su", "-c", "exec sh"),
) : RootInputProcessFactory {
    override fun start(): RootInputProcess {
        val builder = ProcessBuilder(command)
        builder.redirectErrorStream(true)
        return JavaProcessAdapter(builder.start())
    }
}

object SuRootInputProcessFactory : RootInputProcessFactory {
    override fun start(): RootInputProcess = ProcessBuilderRootInputFactory().start()
}

private class JavaProcessAdapter(private val process: Process) : RootInputProcess {
    override fun inputStream(): InputStream = process.inputStream
    override fun outputStream(): OutputStream = process.outputStream
    override fun isAlive(): Boolean = process.isAlive
    override fun destroyForcibly() {
        runCatching { process.destroyForcibly() }
    }

    override fun waitFor(timeoutMs: Long): Boolean =
        runCatching { process.waitFor(timeoutMs, TimeUnit.MILLISECONDS) }.getOrDefault(false)

    override fun exitValue(): Int = runCatching { process.exitValue() }.getOrDefault(-1)
}

/**
 * Root-input backend: один постоянный `su`-шелл для инжекта tap/swipe/long
 * press/key/text. Не зависит от Accessibility и от обычного shell backend.
 *
 * - доступ сериализован честным [ReentrantLock] (FIFO-очередь ожидающих);
 * - размер очереди ограничен [Config.maxQueue];
 * - каждая команда завершается уникальным маркером с кодом выхода;
 * - по таймауту/обрыву процесс уничтожается и перезапускается при следующем
 *   вызове; [healthcheck] проверяет uid == 0.
 */
class RootInputBackend(
    private val factory: RootInputProcessFactory = SuRootInputProcessFactory,
    private val config: Config = Config(),
) {
    data class Config(
        val defaultTimeoutMs: Long = 10_000L,
        val healthcheckTimeoutMs: Long = 3_000L,
        val minTimeoutMs: Long = 50L,
        val maxTimeoutMs: Long = 120_000L,
        val maxQueue: Int = 64,
        val maxOutputChars: Int = 256_000,
    )

    enum class State { STOPPED, READY, DEAD }

    data class Result(
        val ok: Boolean,
        val exitCode: Int?,
        val output: String = "",
        val error: String = "",
        val timedOut: Boolean = false,
        val restarted: Boolean = false,
        val durationMs: Long = 0L,
    )

    private class Connection(
        val process: RootInputProcess,
        val nonce: String,
    ) {
        val monitor = Object()
        val buffer = StringBuilder()
        var eof: Boolean = false
        var exitCode: Int? = null
    }

    private data class EnsureResult(
        val connection: Connection?,
        val startedNew: Boolean,
    )

    private val commandLock = ReentrantLock(true)
    private val connectionLock = Any()
    private val pending = AtomicInteger(0)
    private val seq = AtomicLong(0)
    private val closed = AtomicBoolean(false)

    @Volatile private var connection: Connection? = null
    @Volatile private var lastStartError: String = ""

    val lastError: String get() = lastStartError

    /** Запускает процесс (если ещё не запущен). false — не удалось стартовать su. */
    fun start(): Boolean {
        closed.set(false)
        return ensureConnection().connection != null
    }

    /** Перезапускает root-шелл, уничтожая текущий процесс. */
    fun restart(): Boolean {
        if (closed.get()) return false
        connection?.let { destroyConnection(it) }
        return start()
    }

    fun close() {
        closed.set(true)
        connection?.let { destroyConnection(it) }
    }

    fun state(): State {
        val conn = connection ?: return State.STOPPED
        return if (!conn.eof && conn.process.isAlive()) State.READY else State.DEAD
    }

    fun tap(x: Int, y: Int, timeoutMs: Long = config.defaultTimeoutMs): Result =
        execute(listOf(RootInputCommands.tap(x, y)), timeoutMs)

    fun swipe(
        x1: Int,
        y1: Int,
        x2: Int,
        y2: Int,
        durationMs: Long,
        timeoutMs: Long = config.defaultTimeoutMs,
    ): Result = execute(
        listOf(RootInputCommands.swipe(x1, y1, x2, y2, durationMs)),
        timeoutMs,
    )

    fun longPress(
        x: Int,
        y: Int,
        durationMs: Long = RootInputCommands.DEFAULT_LONG_PRESS_MS,
        timeoutMs: Long = config.defaultTimeoutMs,
    ): Result = execute(
        listOf(RootInputCommands.longPress(x, y, durationMs)),
        timeoutMs,
    )

    fun key(
        keyCode: Int,
        longPress: Boolean = false,
        timeoutMs: Long = config.defaultTimeoutMs,
    ): Result = execute(
        listOf(RootInputCommands.keyEvent(keyCode, longPress)),
        timeoutMs,
    )

    fun key(
        name: String,
        longPress: Boolean = false,
        timeoutMs: Long = config.defaultTimeoutMs,
    ): Result = execute(
        listOf(RootInputCommands.keyEvent(name, longPress)),
        timeoutMs,
    )

    fun text(text: String, timeoutMs: Long = config.defaultTimeoutMs): Result {
        val commands = RootInputCommands.text(text)
        if (commands.isEmpty()) return Result(ok = true, exitCode = 0)
        return execute(commands, timeoutMs)
    }

    /** Проверка, что root-шелл жив и работает от uid 0. */
    fun healthcheck(timeoutMs: Long = config.healthcheckTimeoutMs): Boolean {
        val result = execute(listOf("id -u"), timeoutMs)
        return result.ok && result.output.trim() == "0"
    }

    fun execute(
        commands: List<String>,
        timeoutMs: Long = config.defaultTimeoutMs,
    ): Result {
        if (closed.get()) return failure("root input backend is closed")
        val timeout = timeoutMs.coerceIn(config.minTimeoutMs, config.maxTimeoutMs)
        val startNs = System.nanoTime()
        val queued = pending.incrementAndGet()
        if (queued > config.maxQueue) {
            pending.decrementAndGet()
            return failure("root input queue is full (max ${config.maxQueue})", startNs = startNs)
        }
        var locked = false
        try {
            locked = try {
                commandLock.tryLock(timeout, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return failure("interrupted while waiting in root input queue", startNs = startNs)
            }
            if (!locked) {
                return failure(
                    "timed out after ${timeout}ms waiting for root input queue",
                    timedOut = true,
                    startNs = startNs,
                )
            }
            val waitedMs = elapsedMs(startNs)
            val remaining = timeout - waitedMs
            if (remaining <= 0L) {
                return failure(
                    "timed out after ${timeout}ms waiting for root input queue",
                    timedOut = true,
                    startNs = startNs,
                )
            }
            return executeLocked(commands, remaining, startNs)
        } finally {
            if (locked) commandLock.unlock()
            pending.decrementAndGet()
        }
    }

    private fun executeLocked(
        commands: List<String>,
        timeoutMs: Long,
        startNs: Long,
    ): Result {
        if (closed.get()) return failure("root input backend is closed", startNs = startNs)
        val ensured = ensureConnection()
        val conn = ensured.connection
            ?: return failure(
                "root shell start failed: $lastStartError",
                startNs = startNs,
            )
        val restarted = ensured.startedNew
        val marker = RootInputProtocol.marker(conn.nonce, seq.incrementAndGet())
        val script = RootInputProtocol.buildScriptLine(commands, marker) + "\n"
        try {
            val out = conn.process.outputStream()
            out.write(script.toByteArray(Charsets.UTF_8))
            out.flush()
        } catch (e: Exception) {
            destroyConnection(conn)
            Log.w(TAG, "root input write failed: ${e.message}")
            return failure(
                "write to root shell failed: ${e.message}",
                restarted = restarted,
                startNs = startNs,
            )
        }

        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        var hit: RootInputProtocol.MarkerHit? = null
        var timedOut = false
        var interrupted = false
        var eof = false
        var exitBefore: Int? = null

        synchronized(conn.monitor) {
            while (true) {
                val snapshot = conn.buffer.toString()
                val found = RootInputProtocol.findMarker(snapshot, marker)
                if (found != null) {
                    hit = found
                    val consume = found.endIndex.coerceAtMost(conn.buffer.length)
                    conn.buffer.delete(0, consume)
                    break
                }
                if (conn.eof) {
                    eof = true
                    exitBefore = conn.exitCode
                    break
                }
                val remainNs = deadlineNs - System.nanoTime()
                if (remainNs <= 0L) {
                    timedOut = true
                    break
                }
                val waitMs = (remainNs / 1_000_000L).coerceAtLeast(1L)
                try {
                    conn.monitor.wait(waitMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    interrupted = true
                    break
                }
            }
        }

        val found = hit
        if (found != null) {
            if (found.exitCode == null) {
                destroyConnection(conn)
                return failure(
                    "malformed exit marker: ${found.rawExit}",
                    restarted = restarted,
                    startNs = startNs,
                )
            }
            val classification = RootInputProtocol.classify(found.output, found.exitCode)
            return Result(
                ok = classification.ok,
                exitCode = classification.exitCode,
                output = classification.output.trim('\r', '\n'),
                error = if (classification.ok) "" else classification.error,
                timedOut = false,
                restarted = restarted,
                durationMs = elapsedMs(startNs),
            )
        }
        if (timedOut) {
            destroyConnection(conn)
            Log.w(TAG, "root input timeout after ${timeoutMs}ms")
            return failure(
                "timeout after ${timeoutMs}ms; root shell will be restarted on next command",
                timedOut = true,
                restarted = restarted,
                startNs = startNs,
            )
        }
        if (interrupted) {
            destroyConnection(conn)
            return failure(
                "interrupted; root shell will be restarted on next command",
                restarted = restarted,
                startNs = startNs,
            )
        }
        if (eof) {
            destroyConnection(conn)
            Log.w(TAG, "root input shell exited before marker (exit=$exitBefore)")
            return failure(
                "root shell exited before completion (exit=$exitBefore)",
                exitCode = exitBefore,
                restarted = restarted,
                startNs = startNs,
            )
        }
        destroyConnection(conn)
        return failure(
            "root shell returned no result",
            restarted = restarted,
            startNs = startNs,
        )
    }

    private fun ensureConnection(): EnsureResult {
        synchronized(connectionLock) {
            if (closed.get()) return EnsureResult(null, startedNew = false)
            val existing = connection
            if (existing != null && !existing.eof && existing.process.isAlive()) {
                return EnsureResult(existing, startedNew = false)
            }
            if (existing != null) {
                Log.w(TAG, "root input shell is dead (exit=${existing.exitCode}), restarting")
                destroyConnection(existing)
            }
            connection = null
            val process = try {
                factory.start()
            } catch (e: Exception) {
                lastStartError = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "root input start failed: $lastStartError")
                return EnsureResult(null, startedNew = false)
            }
            if (!process.isAlive()) {
                val code = process.exitValue()
                runCatching { process.destroyForcibly() }
                lastStartError = "process exited immediately (code=$code)"
                Log.w(TAG, "root input start failed: $lastStartError")
                return EnsureResult(null, startedNew = false)
            }
            val nonce = UUID.randomUUID().toString().replace("-", "").take(12)
            val conn = Connection(process, nonce)
            connection = conn
            lastStartError = ""
            Thread({ readLoop(conn) }, "lldroid-root-input-reader").apply {
                isDaemon = true
                start()
            }
            return EnsureResult(conn, startedNew = true)
        }
    }

    private fun readLoop(conn: Connection) {
        val chars = CharArray(4096)
        try {
            InputStreamReader(conn.process.inputStream(), Charsets.UTF_8).use { reader ->
                while (true) {
                    val n = reader.read(chars)
                    if (n <= 0) break
                    synchronized(conn.monitor) {
                        conn.buffer.append(chars, 0, n)
                        if (conn.buffer.length > config.maxOutputChars) {
                            conn.buffer.delete(0, conn.buffer.length - config.maxOutputChars)
                        }
                        conn.monitor.notifyAll()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            val code = if (conn.process.waitFor(500)) conn.process.exitValue() else null
            synchronized(conn.monitor) {
                conn.eof = true
                conn.exitCode = code
                conn.monitor.notifyAll()
            }
        }
    }

    private fun destroyConnection(conn: Connection) {
        synchronized(conn.monitor) {
            conn.eof = true
            conn.monitor.notifyAll()
        }
        runCatching { conn.process.destroyForcibly() }
        synchronized(connectionLock) {
            if (connection === conn) connection = null
        }
    }

    private fun failure(
        error: String,
        exitCode: Int? = null,
        output: String = "",
        timedOut: Boolean = false,
        restarted: Boolean = false,
        startNs: Long = System.nanoTime(),
    ): Result = Result(
        ok = false,
        exitCode = exitCode,
        output = output,
        error = error,
        timedOut = timedOut,
        restarted = restarted,
        durationMs = elapsedMs(startNs),
    )

    private fun elapsedMs(startNs: Long): Long =
        ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)

    private companion object {
        const val TAG = "LLDroid"
    }
}
