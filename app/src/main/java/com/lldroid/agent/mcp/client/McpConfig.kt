package com.lldroid.agent.mcp.client

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Конфигурация одного MCP-сервера (Streamable HTTP).
 *
 * [name] — уникальный идентификатор сервера (используется в `mcp_call`),
 * [displayName] — человекочитаемое имя для UI.
 *
 * Секреты ([headers] с чувствительными именами, [authToken]) никогда не
 * попадают в [toString], [redactedJson] и UI-модели.
 */
data class McpServerConfig(
    val name: String,
    val url: String,
    val displayName: String = name,
    val headers: Map<String, String> = emptyMap(),
    /** Bearer-токен; уходит заголовком Authorization, если он не задан в [headers]. */
    val authToken: String? = null,
    val enabled: Boolean = true,
    /** Пустой список = все инструменты сервера; `*` также означает все. */
    val allowedTools: List<String> = emptyList(),
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val maxRetries: Int = DEFAULT_MAX_RETRIES,
    val protocolVersion: String = McpProtocol.VERSION_2025_06_18,
) {
    fun isToolAllowed(toolName: String): Boolean {
        if (allowedTools.isEmpty()) return true
        return allowedTools.any { pattern -> pattern == "*" || pattern == toolName }
    }

    fun hasAuthorization(): Boolean = !authToken.isNullOrBlank() || headers.keys.any {
        it.equals("Authorization", ignoreCase = true)
    }

    /** Копия заголовков, где значения секретных заголовков заменены на `***`. */
    fun redactedHeaders(): Map<String, String> = headers.mapValues { (key, value) ->
        if (McpRedaction.isSensitiveHeader(key)) McpRedaction.MASK else value
    }

    /** Безопасное для логов представление (без секретов). */
    fun redactedJson(): JSONObject = toJson(includeSecrets = false)

    override fun toString(): String =
        "McpServerConfig(name=$name, url=${McpRedaction.redactUrl(url)}, enabled=$enabled, " +
            "headers=${redactedHeaders()}, authToken=${if (authToken.isNullOrBlank()) "null" else McpRedaction.MASK}, " +
            "allowedTools=$allowedTools, timeoutMs=$timeoutMs, maxRetries=$maxRetries)"

    fun toJson(includeSecrets: Boolean = true): JSONObject {
        val obj = JSONObject()
        obj.put("name", name)
        obj.put("displayName", displayName)
        obj.put("url", if (includeSecrets) url else McpRedaction.redactUrl(url))
        val headersObj = JSONObject()
        for ((key, value) in headers) {
            if (!includeSecrets && McpRedaction.isSensitiveHeader(key)) {
                headersObj.put(key, McpRedaction.MASK)
            } else {
                headersObj.put(key, value)
            }
        }
        obj.put("headers", headersObj)
        if (includeSecrets) {
            if (authToken.isNullOrEmpty()) obj.put("authToken", JSONObject.NULL) else obj.put("authToken", authToken)
        } else {
            obj.put("authToken", if (authToken.isNullOrBlank()) JSONObject.NULL else McpRedaction.MASK)
        }
        obj.put("enabled", enabled)
        obj.put("allowedTools", JSONArray(allowedTools))
        obj.put("timeoutMs", timeoutMs)
        obj.put("maxRetries", maxRetries)
        obj.put("protocolVersion", protocolVersion)
        return obj
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
        const val MIN_TIMEOUT_MS = 100L
        const val MAX_TIMEOUT_MS = 600_000L
        const val DEFAULT_MAX_RETRIES = 2
        const val MAX_RETRIES_LIMIT = 5

        fun fromJson(obj: JSONObject, path: String = "server"): McpServerConfig {
            val issues = McpConfigValidator.validateJsonObject(obj, path)
            if (issues.isNotEmpty()) {
                val first = issues.first()
                throw McpConfigException(first.code, "${first.field}: ${first.message}")
            }
            val headers = linkedMapOf<String, String>()
            val headersObj = obj.optJSONObject("headers")
            if (headersObj != null) {
                for (key in headersObj.keys()) {
                    headers[key] = headersObj.strSafe(key, "")
                }
            }
            val authRaw = if (obj.has("authToken") && !obj.isNull("authToken")) obj.strSafe("authToken", "") else null
            val allowed = mutableListOf<String>()
            val allowedArray = obj.optJSONArray("allowedTools")
            if (allowedArray != null) {
                for (i in 0 until allowedArray.length()) {
                    val value = if (allowedArray.isNull(i)) "" else allowedArray.optString(i, "").trim()
                    if (value.isNotEmpty()) allowed.add(value)
                }
            }
            val name = obj.strSafe("name", "").trim()
            return McpServerConfig(
                name = name,
                url = obj.strSafe("url", "").trim(),
                displayName = obj.strSafe("displayName", "").trim().ifEmpty { name },
                headers = headers,
                authToken = authRaw?.trim()?.ifEmpty { null },
                enabled = obj.optBoolean("enabled", true),
                allowedTools = allowed,
                timeoutMs = obj.optLong("timeoutMs", DEFAULT_TIMEOUT_MS),
                maxRetries = obj.optInt("maxRetries", DEFAULT_MAX_RETRIES),
                protocolVersion = obj.strSafe("protocolVersion", McpProtocol.VERSION_2025_06_18)
                    .trim()
                    .ifEmpty { McpProtocol.VERSION_2025_06_18 },
            )
        }
    }
}

/** Редактирование секретов для логов, ошибок и UI. */
object McpRedaction {
    const val MASK = "***"

    private val SENSITIVE_HEADER_PARTS = listOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "token",
        "secret",
        "password",
        "passwd",
        "api-key",
        "apikey",
        "x-api-key",
        "credential",
        "auth",
        "authentication",
        "signature",
    )

    fun isSensitiveHeader(name: String): Boolean {
        val lower = name.trim().lowercase()
        if (lower == "key" || lower.endsWith("-key") || lower.endsWith("_key")) return true
        return SENSITIVE_HEADER_PARTS.any { lower.contains(it) }
    }

    /** Убирает userinfo и значения query-параметров, чтобы в логах не было токенов. */
    fun redactUrl(url: String): String {
        val parsed = url.toHttpUrlOrNull()
        if (parsed == null) {
            val base = url.substringBefore('?').substringBefore('#')
            val schemeEnd = base.indexOf("://")
            if (schemeEnd < 0) return base
            val rest = base.substring(schemeEnd + 3)
            val at = rest.lastIndexOf('@')
            return if (at >= 0) base.substring(0, schemeEnd + 3) + rest.substring(at + 1) else base
        }
        val builder = parsed.newBuilder().username("").password("")
        if (parsed.querySize > 0) {
            val names = parsed.queryParameterNames.toList()
            for (name in names) builder.removeAllQueryParameters(name)
            for (name in names) builder.addQueryParameter(name, MASK)
        }
        builder.fragment(if (parsed.fragment != null) MASK else null)
        return builder.build().toString()
    }
}

data class McpConfigIssue(
    val code: String,
    val field: String,
    val message: String,
)

class McpConfigException(
    val code: String,
    message: String,
) : Exception(message)

object McpConfigValidator {
    private val NAME_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    private val HEADER_NAME_REGEX = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")

    fun validate(server: McpServerConfig): List<McpConfigIssue> =
        validateValues(
            name = server.name,
            url = server.url,
            headers = server.headers,
            authToken = server.authToken,
            enabled = server.enabled,
            allowedTools = server.allowedTools,
            timeoutMs = server.timeoutMs,
            maxRetries = server.maxRetries,
            protocolVersion = server.protocolVersion,
            path = "server",
        )

    fun validateAll(servers: List<McpServerConfig>): List<McpConfigIssue> {
        val issues = mutableListOf<McpConfigIssue>()
        val seen = mutableSetOf<String>()
        servers.forEachIndexed { index, server ->
            val path = "servers[$index]"
            issues += validateValues(
                name = server.name,
                url = server.url,
                headers = server.headers,
                authToken = server.authToken,
                enabled = server.enabled,
                allowedTools = server.allowedTools,
                timeoutMs = server.timeoutMs,
                maxRetries = server.maxRetries,
                protocolVersion = server.protocolVersion,
                path = path,
            )
            val key = server.name.trim().lowercase()
            if (key.isNotEmpty() && !seen.add(key)) {
                issues += McpConfigIssue("DUPLICATE_SERVER", "$path.name", "duplicate server name '${server.name}'")
            }
        }
        return issues
    }

    fun validateJsonObject(obj: JSONObject, path: String = "server"): List<McpConfigIssue> {
        val issues = mutableListOf<McpConfigIssue>()
        val name = obj.strSafe("name", "").trim()
        val url = obj.strSafe("url", "").trim()
        if (name.isEmpty()) issues += McpConfigIssue("INVALID_NAME", "$path.name", "name is required")
        if (url.isEmpty()) issues += McpConfigIssue("INVALID_URL", "$path.url", "url is required")

        val headers = linkedMapOf<String, String>()
        val headersValue = obj.opt("headers")
        if (headersValue != null && headersValue != JSONObject.NULL && headersValue !is JSONObject) {
            issues += McpConfigIssue("INVALID_HEADERS", "$path.headers", "headers must be an object")
        } else if (headersValue is JSONObject) {
            for (key in headersValue.keys()) headers[key] = headersValue.strSafe(key, "")
        }
        val authRaw = when {
            !obj.has("authToken") || obj.isNull("authToken") -> null
            obj.opt("authToken") is String -> obj.strSafe("authToken", "")
            else -> {
                issues += McpConfigIssue("INVALID_AUTH", "$path.authToken", "authToken must be a string or null")
                null
            }
        }
        val allowed = mutableListOf<String>()
        val allowedRaw = obj.opt("allowedTools")
        if (allowedRaw != null && allowedRaw != JSONObject.NULL && allowedRaw !is JSONArray) {
            issues += McpConfigIssue("INVALID_ALLOW_LIST", "$path.allowedTools", "allowedTools must be an array")
        } else if (allowedRaw is JSONArray) {
            for (i in 0 until allowedRaw.length()) {
                val item = allowedRaw.opt(i)
                if (item !is String) {
                    issues += McpConfigIssue("INVALID_ALLOW_LIST", "$path.allowedTools[$i]", "tool name must be a string")
                } else {
                    allowed += item
                }
            }
        }
        if (obj.has("enabled") && obj.opt("enabled") != JSONObject.NULL && obj.opt("enabled") !is Boolean) {
            issues += McpConfigIssue("INVALID_ENABLED", "$path.enabled", "enabled must be a boolean")
        }
        val timeoutRaw = obj.opt("timeoutMs")
        val timeoutMs = when {
            timeoutRaw == null || timeoutRaw == JSONObject.NULL -> McpServerConfig.DEFAULT_TIMEOUT_MS
            timeoutRaw is Number -> timeoutRaw.toLong()
            else -> {
                issues += McpConfigIssue("INVALID_TIMEOUT", "$path.timeoutMs", "timeoutMs must be a number")
                McpServerConfig.DEFAULT_TIMEOUT_MS
            }
        }
        val retriesRaw = obj.opt("maxRetries")
        val retries = when {
            retriesRaw == null || retriesRaw == JSONObject.NULL -> McpServerConfig.DEFAULT_MAX_RETRIES
            retriesRaw is Number -> retriesRaw.toInt()
            else -> {
                issues += McpConfigIssue("INVALID_RETRIES", "$path.maxRetries", "maxRetries must be a number")
                McpServerConfig.DEFAULT_MAX_RETRIES
            }
        }
        val protocolRaw = obj.opt("protocolVersion")
        val protocol = when {
            protocolRaw == null || protocolRaw == JSONObject.NULL -> McpProtocol.VERSION_2025_06_18
            protocolRaw is String -> protocolRaw.trim().ifEmpty { McpProtocol.VERSION_2025_06_18 }
            else -> {
                issues += McpConfigIssue("INVALID_PROTOCOL", "$path.protocolVersion", "protocolVersion must be a string")
                McpProtocol.VERSION_2025_06_18
            }
        }
        issues += validateValues(
            name = name,
            url = url,
            headers = headers,
            authToken = authRaw,
            enabled = obj.optBoolean("enabled", true),
            allowedTools = allowed,
            timeoutMs = timeoutMs,
            maxRetries = retries,
            protocolVersion = protocol,
            path = path,
            urlAlreadyChecked = url.isEmpty(),
            nameAlreadyChecked = name.isEmpty(),
        )
        return issues
    }

    private fun validateValues(
        name: String,
        url: String,
        headers: Map<String, String>,
        authToken: String?,
        enabled: Boolean,
        allowedTools: List<String>,
        timeoutMs: Long,
        maxRetries: Int,
        protocolVersion: String,
        path: String,
        urlAlreadyChecked: Boolean = false,
        nameAlreadyChecked: Boolean = false,
    ): List<McpConfigIssue> {
        val issues = mutableListOf<McpConfigIssue>()
        val trimmedName = name.trim()
        if (!nameAlreadyChecked) {
            if (trimmedName.isEmpty()) {
                issues += McpConfigIssue("INVALID_NAME", "$path.name", "name is required")
            } else if (!NAME_REGEX.matches(trimmedName)) {
                issues += McpConfigIssue(
                    "INVALID_NAME",
                    "$path.name",
                    "name must match [A-Za-z0-9][A-Za-z0-9._-]{0,63}",
                )
            }
        }
        if (!urlAlreadyChecked) {
            val trimmedUrl = url.trim()
            if (trimmedUrl.isEmpty()) {
                issues += McpConfigIssue("INVALID_URL", "$path.url", "url is required")
            } else {
                val parsed = trimmedUrl.toHttpUrlOrNull()
                if (parsed == null || (parsed.scheme != "http" && parsed.scheme != "https")) {
                    issues += McpConfigIssue("INVALID_URL", "$path.url", "url must be an absolute http/https URL")
                } else if (parsed.scheme == "http" && parsed.host !in setOf("localhost", "127.0.0.1", "10.0.2.2", "::1", "[::1]")) {
                    issues += McpConfigIssue(
                        "INVALID_URL",
                        "$path.url",
                        "cleartext HTTP is allowed only for localhost/127.0.0.1; use HTTPS for LAN/remote MCP servers",
                    )
                }
            }
        }
        for ((key, value) in headers) {
            if (key.isBlank() || !HEADER_NAME_REGEX.matches(key)) {
                issues += McpConfigIssue("INVALID_HEADER", "$path.headers", "invalid header name '$key'")
            }
            if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) {
                issues += McpConfigIssue("INVALID_HEADER", "$path.headers.$key", "header value must not contain CR/LF/NUL")
            }
        }
        if (authToken != null && authToken.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            issues += McpConfigIssue("INVALID_AUTH", "$path.authToken", "authToken must not contain CR/LF/NUL")
        }
        if (timeoutMs < McpServerConfig.MIN_TIMEOUT_MS || timeoutMs > McpServerConfig.MAX_TIMEOUT_MS) {
            issues += McpConfigIssue(
                "INVALID_TIMEOUT",
                "$path.timeoutMs",
                "timeoutMs must be within ${McpServerConfig.MIN_TIMEOUT_MS}..${McpServerConfig.MAX_TIMEOUT_MS}",
            )
        }
        if (maxRetries < 0 || maxRetries > McpServerConfig.MAX_RETRIES_LIMIT) {
            issues += McpConfigIssue(
                "INVALID_RETRIES",
                "$path.maxRetries",
                "maxRetries must be within 0..${McpServerConfig.MAX_RETRIES_LIMIT}",
            )
        }
        if (allowedTools.any { it.isBlank() }) {
            issues += McpConfigIssue("INVALID_ALLOW_LIST", "$path.allowedTools", "tool names must not be blank")
        }
        if (protocolVersion.isBlank()) {
            issues += McpConfigIssue("INVALID_PROTOCOL", "$path.protocolVersion", "protocolVersion must not be blank")
        }
        return issues
    }
}

/** JSON-хранение конфигурации MCP-серверов; секреты не логируются в ошибках. */
object McpConfigCodec {
    private const val CONFIG_VERSION = 1

    fun encode(servers: List<McpServerConfig>, includeSecrets: Boolean = true): String {
        val root = JSONObject()
        root.put("version", CONFIG_VERSION)
        val array = JSONArray()
        for (server in servers) array.put(server.toJson(includeSecrets))
        root.put("servers", array)
        return root.toString()
    }

    /**
     * Разбирает JSON вида `{"version":1,"servers":[...]}` или просто массив серверов.
     * Пустая строка/null → пустой список. При ошибках бросает [McpConfigException]
     * без значений заголовков/токенов в тексте.
     */
    fun decode(raw: String?): List<McpServerConfig> {
        if (raw.isNullOrBlank()) return emptyList()
        val root = try {
            JSONObject(raw.trim())
        } catch (e: JSONException) {
            // Допускаем также голый массив серверов.
            try {
                val array = JSONArray(raw.trim())
                val parsed = mutableListOf<McpServerConfig>()
                for (i in 0 until array.length()) {
                    val item = array.optJSONObject(i)
                        ?: throw McpConfigException("INVALID_CONFIG", "servers[$i]: expected object")
                    parsed += McpServerConfig.fromJson(item, "servers[$i]")
                }
                val issues = McpConfigValidator.validateAll(parsed)
                if (issues.isNotEmpty()) {
                    throw McpConfigException(issues.first().code, "${issues.first().field}: ${issues.first().message}")
                }
                return parsed
            } catch (e2: JSONException) {
                throw McpConfigException("INVALID_JSON", "MCP config is not valid JSON")
            }
        }
        val serversValue = root.opt("servers")
        if (serversValue != null && serversValue !is JSONArray) {
            throw McpConfigException("INVALID_CONFIG", "servers: expected array")
        }
        val array = serversValue as? JSONArray ?: JSONArray()
        val servers = mutableListOf<McpServerConfig>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i)
                ?: throw McpConfigException("INVALID_CONFIG", "servers[$i]: expected object")
            servers += McpServerConfig.fromJson(item, "servers[$i]")
        }
        val issues = McpConfigValidator.validateAll(servers)
        if (issues.isNotEmpty()) {
            throw McpConfigException(issues.first().code, "${issues.first().field}: ${issues.first().message}")
        }
        return servers
    }

    fun decodeSafe(raw: String?): Result<List<McpServerConfig>> =
        runCatching { decode(raw) }
}
