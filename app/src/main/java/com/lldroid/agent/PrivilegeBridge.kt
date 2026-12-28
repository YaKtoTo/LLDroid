package com.lldroid.agent

import android.content.Context
import android.util.Log
import com.lldroid.agent.debian.DebianPaths
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Privilege bridge from the Debian guest to Android host commands.
 *
 * The guest stays an app-UID/fake-root process. When the user enabled
 * root/Shizuku, lldroid-priv in the guest can ask this loopback server to run
 * an explicit host command with those privileges. The same deny-list as the
 * privileged shell is applied; every request is audited.
 */
object PrivilegeBridge {
    private const val MAX_FIELD = 64 * 1024
    private const val MAX_ARGS = 128
    private const val MAX_TIMEOUT_MS = 10 * 60 * 1000L
    private const val AUDIT_LIMIT = 1_000_000L

    data class Endpoint(val port: Int, val token: String)

    /** Shells/interpreters can re-expand arguments and bypass the deny-list. */
    private val FORBIDDEN_INTERPRETERS = setOf(
        "sh", "bash", "dash", "zsh", "ash", "ksh", "mksh", "csh", "tcsh", "fish",
        "busybox", "toybox", "eval", "exec", "xargs", "chroot", "proot",
        "awk", "gawk", "mawk", "narwhal", "perl", "python", "python3", "ruby",
        "node", "nodejs", "lua", "php", "tclsh", "wish",
    )
    private val DANGEROUS_FIND_ARGS = setOf(
        "-delete", "-exec", "-execdir", "-ok", "-okdir",
        "-fprint", "-fprint0", "-fprintf", "-fls",
    )

    private val random = SecureRandom()
    private val acceptExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lldroid-priv-bridge-accept").apply { isDaemon = true }
    }
    private val workerExecutor = ThreadPoolExecutor(
        8,
        8,
        60L,
        TimeUnit.SECONDS,
        ArrayBlockingQueue(32),
        { runnable -> Thread(runnable, "lldroid-priv-bridge-worker").apply { isDaemon = true } },
        ThreadPoolExecutor.AbortPolicy(),
    )
    private val rootProcesses = ConcurrentHashMap<String, Process>()
    private val auditLock = Any()

    @Volatile private var endpoint: Endpoint? = null
    @Volatile private var server: ServerSocket? = null
    @Volatile private var shizukuSession: String? = null

    @Synchronized
    fun ensureStarted(context: Context): Endpoint? {
        endpoint?.let { return it }
        return try {
            val socket = ServerSocket(0, 32, InetAddress.getByName("127.0.0.1"))
            server = socket
            val token = ByteArray(32).also { random.nextBytes(it) }
                .joinToString("") { "%02x".format(it) }
            val ep = Endpoint(socket.localPort, token)
            endpoint = ep
            acceptExecutor.execute { acceptLoop(socket) }
            Log.d("LLDroid", "privilege bridge on 127.0.0.1:${socket.localPort}")
            ep
        } catch (e: Throwable) {
            Log.w("LLDroid", "privilege bridge failed to start: ${e.message}")
            null
        }
    }

    fun env(sessionId: String): Map<String, String> {
        val ep = endpoint ?: return emptyMap()
        return mapOf(
            "LLDROID_PRIV_PORT" to ep.port.toString(),
            "LLDROID_PRIV_TOKEN" to ep.token,
            "LLDROID_SESSION_ID" to sessionId,
        )
    }

    fun stop() {
        try {
            server?.close()
        } catch (_: Throwable) {
        }
        server = null
        endpoint = null
        rootProcesses.values.forEach { it.destroyForcibly() }
        rootProcesses.clear()
        shizukuSession = null
    }

    fun cancel(sessionId: String) {
        rootProcesses.remove(sessionId)?.let { process ->
            runCatching { ProcessTree.killTree(process.pid().toInt()) }
            process.destroyForcibly()
        }
        if (shizukuSession == sessionId) {
            shizukuSession = null
            ShizukuBridge.cancel()
        }
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
                try {
                    workerExecutor.execute {
                        try {
                            handle(client)
                        } catch (e: Throwable) {
                            Log.w("LLDroid", "privilege bridge request failed: ${e.message}")
                        } finally {
                            try {
                                client.close()
                            } catch (_: Throwable) {
                            }
                        }
                    }
                } catch (_: RejectedExecutionException) {
                    try {
                        client.close()
                    } catch (_: Throwable) {
                    }
                }
            } catch (e: Throwable) {
                if (!socket.isClosed) Log.w("LLDroid", "privilege bridge accept: ${e.message}")
            }
        }
    }

    private fun handle(socket: Socket) {
        // Короткий таймаут на аутентификацию: медленный/чужой loopback-клиент
        // не должен надолго занимать воркер.
        socket.soTimeout = 5_000
        val input = BufferedInputStream(socket.getInputStream())
        // Authenticate before reading the rest of the request so an
        // unauthenticated loopback client cannot hold a worker hostage.
        val token = readNul(input) ?: return
        val expected = endpoint?.token ?: return
        if (!MessageDigest.isEqual(token.toByteArray(), expected.toByteArray())) {
            Log.w("LLDroid", "privilege bridge: bad token")
            return
        }
        socket.soTimeout = 30_000
        val nonce = readNul(input) ?: return
        val session = readNul(input) ?: return
        val argcText = readNul(input) ?: return
        val argc = argcText.toIntOrNull() ?: return
        if (argc <= 0 || argc > MAX_ARGS) return
        val argv = ArrayList<String>(argc)
        repeat(argc) {
            argv += readNul(input) ?: return
        }

        val out = BufferedOutputStream(socket.getOutputStream())
        var exit = 126
        try {
            if (!SettingsManager.useRoot && !SettingsManager.useShizuku) {
                writeText(out, "lldroid-priv: root/Shizuku is disabled in LLDroid Settings\n")
                return
            }
            if (!SettingsManager.debianUsePrivileges) {
                writeText(out, "lldroid-priv: Debian privileges are disabled in LLDroid Settings\n")
                return
            }
            val blocked = interpreterBlocked(argv) || ActionExecutor.isBridgeBlocked(localPolicyString(argv))
            if (blocked) {
                writeText(out, "lldroid-priv: blocked by policy: ${argv.firstOrNull()}\n")
                return
            }

            if (SettingsManager.useRoot && ActionExecutor.rootAvailable()) {
                exit = runRoot(session, argv, out)
            } else if (SettingsManager.useShizuku && ShizukuBridge.granted()) {
                exit = runShizuku(session, argv, out)
            } else {
                writeText(out, "lldroid-priv: root/Shizuku is not available (disabled or not granted)\n")
            }
        } catch (e: Throwable) {
            writeText(out, "lldroid-priv: ${e.message}\n")
            exit = 1
        } finally {
            try {
                writeText(out, "\n__LLDROID_EXIT__${nonce}:${exit}\n")
                out.flush()
            } catch (_: Throwable) {
            }
            audit(session, argv, exit)
        }
    }

    private fun interpreterBlocked(argv: List<String>): Boolean {
        val program = argv.firstOrNull()?.substringAfterLast('/')?.lowercase(Locale.ROOT)
        if (program == "find" && argv.any { it in DANGEROUS_FIND_ARGS }) return true
        if (program == "tar" && argv.any {
                it.startsWith("--checkpoint-action") || it.startsWith("--to-command")
            }
        ) return true
        for (arg in argv) {
            val name = arg.substringAfterLast('/').lowercase(Locale.ROOT)
            if (name in FORBIDDEN_INTERPRETERS) return true
            if (arg.contains("\${IFS}") || arg.contains("\$IFS") || arg.contains('`')) return true
            if (arg.any { it == '\n' || it == '\r' || it == '\u0000' }) return true
        }
        return false
    }

    /** Additional expansion-aware checks for the bridge argv before shell joining. */
    private fun localPolicyString(argv: List<String>): String {
        val joined = argv.joinToString(" ")
        val expanded = joined
            .replace(Regex("""\$\{?IFS\}?"""), " ")
            .replace(Regex("""\\s+"""), " ")
        val normalized = expanded
            .lowercase(Locale.ROOT)
            .replace(Regex("""['"`\\]+"""), "")
            .replace(Regex("""\s+"""), " ")
        val rmAbsolute = Regex("""\brm\s+(?:-[^\s]*\s+)*/[^\s]*""")
        val chmodAbsolute = Regex("""\b(chmod|chown)\s+.*\s+/[^\s]*""")
        if (rmAbsolute.containsMatchIn(normalized)) return "rm -rf /"
        if (chmodAbsolute.containsMatchIn(normalized)) return "chmod 777 /"
        return expanded
    }

    private fun runRoot(session: String, argv: List<String>, out: BufferedOutputStream): Int {
        val command = argv.joinToString(" ") { shellQuote(it) }
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        rootProcesses[session] = process
        val active = AtomicBoolean(true)
        val reader = Thread({
            try {
                val buffer = ByteArray(8192)
                process.inputStream.use { stream ->
                    while (true) {
                        val read = stream.read(buffer)
                        if (read <= 0) break
                        if (!active.get()) break
                        synchronized(out) {
                            out.write(buffer, 0, read)
                            out.flush()
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }, "lldroid-priv-root-${session.take(16)}").apply {
            isDaemon = true
            start()
        }
        return try {
            val finished = process.waitFor(MAX_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                active.set(false)
                runCatching { ProcessTree.killTree(process.pid().toInt()) }
                process.destroyForcibly()
                reader.join(2_000)
                writeText(out, "\ntimed out after ${MAX_TIMEOUT_MS / 1000}s\n")
                124
            } else {
                val exit = process.exitValue()
                reader.join(2_000)
                active.set(false)
                exit
            }
        } finally {
            active.set(false)
            rootProcesses.remove(session, process)
            if (process.isAlive) {
                runCatching { ProcessTree.killTree(process.pid().toInt()) }
                process.destroyForcibly()
            }
            runCatching { process.inputStream.close() }
        }
    }

    private fun runShizuku(session: String, argv: List<String>, out: BufferedOutputStream): Int {
        val command = argv.joinToString(" ") { shellQuote(it) }
        shizukuSession = session
        return try {
            val result = ShizukuBridge.execStream(command, "/", MAX_TIMEOUT_MS) { chunk, _ ->
                try {
                    synchronized(out) {
                        out.write(chunk.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                } catch (_: Throwable) {
                }
            }
            result ?: 126
        } finally {
            if (shizukuSession == session) shizukuSession = null
        }
    }

    private fun audit(session: String, argv: List<String>, exit: Int) {
        synchronized(auditLock) {
            try {
                val file = DebianPaths.bridgeAudit
                if (file.length() > AUDIT_LIMIT) file.writeText("")
                val ts = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
                file.appendText(
                    "$ts session=$session exit=$exit cmd=${argv.joinToString(" ").take(500)}\n",
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun readNul(input: InputStream): String? {
        val bytes = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (bytes.size() == 0) return null
                throw EOFException("unterminated field")
            }
            if (b == 0) return bytes.toString(Charsets.UTF_8.name())
            if (bytes.size() >= MAX_FIELD) throw IllegalArgumentException("field too long")
            bytes.write(b)
        }
    }

    private fun writeText(out: BufferedOutputStream, text: String) {
        synchronized(out) {
            out.write(text.toByteArray(Charsets.UTF_8))
            out.flush()
        }
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
