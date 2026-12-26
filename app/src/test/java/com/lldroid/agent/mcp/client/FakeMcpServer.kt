package com.lldroid.agent.mcp.client

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class RecordedMcpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String,
) {
    fun json(): org.json.JSONObject = org.json.JSONObject(body)

    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

/**
 * Минимальный HTTP/1.1 сервер на ServerSocket для JVM-тестов MCP-клиента.
 * Каждый ответ закрывает соединение (`Connection: close`), чтобы не зависеть
 * от keep-alive и от модуля `jdk.httpserver`, которого нет в Android unit-test
 * classpath.
 */
class FakeMcpServer(
    private val handler: (RecordedMcpRequest, FakeExchange) -> Unit,
) : AutoCloseable {
    private val serverSocket: ServerSocket =
        ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val executor: ExecutorService = Executors.newCachedThreadPool()
    private val closed = java.util.concurrent.atomic.AtomicBoolean(false)
    val requests = CopyOnWriteArrayList<RecordedMcpRequest>()

    val port: Int get() = serverSocket.localPort
    val url: String get() = "http://127.0.0.1:$port/mcp"

    init {
        executor.execute {
            while (!closed.get()) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: Exception) {
                    if (closed.get()) break else continue
                }
                executor.execute { handleConnection(socket) }
            }
        }
    }

    private fun handleConnection(socket: Socket) {
        var exchange: FakeExchange? = null
        try {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(' ')
            if (parts.size < 3) return
            val method = parts[0]
            val path = parts[1].substringBefore('?')
            val headers = LinkedHashMap<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val colon = line.indexOf(':')
                if (colon <= 0) continue
                val name = line.substring(0, colon).trim()
                val value = line.substring(colon + 1).trim()
                val old = headers[name]
                headers[name] = if (old == null) value else "$old, $value"
            }
            val bodyBytes = readBody(input, headers)
            if (headers.entries.any {
                    it.key.equals("Expect", ignoreCase = true) &&
                        it.value.equals("100-continue", ignoreCase = true)
                }
            ) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
                output.flush()
            }
            val recorded = RecordedMcpRequest(
                method = method,
                path = path,
                headers = headers,
                body = bodyBytes.toString(Charsets.UTF_8),
            )
            requests.add(recorded)
            val ex = FakeExchange(output)
            exchange = ex
            handler(recorded, ex)
            if (!ex.responded) ex.replyEmpty(500)
            output.flush()
        } catch (_: Throwable) {
            runCatching { exchange?.replyEmpty(500) }
        } finally {
            runCatching { socket.close() }
        }
    }

    private fun readBody(input: BufferedInputStream, headers: Map<String, String>): ByteArray {
        fun header(name: String): String? =
            headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value

        val transferEncoding = header("Transfer-Encoding").orEmpty()
        if (transferEncoding.contains("chunked", ignoreCase = true)) {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLine(input) ?: break
                val size = sizeLine.substringBefore(';').trim().toIntOrNull(16) ?: break
                if (size == 0) {
                    while (true) {
                        val trailer = readLine(input) ?: break
                        if (trailer.isEmpty()) break
                    }
                    break
                }
                val chunk = ByteArray(size)
                var read = 0
                while (read < size) {
                    val n = input.read(chunk, read, size - read)
                    if (n < 0) break
                    read += n
                }
                out.write(chunk, 0, read)
                readLine(input)
            }
            return out.toByteArray()
        }
        val length = header("Content-Length")?.trim()?.toIntOrNull() ?: 0
        if (length <= 0) return ByteArray(0)
        val bytes = ByteArray(length)
        var read = 0
        while (read < length) {
            val n = input.read(bytes, read, length - read)
            if (n < 0) break
            read += n
        }
        return if (read == length) bytes else bytes.copyOf(read)
    }

    private fun readLine(input: BufferedInputStream): String? {
        val out = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (out.size() == 0) null else out.toString(Charsets.ISO_8859_1.name())
            if (b == '\n'.code) break
            if (b != '\r'.code) out.write(b)
        }
        return out.toString(Charsets.ISO_8859_1.name())
    }

    fun requestsFor(method: String): List<RecordedMcpRequest> = requests.filter { it.method == method }

    override fun close() {
        closed.set(true)
        runCatching { serverSocket.close() }
        executor.shutdownNow()
    }
}

class FakeExchange(private val output: OutputStream) {
    var responded: Boolean = false
        private set

    fun replyJson(
        status: Int,
        body: String,
        headers: Map<String, String> = emptyMap(),
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val all = LinkedHashMap<String, String>()
        all["Content-Type"] = "application/json; charset=utf-8"
        all.putAll(headers)
        writeHead(status, bytes.size, all)
        output.write(bytes)
        output.flush()
    }

    fun replyEmpty(
        status: Int,
        headers: Map<String, String> = emptyMap(),
    ) {
        writeHead(status, 0, headers)
        output.flush()
    }

    /** Отдаёт SSE-поток; [chunks] пишутся и сбрасываются по очереди (имитация стрима). */
    fun replySse(
        chunks: List<String>,
        headers: Map<String, String> = emptyMap(),
    ) {
        val all = LinkedHashMap<String, String>()
        all["Content-Type"] = "text/event-stream; charset=utf-8"
        all["Cache-Control"] = "no-cache"
        all.putAll(headers)
        writeHead(200, null, all)
        for (chunk in chunks) {
            output.write(chunk.toByteArray(Charsets.UTF_8))
            output.flush()
        }
    }

    private fun writeHead(status: Int, contentLength: Int?, headers: Map<String, String>) {
        val reason = when (status) {
            200 -> "OK"
            202 -> "Accepted"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            500 -> "Internal Server Error"
            503 -> "Service Unavailable"
            else -> "Status"
        }
        val sb = StringBuilder()
        sb.append("HTTP/1.1 ").append(status).append(' ').append(reason).append("\r\n")
        for ((key, value) in headers) {
            if (key.equals("Content-Length", ignoreCase = true) ||
                key.equals("Connection", ignoreCase = true)
            ) {
                continue
            }
            sb.append(key).append(": ").append(value).append("\r\n")
        }
        if (contentLength != null) {
            sb.append("Content-Length: ").append(contentLength).append("\r\n")
        }
        sb.append("Connection: close\r\n\r\n")
        output.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
        responded = true
    }
}

fun rpcResult(id: Any?, result: org.json.JSONObject): String =
    org.json.JSONObject()
        .put("jsonrpc", "2.0")
        .put("id", id)
        .put("result", result)
        .toString()

fun rpcError(id: Any?, code: Int, message: String): String =
    org.json.JSONObject()
        .put("jsonrpc", "2.0")
        .put("id", id)
        .put("error", org.json.JSONObject().put("code", code).put("message", message))
        .toString()
