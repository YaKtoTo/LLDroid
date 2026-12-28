package com.lldroid.agent.mcp

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

data class McpHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String> = emptyMap(),
    val body: String = "",
) {
    fun header(name: String): String? =
        headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
}

data class McpHttpResponse(
    val status: Int,
    val body: String,
    val contentType: String = "application/json; charset=utf-8",
    val headers: Map<String, String> = emptyMap(),
)

/**
 * HTTP-маршрутизатор MCP-сервера и статуса:
 * GET /health (без auth), GET /run, /daemon, /status, /doctor, POST /mcp.
 */
class McpHttpHandler(
    private val server: McpServer,
    private val statusService: McpStatusService,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun handle(request: McpHttpRequest): McpHttpResponse {
        val path = request.path.substringBefore('?')
        val method = request.method.uppercase()
        if (path == "/health") {
            if (method != "GET") return methodNotAllowed("GET")
            return json(200, statusService.health())
        }
        if (path !in KNOWN_PATHS) {
            return json(
                404,
                McpJson.failure(
                    code = McpErrorCodes.CODE_NOT_FOUND,
                    reason = "Unknown endpoint: $path",
                    hint = "Use /health, /status, /run, /daemon, /doctor or POST /mcp.",
                ),
            )
        }
        val token = bearerToken(request)
        if (!server.policy.authorize(token)) {
            return json(
                401,
                McpJson.failure(
                    code = McpErrorCodes.CODE_UNAUTHORIZED,
                    reason = "Authentication required or token is invalid",
                    hint = "Send Authorization: Bearer <token> or X-LLDroid-Token.",
                ),
                mapOf("WWW-Authenticate" to "Bearer"),
            )
        }
        return when (path) {
            "/status" -> if (method == "GET") json(200, statusService.status()) else methodNotAllowed("GET")
            "/run" -> if (method == "GET") json(200, statusService.runStatus()) else methodNotAllowed("GET")
            "/daemon" -> if (method == "GET") json(200, statusService.daemonStatus()) else methodNotAllowed("GET")
            "/doctor" -> if (method == "GET") json(200, statusService.doctor()) else methodNotAllowed("GET")
            "/mcp" -> if (method == "POST") handleMcp(request, token) else methodNotAllowed("POST")
            else -> json(404, McpJson.failure(McpErrorCodes.CODE_NOT_FOUND, "Unknown endpoint"))
        }
    }

    private suspend fun handleMcp(request: McpHttpRequest, token: String?): McpHttpResponse {
        val byteSize = request.body.toByteArray(Charsets.UTF_8).size
        if (byteSize > server.config.maxRequestBytes) {
            return json(
                413,
                McpJson.failure(
                    code = McpErrorCodes.CODE_INVALID_REQUEST,
                    reason = "Request exceeds ${server.config.maxRequestBytes} bytes",
                    hint = "Send smaller arguments or fewer nodes.",
                ),
            )
        }
        val response = server.handle(request.body, token)
            ?: return McpHttpResponse(202, "")
        return json(200, response)
    }

    private fun json(
        status: Int,
        body: JSONObject,
        headers: Map<String, String> = emptyMap(),
    ): McpHttpResponse = McpHttpResponse(
        status = status,
        body = body.toString(),
        headers = headers + mapOf("X-LLDroid-Time" to clock().toString()),
    )

    private fun methodNotAllowed(allow: String): McpHttpResponse =
        json(
            405,
            McpJson.failure(
                code = "METHOD_NOT_ALLOWED",
                reason = "Method not allowed for this endpoint",
                hint = "Use $allow.",
            ),
            mapOf("Allow" to allow),
        )

    private fun bearerToken(request: McpHttpRequest): String? {
        val authorization = request.header("authorization")?.trim()
        if (!authorization.isNullOrEmpty()) {
            if (authorization.startsWith("Bearer ", ignoreCase = true)) {
                return authorization.substring(7).trim()
            }
            return authorization
        }
        return request.header("x-lldroid-token")?.trim()?.takeIf { it.isNotEmpty() }
    }

    companion object {
        private val KNOWN_PATHS = setOf("/status", "/run", "/daemon", "/doctor", "/mcp")
    }
}

/**
 * Минимальный HTTP/1.1 сервер на loopback для `/mcp` и JSON-статуса.
 * По умолчанию слушает только 127.0.0.1 на эфемерном или заданном порту.
 */
class McpHttpServer(
    private val handler: McpHttpHandler,
    private val host: String = "127.0.0.1",
    private val requestedPort: Int = 0,
    private val maxBodyBytes: Int = McpProtocol.MAX_REQUEST_BYTES,
    private val socketTimeoutMs: Int = 10_000,
) : Closeable {
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var acceptThread: Thread? = null

    @Volatile
    private var running: Boolean = false

    @Volatile
    private var workers: ThreadPoolExecutor? = null

    private val activeClients = ConcurrentHashMap.newKeySet<Socket>()

    val port: Int get() = serverSocket?.localPort ?: -1

    @Synchronized
    fun start(): Int {
        if (running) return port
        val socket = ServerSocket()
        socket.reuseAddress = true
        socket.bind(InetSocketAddress(host, requestedPort), 16)
        serverSocket = socket
        running = true
        workers = ThreadPoolExecutor(
            MAX_WORKERS,
            MAX_WORKERS,
            60L,
            TimeUnit.SECONDS,
            LinkedBlockingQueue(RESULT_QUEUE_CAPACITY),
            { runnable ->
                Thread(runnable, "lldroid-mcp-http-client").apply { isDaemon = true }
            },
        )
        val thread = Thread({ acceptLoop(socket) }, "lldroid-mcp-http")
        thread.isDaemon = true
        acceptThread = thread
        thread.start()
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        running = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
        val thread = acceptThread
        acceptThread = null
        if (thread != null && thread !== Thread.currentThread()) {
            try {
                thread.join(1000)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        val clients = activeClients.toList()
        activeClients.clear()
        for (client in clients) {
            try {
                client.close()
            } catch (_: Exception) {
            }
        }
        val pool = workers
        workers = null
        pool?.shutdownNow()
        try {
            pool?.awaitTermination(1000, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
    }

    override fun close() = stop()

    private fun acceptLoop(socket: ServerSocket) {
        val pool = workers
        while (running && !socket.isClosed) {
            val client = try {
                socket.accept()
            } catch (_: Exception) {
                if (!running) break
                continue
            }
            val currentPool = workers ?: pool
            try {
                if (currentPool == null || !running) {
                    try {
                        client.close()
                    } catch (_: Exception) {
                    }
                    break
                }
                currentPool.execute { handleClient(client) }
            } catch (_: RejectedExecutionException) {
                try {
                    client.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun handleClient(client: Socket) {
        if (!running) {
            try {
                client.close()
            } catch (_: Exception) {
            }
            return
        }
        activeClients.add(client)
        try {
            client.use { socket ->
                try {
                    socket.soTimeout = socketTimeoutMs
                    val input = BufferedInputStream(socket.getInputStream())
                    val output = BufferedOutputStream(socket.getOutputStream())
                    val request = try {
                        readRequest(input)
                    } catch (e: BodyTooLargeException) {
                        writeResponse(
                            output,
                            jsonResponse(
                                413,
                                McpJson.failure(
                                    code = McpErrorCodes.CODE_INVALID_REQUEST,
                                    reason = "Request body exceeds $maxBodyBytes bytes",
                                    hint = "Use smaller arguments.",
                                ),
                            ),
                        )
                        return@use
                    } catch (e: BadRequestException) {
                        writeResponse(
                            output,
                            jsonResponse(
                                400,
                                McpJson.failure(
                                    code = McpErrorCodes.CODE_INVALID_REQUEST,
                                    reason = e.message ?: "Bad request",
                                    hint = "Send a valid HTTP/1.1 request.",
                                ),
                            ),
                        )
                        return@use
                    }
                    val response = try {
                        runBlocking { handler.handle(request) }
                    } catch (e: Exception) {
                        jsonResponse(
                            500,
                            McpJson.failure(
                                code = McpErrorCodes.CODE_INTERNAL,
                                reason = e.message ?: "Internal error",
                                hint = "Check the server logs.",
                            ),
                        )
                    }
                    writeResponse(output, response)
                } catch (_: Exception) {
                    // Клиент отключился или сокет закрыт при остановке сервера.
                }
            }
        } finally {
            activeClients.remove(client)
        }
    }

    private fun readRequest(input: InputStream): McpHttpRequest {
        val requestLine = readLine(input, 8192) ?: throw BadRequestException("Empty request")
        if (requestLine.isBlank()) throw BadRequestException("Empty request line")
        val parts = requestLine.split(' ')
        if (parts.size < 3) throw BadRequestException("Malformed request line")
        val method = parts[0].uppercase()
        val target = parts[1]
        val headers = LinkedHashMap<String, String>()
        var headerBytes = 0
        while (true) {
            val line = readLine(input, 8192) ?: throw BadRequestException("Unterminated headers")
            if (line.isEmpty()) break
            headerBytes += line.length
            if (headerBytes > 64 * 1024) throw BadRequestException("Headers too large")
            val separator = line.indexOf(':')
            if (separator <= 0) throw BadRequestException("Malformed header")
            val name = line.substring(0, separator).trim().lowercase()
            val value = line.substring(separator + 1).trim()
            headers[name] = value
        }
        val transferEncoding = headers["transfer-encoding"]
        val chunked = transferEncoding?.contains("chunked", ignoreCase = true) == true
        val body = if (chunked) {
            readChunkedBody(input)
        } else {
            val contentLength = headers["content-length"]?.let { raw ->
                raw.toIntOrNull() ?: throw BadRequestException("Invalid Content-Length")
            } ?: 0
            if (contentLength < 0) throw BadRequestException("Invalid Content-Length")
            if (contentLength > maxBodyBytes) throw BodyTooLargeException()
            if (contentLength == 0) {
                ""
            } else {
                val bytes = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(bytes, read, contentLength - read)
                    if (n < 0) throw BadRequestException("Body shorter than Content-Length")
                    read += n
                }
                String(bytes, StandardCharsets.UTF_8)
            }
        }
        val path = if (target.startsWith("http://") || target.startsWith("https://")) {
            val schemeEnd = target.indexOf("://") + 3
            val slash = target.indexOf('/', schemeEnd)
            if (slash < 0) "/" else target.substring(slash)
        } else {
            target
        }
        return McpHttpRequest(method = method, path = path, headers = headers, body = body)
    }

    private fun readLine(input: InputStream, maxLength: Int): String? {
        val bytes = ArrayList<Byte>()
        var sawAny = false
        while (true) {
            val b = input.read()
            if (b < 0) {
                if (!sawAny) return null
                break
            }
            sawAny = true
            if (b == '\n'.code) break
            if (b == '\r'.code) continue
            if (bytes.size >= maxLength) throw BadRequestException("Line too long")
            bytes.add(b.toByte())
        }
        val array = ByteArray(bytes.size)
        for (i in bytes.indices) array[i] = bytes[i]
        return String(array, StandardCharsets.UTF_8)
    }

    private fun readChunkedBody(input: InputStream): String {
        val out = ByteArrayOutputStream()
        while (true) {
            val line = readLine(input, 1024) ?: throw BadRequestException("Malformed chunked body")
            val sizeText = line.substringBefore(';').trim()
            val size = sizeText.toLongOrNull(16)
                ?: throw BadRequestException("Invalid chunk size")
            if (size < 0 || size > maxBodyBytes.toLong() || out.size().toLong() + size > maxBodyBytes.toLong()) {
                throw BodyTooLargeException()
            }
            if (size == 0L) {
                while (true) {
                    val trailer = readLine(input, 8192)
                        ?: throw BadRequestException("Unterminated chunked trailers")
                    if (trailer.isEmpty()) break
                }
                break
            }
            val chunk = ByteArray(size.toInt())
            var read = 0
            while (read < chunk.size) {
                val n = input.read(chunk, read, chunk.size - read)
                if (n < 0) throw BadRequestException("Truncated chunked body")
                read += n
            }
            out.write(chunk)
            val terminator = readLine(input, 4)
            if (terminator == null || terminator.isNotEmpty()) {
                throw BadRequestException("Malformed chunk terminator")
            }
        }
        return String(out.toByteArray(), StandardCharsets.UTF_8)
    }

    private fun writeResponse(output: OutputStream, response: McpHttpResponse) {
        val bodyBytes = response.body.toByteArray(StandardCharsets.UTF_8)
        val builder = StringBuilder()
        builder.append("HTTP/1.1 ").append(response.status).append(' ')
        builder.append(reasonPhrase(response.status)).append("\r\n")
        builder.append("Content-Type: ").append(response.contentType).append("\r\n")
        builder.append("Content-Length: ").append(bodyBytes.size).append("\r\n")
        builder.append("Cache-Control: no-store\r\n")
        builder.append("Connection: close\r\n")
        for ((name, value) in response.headers) {
            builder.append(name).append(": ").append(value).append("\r\n")
        }
        builder.append("\r\n")
        output.write(builder.toString().toByteArray(StandardCharsets.ISO_8859_1))
        output.write(bodyBytes)
        output.flush()
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        500 -> "Internal Server Error"
        else -> "OK"
    }

    private fun jsonResponse(status: Int, body: JSONObject): McpHttpResponse =
        McpHttpResponse(status = status, body = body.toString())

    private class BodyTooLargeException : RuntimeException()

    private class BadRequestException(message: String) : RuntimeException(message)

    private companion object {
        const val MAX_WORKERS = 8
        const val RESULT_QUEUE_CAPACITY = 64
    }
}
