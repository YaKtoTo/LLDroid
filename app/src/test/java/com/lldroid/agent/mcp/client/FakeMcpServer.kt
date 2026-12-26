package com.lldroid.agent.mcp.client

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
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

/** Локальный fake MCP HTTP/SSE сервер для JVM-тестов (com.sun.net.httpserver). */
class FakeMcpServer(
    private val handler: (RecordedMcpRequest, HttpExchange) -> Unit,
) : AutoCloseable {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private val executor: ExecutorService = Executors.newCachedThreadPool()
    val requests = CopyOnWriteArrayList<RecordedMcpRequest>()

    val port: Int get() = server.address.port
    val url: String get() = "http://127.0.0.1:$port/mcp"

    init {
        server.executor = executor
        server.createContext("/mcp") { exchange ->
            try {
                val body = exchange.requestBody?.readBytes()?.toString(Charsets.UTF_8).orEmpty()
                val headers = mutableMapOf<String, String>()
                for ((key, values) in exchange.requestHeaders) {
                    if (values.isNotEmpty()) headers[key] = values.joinToString(", ")
                }
                val recorded = RecordedMcpRequest(
                    method = exchange.requestMethod,
                    path = exchange.requestURI.path,
                    headers = headers,
                    body = body,
                )
                requests.add(recorded)
                handler(recorded, exchange)
            } catch (_: Throwable) {
                runCatching { exchange.sendResponseHeaders(500, -1) }
            } finally {
                runCatching { exchange.close() }
            }
        }
        server.start()
    }

    fun requestsFor(method: String): List<RecordedMcpRequest> = requests.filter { it.method == method }

    override fun close() {
        server.stop(0)
        executor.shutdownNow()
    }
}

fun HttpExchange.replyJson(
    status: Int,
    body: String,
    headers: Map<String, String> = emptyMap(),
) {
    val bytes = body.toByteArray(Charsets.UTF_8)
    responseHeaders.set("Content-Type", "application/json; charset=utf-8")
    for ((key, value) in headers) responseHeaders.set(key, value)
    sendResponseHeaders(status, bytes.size.toLong())
    responseBody.write(bytes)
    responseBody.flush()
}

fun HttpExchange.replyEmpty(
    status: Int,
    headers: Map<String, String> = emptyMap(),
) {
    for ((key, value) in headers) responseHeaders.set(key, value)
    sendResponseHeaders(status, -1)
}

/** Отдаёт SSE-поток; [chunks] пишутся и сбрасываются по очереди (имитация стрима). */
fun HttpExchange.replySse(
    chunks: List<String>,
    headers: Map<String, String> = emptyMap(),
) {
    responseHeaders.set("Content-Type", "text/event-stream; charset=utf-8")
    responseHeaders.set("Cache-Control", "no-cache")
    for ((key, value) in headers) responseHeaders.set(key, value)
    sendResponseHeaders(200, 0)
    for (chunk in chunks) {
        responseBody.write(chunk.toByteArray(Charsets.UTF_8))
        responseBody.flush()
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
