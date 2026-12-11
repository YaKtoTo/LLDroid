package com.lldroid.agent

import android.content.Context
import android.util.Log
import com.lldroid.agent.debian.DebianPaths
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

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

    private val random = SecureRandom()
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lldroid-priv-bridge").apply { isDaemon = true }
    }
    private val rootProcesses = ConcurrentHashMap<String, Process>()

    @Volatile private var endpoint: Endpoint? = null
    @Volatile private var server: ServerSocket? = null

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
            executor.execute { acceptLoop(socket) }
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
    }

    fun cancel(sessionId: String) {
        rootProcesses.remove(sessionId)?.destroyForcibly()
        ShizukuBridge.cancel()
    }

    private fun acceptLoop(socket: ServerSocket) {
        while (!socket.isClosed) {
            try {
                val client = socket.accept()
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
            } catch (e: Throwable) {
                if (!socket.isClosed) Log.w("LLDroid", "privilege bridge accept: ${e.message}")
            }
        }
    }

    private fun handle(socket: Socket) {
        socket.soTimeout = 30_000
        val input = BufferedInputStream(socket.getInputStream())
        val token = readNul(input) ?: return
        val nonce = readNul(input) ?: return
        val session = readNul(input) ?: return
        val argcText = readNul(input) ?: return
        val argc = argcText.toIntOrNull() ?: return
        if (argc <= 0 || argc > MAX_ARGS) return
        val argv = ArrayList<String>(argc)
        repeat(argc) {
            argv += readNul(input) ?: return
        }

        val expected = endpoint?.token ?: return
        if (!MessageDigest.isEqual(token.toByteArray(), expected.toByteArray())) {
            Log.w("LLDroid", "privilege bridge: bad token")
            return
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
            val policy = argv.joinToString(" ")
            if (ActionExecutor.isBridgeBlocked(policy)) {
                writeText(out, "lldroid-priv: blocked by policy: ${argv.firstOrNull()}\n")
                return
            }

            if (SettingsManager.useRoot && ActionExecutor.rootAvailable()) {
                exit = runRoot(session, argv, out)
            } else if (SettingsManager.useShizuku && ShizukuBridge.granted()) {
                exit = runShizuku(argv, out)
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

    private fun runRoot(session: String, argv: List<String>, out: BufferedOutputStream): Int {
        val command = argv.joinToString(" ") { shellQuote(it) }
        val process = ProcessBuilder("su", "-c", command)
            .redirectErrorStream(true)
            .start()
        rootProcesses[session] = process
        return try {
            val buffer = ByteArray(8192)
            val stream = process.inputStream
            while (true) {
                val read = stream.read(buffer)
                if (read <= 0) break
                out.write(buffer, 0, read)
                out.flush()
            }
            val finished = process.waitFor(MAX_TIMEOUT_MS, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (!finished) {
                process.destroyForcibly()
                writeText(out, "\ntimed out after ${MAX_TIMEOUT_MS / 1000}s\n")
                124
            } else {
                process.exitValue()
            }
        } finally {
            rootProcesses.remove(session)
            if (process.isAlive) process.destroyForcibly()
        }
    }

    private fun runShizuku(argv: List<String>, out: BufferedOutputStream): Int {
        val command = argv.joinToString(" ") { shellQuote(it) }
        val result = ShizukuBridge.execStream(command, "/", MAX_TIMEOUT_MS) { chunk, _ ->
            try {
                out.write(chunk.toByteArray(Charsets.UTF_8))
                out.flush()
            } catch (_: Throwable) {
            }
        }
        return result ?: 126
    }

    private fun audit(session: String, argv: List<String>, exit: Int) {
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
        out.write(text.toByteArray(Charsets.UTF_8))
        out.flush()
    }

    private fun shellQuote(value: String): String =
        "'" + value.replace("'", "'\\''") + "'"
}
