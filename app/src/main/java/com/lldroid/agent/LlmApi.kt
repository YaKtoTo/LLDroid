package com.lldroid.agent

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

/** Модель вернула пустой контент даже после повторов (можно попробовать продолжить run). */
class EmptyResponseException(message: String) : Exception(message)

/**
 * HTTP-клиент для разных LLM-провайдеров.
 *
 * Наружу отдаёт обычный текст ответа; формат агентского JSON не меняется.
 * Поддерживаются OpenAI-совместимые API (OpenAI, DeepSeek, NVIDIA NIM),
 * Anthropic Messages и Google Gemini generateContent.
 */
object LlmApi {
    private const val MAX_RETRIES = 4

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        // Общий таймаут на весь вызов: защищает от drip-feed серверов,
        // которые бесконечно шлют заголовки/байты, не закрывая соединение.
        .callTimeout(300, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun complete(
        provider: ProviderConfig,
        apiKey: String,
        model: String,
        messages: JSONArray,
        maxTokens: Int,
        onRetry: ((Int, Long, String) -> Unit)? = null,
        reasoningLevel: ReasoningLevel = SettingsManager.reasoningLevel,
    ): String = completeReply(
        provider,
        apiKey,
        model,
        messages,
        maxTokens,
        onRetry,
        reasoningLevel,
        null,
    ).content

    /**
     * Полный ответ модели: контент + нативные рассуждения.
     *
     * Для OpenAI-совместимых провайдеров с [onReasoning] включается SSE-стрим:
     * дельты `reasoning_content` приходят по мере генерации, поэтому мысли
     * можно показывать живьём. Остальные провайдеры отдают рассуждения одним
     * блоком после ответа.
     */
    suspend fun completeReply(
        provider: ProviderConfig,
        apiKey: String,
        model: String,
        messages: JSONArray,
        maxTokens: Int,
        onRetry: ((Int, Long, String) -> Unit)? = null,
        reasoningLevel: ReasoningLevel = SettingsManager.reasoningLevel,
        onReasoning: ((String) -> Unit)? = null,
        onContent: ((String) -> Unit)? = null,
    ): LlmReplyText {
        val reasoning = if (ModelSupport.supportsReasoning(provider, model)) {
            val options = SettingsManager.reasoningOptions(provider, model)
            if (options.supported) options.normalize(reasoningLevel) else null
        } else {
            null
        }
        val wantsStream = onReasoning != null && provider.kind.isOpenAiCompatible()
        fun build(level: ReasoningLevel?, stream: Boolean): Request =
            when (provider.kind) {
                ProviderKind.OPENAI,
                ProviderKind.DEEPSEEK,
                ProviderKind.NVIDIA,
                ProviderKind.CUSTOM_OPENAI,
                -> openAiCompatible(
                    chatUrl(provider),
                    apiKey,
                    model,
                    messages,
                    maxTokens,
                    level,
                    provider.kind,
                    stream,
                )
                ProviderKind.CLAUDE -> claude(apiKey, model, messages, maxTokens, level)
                ProviderKind.GEMINI -> gemini(apiKey, model, messages, maxTokens, level)
            }
        suspend fun call(level: ReasoningLevel?): LlmReplyText {
            if (wantsStream) {
                return streamOpenAi(
                    build(level, stream = true),
                    onRetry,
                    onReasoning = { onReasoning?.invoke(it) },
                    onContent = { onContent?.invoke(it) },
                )
            }
            val reply = sendReply(provider, build(level, stream = false), onRetry)
            if (onReasoning != null && reply.reasoning.isNotBlank()) {
                onReasoning.invoke(reply.reasoning)
            }
            return reply
        }
        return try {
            call(reasoning)
        } catch (e: Exception) {
            if (wantsStream && isStreamRejected(e)) {
                Log.w("LLDroid", "Stream rejected, retrying without streaming: ${e.message}")
                val reply = sendReply(provider, build(reasoning, stream = false), onRetry)
                if (onReasoning != null && reply.reasoning.isNotBlank()) {
                    onReasoning.invoke(reply.reasoning)
                }
                reply
            } else if (reasoning != null && reasoning != ReasoningLevel.OFF &&
                isReasoningRejected(e)
            ) {
                // Кастомные/NVIDIA-шлюзы иногда отвергают reasoning-поля.
                Log.w("LLDroid", "Reasoning rejected, retrying without it: ${e.message}")
                call(null)
            } else if (e is EmptyResponseException &&
                reasoning != null && reasoning != ReasoningLevel.OFF
            ) {
                // Модель потратила весь ответ на рассуждения и вернула пустой
                // content. Повторяем без reasoning (без стрима, чтобы не дублировать
                // уже показанные мысли) — так генерация продолжается, а не падает.
                Log.w("LLDroid", "Empty response with reasoning, retrying with reasoning off")
                val reply = sendReply(provider, build(ReasoningLevel.OFF, stream = false), onRetry)
                reply
            } else {
                throw e
            }
        }
    }

    private fun isStreamRejected(e: Exception): Boolean {
        val message = e.message ?: return false
        if (!message.contains("HTTP 400")) return false
        return message.lowercase().contains("stream")
    }


    private fun ProviderKind.isOpenAiCompatible(): Boolean =
        this == ProviderKind.OPENAI ||
            this == ProviderKind.DEEPSEEK ||
            this == ProviderKind.NVIDIA ||
            this == ProviderKind.CUSTOM_OPENAI

    private fun isReasoningRejected(e: Exception): Boolean {
        val message = e.message ?: return false
        if (!message.contains("HTTP 400")) return false
        val lower = message.lowercase()
        return listOf("reasoning", "thinking", "unsupported", "unknown parameter")
            .any { lower.contains(it) }
    }

    suspend fun describeImage(
        provider: ProviderConfig,
        apiKey: String,
        model: String,
        prompt: String,
        png: ByteArray,
        maxTokens: Int = 512,
        onRetry: ((Int, Long, String) -> Unit)? = null,
    ): String {
        val base64 = android.util.Base64.encodeToString(png, android.util.Base64.NO_WRAP)
        // Vision-ответы не должны тратить бюджет на reasoning: у DeepSeek
        // thinking включён по умолчанию, и content приходит пустым.
        val request = when (provider.kind) {
            ProviderKind.OPENAI,
            ProviderKind.DEEPSEEK,
            ProviderKind.NVIDIA,
            ProviderKind.CUSTOM_OPENAI,
            -> openAiVision(
                chatUrl(provider),
                apiKey, model, prompt, base64, maxTokens,
                ReasoningLevel.OFF,
                provider.kind,
            )
            ProviderKind.CLAUDE -> claudeVision(apiKey, model, prompt, base64, maxTokens)
            ProviderKind.GEMINI -> geminiVision(apiKey, model, prompt, base64, maxTokens)
        }
        return sendReply(provider, request, onRetry, maxRetries = 1).content
    }

    suspend fun listModels(provider: ProviderConfig, apiKey: String): List<String> {
        val entries = fetchModelEntries(provider, apiKey)
        saveContextHints(provider, entries)
        return entries.map { it.id }
    }

    /**
     * Догружает размер контекстного окна активной модели из `/models`, если
     * он ещё неизвестен. Ошибки сети не должны ломать запуск задачи.
     */
    suspend fun ensureContextWindow(
        provider: ProviderConfig,
        apiKey: String,
        model: String,
    ) {
        if (model.isBlank()) return
        if (provider.builtIn && apiKey.isBlank()) return
        // У custom-провайдера сохранённый контекст может устареть после
        // перезапуска сервера/смены baseUrl — периодически перепроверяем /models.
        if (SettingsManager.contextWindow(provider.id, model) > 0 &&
            provider.kind != ProviderKind.CUSTOM_OPENAI
        ) {
            return
        }
        val key = provider.id + "|" + model
        val now = System.currentTimeMillis()
        val last = contextProbeAt[key]
        if (last != null && now - last < 5 * 60_000L) return
        try {
            val entries = kotlinx.coroutines.withTimeoutOrNull(6_000L) {
                fetchModelEntries(provider, apiKey)
            } ?: return
            saveContextHints(provider, entries)
            contextProbeAt[key] = now
            val found = SettingsManager.contextWindow(provider.id, model)
            Log.d(
                "LLDroid",
                "CONTEXT API: ${provider.id}/$model -> " +
                    if (found > 0) "$found" else "not advertised",
            )
        } catch (_: Exception) {
            // Ошибка ContextWindow остаётся fallback; повтор при следующем запуске.
        }
    }

    private val contextProbeAt = java.util.concurrent.ConcurrentHashMap<String, Long>()

    data class ModelEntry(
        val id: String,
        val contextTokens: Int,
        val reasoning: ReasoningOptions? = null,
    )

    private suspend fun fetchModelEntries(
        provider: ProviderConfig,
        apiKey: String,
    ): List<ModelEntry> = when (provider.kind) {
        ProviderKind.OPENAI -> modelsOpenAi(
            "https://api.openai.com/v1/models",
            apiKey,
        )
        ProviderKind.DEEPSEEK -> modelsOpenAi(
            "https://api.deepseek.com/models",
            apiKey,
        )
        ProviderKind.NVIDIA -> modelsOpenAi(
            "https://integrate.api.nvidia.com/v1/models",
            apiKey,
        )
        ProviderKind.CUSTOM_OPENAI -> modelsOpenAi(modelsUrl(provider.baseUrl), apiKey)
        ProviderKind.CLAUDE -> modelsClaude(apiKey)
        ProviderKind.GEMINI -> modelsGemini(apiKey)
    }

    private fun saveContextHints(provider: ProviderConfig, entries: List<ModelEntry>) {
        entries.forEach { entry ->
            if (entry.contextTokens > 0) {
                SettingsManager.setContextWindow(provider.id, entry.id, entry.contextTokens)
            }
            if (entry.reasoning != null) {
                SettingsManager.setReasoningOptions(provider.id, entry.id, entry.reasoning)
            }
        }
    }

    suspend fun listCustomModels(baseUrl: String, apiKey: String): List<String> =
        modelsOpenAi(modelsUrl(baseUrl), apiKey).map { it.id }

    private suspend fun modelsOpenAi(url: String, apiKey: String): List<ModelEntry> {
        val headers = buildMap {
            if (apiKey.isNotBlank()) put("Authorization", "Bearer ${apiKey.trim()}")
        }
        val root = getJson(url, headers)
        val data = root.optJSONArray("data") ?: return emptyList()
        val rootHint = ContextWindow.parseHint(root)
        val out = ArrayList<ModelEntry>()
        for (i in 0 until data.length()) {
            val item = data.optJSONObject(i) ?: continue
            val id = item.optString("id").trim()
            if (id.isEmpty()) continue
            out += ModelEntry(
                id,
                ContextWindow.parseHint(item) ?: rootHint ?: 0,
                ReasoningOptions.parseModel(item),
            )
        }
        return out
    }

    private suspend fun modelsClaude(apiKey: String): List<ModelEntry> {
        val headers = mapOf(
            "x-api-key" to apiKey,
            "anthropic-version" to "2023-06-01",
        )
        val out = ArrayList<ModelEntry>()
        val seenCursors = HashSet<String>()
        var afterId: String? = null
        for (page in 0 until 30) {
            val url = "https://api.anthropic.com/v1/models?limit=100".toHttpUrl()
                .newBuilder()
                .apply { if (!afterId.isNullOrBlank()) addQueryParameter("after_id", afterId) }
                .build()
            val json = getJson(url.toString(), headers)
            val data = json.optJSONArray("data") ?: break
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                if (id.isEmpty()) continue
                out += ModelEntry(
                    id,
                    ContextWindow.parseHint(item) ?: 0,
                    ReasoningOptions.parseModel(item),
                )
            }
            val lastId = json.optString("last_id").trim()
            if (!json.optBoolean("has_more", false) || lastId.isEmpty() ||
                !seenCursors.add(lastId)
            ) {
                break
            }
            afterId = lastId
        }
        return out
    }

    private suspend fun modelsGemini(apiKey: String): List<ModelEntry> {
        // Ключ передаём заголовком, а не query-параметром: URL не должен
        // светиться с ключом в логах/ошибках/истории.
        val headers = mapOf("x-goog-api-key" to apiKey)
        val out = ArrayList<ModelEntry>()
        val seenTokens = HashSet<String>()
        var pageToken: String? = null
        for (page in 0 until 50) {
            val url = "https://generativelanguage.googleapis.com/v1beta/models".toHttpUrl()
                .newBuilder()
                .addQueryParameter("pageSize", "1000")
                .apply {
                    if (!pageToken.isNullOrBlank()) addQueryParameter("pageToken", pageToken)
                }
                .build()
            val json = getJson(url.toString(), headers)
            val models = json.optJSONArray("models") ?: break
            for (i in 0 until models.length()) {
                val item = models.optJSONObject(i) ?: continue
                val name = item.optString("name").removePrefix("models/").trim()
                val methods = item.optJSONArray("supportedGenerationMethods")
                val canGenerate = methods == null ||
                    (0 until methods.length()).any { methods.optString(it) == "generateContent" }
                if (name.isNotEmpty() && canGenerate) {
                    out += ModelEntry(
                        name,
                        ContextWindow.parseHint(item) ?: 0,
                        ReasoningOptions.parseModel(item),
                    )
                }
            }
            val next = json.optString("nextPageToken").trim()
            if (next.isEmpty() || !seenTokens.add(next)) break
            pageToken = next
        }
        return out
    }

    private suspend fun getJson(
        url: String,
        headers: Map<String, String>,
    ): JSONObject = withContext(Dispatchers.IO) {
        val parsed = url.toHttpUrlOrNull()
            ?: throw IllegalArgumentException("Invalid URL")
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            throw IllegalArgumentException("Only http/https URLs are allowed")
        }
        if (parsed.scheme == "http" && !isPrivateOrLoopbackHost(parsed.host)) {
            throw IllegalArgumentException(httpBlockedMessage())
        }
        val builder = Request.Builder()
            .url(parsed)
            .header("Accept", "application/json")
        headers.forEach { (key, value) -> builder.header(key, value) }
        val (code, body) = client.newCall(builder.build()).execute().use { response ->
            response.code to (response.body?.string() ?: "")
        }
        if (code !in 200..299) {
            throw Exception("HTTP $code — ${errorText(body)}")
        }
        JSONObject(body)
    }

    private fun chatUrl(provider: ProviderConfig): String = when (provider.kind) {
        ProviderKind.OPENAI -> "https://api.openai.com/v1/chat/completions"
        ProviderKind.DEEPSEEK -> "https://api.deepseek.com/chat/completions"
        ProviderKind.NVIDIA -> "https://integrate.api.nvidia.com/v1/chat/completions"
        ProviderKind.CUSTOM_OPENAI -> normalizeChatUrl(provider.baseUrl)
        else -> error("Provider is not OpenAI-compatible")
    }

    internal fun normalizeChatUrl(baseUrl: String): String {
        val base = validateCustomBase(baseUrl)
        return when {
            base.endsWith("/chat/completions") -> base
            // Готовый префикс API: /v1, /v2, /api/v3 и т.п. Не дописываем
            // повторно /v1 — иначе получается .../v2/v1/chat/completions.
            hasApiPath(base) -> "$base/chat/completions"
            else -> "$base/v1/chat/completions"
        }
    }

    internal fun modelsUrl(baseUrl: String): String {
        val base = validateCustomBase(baseUrl)
        return when {
            base.endsWith("/chat/completions") ->
                base.removeSuffix("/chat/completions") + "/models"
            hasApiPath(base) -> "$base/models"
            else -> "$base/v1/models"
        }
    }

    private fun hasApiPath(base: String): Boolean {
        val parsed = base.toHttpUrlOrNull() ?: return false
        return parsed.encodedPath.trim('/').isNotEmpty()
    }

    private fun validateCustomBase(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        val parsed = base.toHttpUrlOrNull()
            ?: throw IllegalArgumentException(
                if (AppText.isRu) "Некорректный Base URL" else "Invalid base URL",
            )
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            throw IllegalArgumentException(httpBlockedMessage())
        }
        if (parsed.scheme == "http" && !isPrivateOrLoopbackHost(parsed.host)) {
            throw IllegalArgumentException(httpBlockedMessage())
        }
        return base
    }

    /** HTTP без TLS допустим только для localhost/частных сетей. */
    internal fun isAllowedHttpBaseUrl(baseUrl: String): Boolean {
        val parsed = baseUrl.trim().toHttpUrlOrNull() ?: return false
        return parsed.scheme == "https" ||
            (parsed.scheme == "http" && isPrivateOrLoopbackHost(parsed.host))
    }

    internal fun isPrivateOrLoopbackHost(host: String): Boolean {
        val h = host.trim().lowercase(Locale.ROOT).trim('[', ']')
        if (h.isEmpty()) return false
        if (h == "localhost" || h == "::1" || h == "0:0:0:0:0:0:0:1") return true
        if (h.endsWith(".localhost") || h.endsWith(".local")) return true
        // IPv6 loopback/link-local/ULA (fc00::/7, fe80::/10).
        if (h.contains(':')) {
            return h.startsWith("fc") || h.startsWith("fd") ||
                h.startsWith("fe8") || h.startsWith("fe9") ||
                h.startsWith("fea") || h.startsWith("feb")
        }
        val parts = h.split('.')
        if (parts.size == 4) {
            val nums = parts.map { it.toIntOrNull() ?: return false }
            if (nums.any { it !in 0..255 }) return false
            val a = nums[0]
            val b = nums[1]
            return when {
                a == 127 || a == 10 || a == 0 -> true
                a == 172 && b in 16..31 -> true
                a == 192 && b == 168 -> true
                a == 169 && b == 254 -> true
                a == 100 && b in 64..127 -> true
                else -> false
            }
        }
        // Односоставное имя (myserver) — локальный/intranet хост.
        return !h.contains('.')
    }

    private fun httpBlockedMessage(): String = if (AppText.isRu) {
        "HTTP разрешён только для localhost или частной сети; используйте HTTPS"
    } else {
        "HTTP is allowed only for localhost or private networks; use HTTPS"
    }

    private suspend fun sendReply(
        provider: ProviderConfig,
        request: Request,
        onRetry: ((Int, Long, String) -> Unit)? = null,
        maxRetries: Int = MAX_RETRIES,
    ): LlmReplyText {
        Log.d("LLDroid", "LLM request: ${provider.id}")
        var attempt = 0
        while (true) {
            val (code, body, retryAfterMs) = try {
                executeCall(request)
            } catch (e: IOException) {
                if (attempt >= maxRetries) throw e
                val wait = backoffMs(attempt)
                Log.w("LLDroid", "LLM network error, retry ${attempt + 1}: ${e.message}")
                onRetry?.invoke(attempt + 1, wait, e.message ?: "network")
                delay(wait)
                attempt++
                continue
            }
            if (code in 200..299) {
                val reply = try {
                    when (provider.kind) {
                        ProviderKind.OPENAI,
                        ProviderKind.DEEPSEEK,
                        ProviderKind.NVIDIA,
                        ProviderKind.CUSTOM_OPENAI,
                        -> LlmReasoning.openAi(body)
                        ProviderKind.CLAUDE -> LlmReasoning.claude(body)
                        ProviderKind.GEMINI -> geminiReply(body)
                    }
                } catch (e: JSONException) {
                    // Не-JSON тело при HTTP 200 (captive portal, обрезанный
                    // ответ, SSE с Content-Type: application/json) — ретраим
                    // в общем цикле, а не падаем сырым org.json в UI.
                    if (attempt < maxRetries) {
                        val wait = backoffMs(attempt)
                        Log.w("LLDroid", "LLM invalid JSON, retry ${attempt + 1}")
                        onRetry?.invoke(attempt + 1, wait, "invalid response")
                        delay(wait)
                        attempt++
                        continue
                    }
                    throw Exception(invalidResponseMessage(), e)
                }
                if (reply.content.isBlank()) {
                    Log.d("LLDroid", "LLM empty body, length=${body.length}")
                    if (attempt < maxRetries) {
                        val wait = backoffMs(attempt)
                        Log.w("LLDroid", "LLM empty response, retry ${attempt + 1}")
                        onRetry?.invoke(attempt + 1, wait, "empty response")
                        delay(wait)
                        attempt++
                        continue
                    }
                    throw EmptyResponseException(
                        AppText.f("{0}: пустой ответ модели", provider.label),
                    )
                }
                return reply
            }
            val retryable = code == 408 || code == 425 || code == 429 || code in 500..599
            if (!retryable || attempt >= maxRetries) {
                throw Exception("${provider.label}: HTTP $code — ${errorText(body)}")
            }
            val wait = retryAfterMs?.coerceIn(0L, 30_000L) ?: backoffMs(attempt)
            Log.w("LLDroid", "LLM HTTP $code, retry ${attempt + 1} in ${wait}ms")
            onRetry?.invoke(attempt + 1, wait, "HTTP $code")
            delay(wait)
            attempt++
        }
    }

    /** Gemini: отдельно обрабатываем блокировку и finishReason. */
    private fun geminiReply(body: String): LlmReplyText {
        val json = JSONObject(body)
        val candidates = json.optJSONArray("candidates")
        if (candidates == null || candidates.length() == 0) {
            val reason = json.optJSONObject("promptFeedback")?.optString("blockReason")
            if (!reason.isNullOrBlank()) {
                throw Exception(AppText.f("Gemini: запрос заблокирован ({0})", reason))
            }
            return LlmReplyText("", "")
        }
        val reply = LlmReasoning.gemini(body)
        if (reply.content.isBlank()) {
            val finish = candidates.getJSONObject(0).optString("finishReason")
            if (finish.isNotBlank() && finish != "STOP") {
                throw Exception("Gemini: finishReason=$finish")
            }
        }
        return reply
    }

    /**
     * SSE-стрим OpenAI-совместимого API: reasoning-дельты отдаём сразу,
     * контент копим до конца. Если шлюз ответил обычным JSON — парсим его.
     */
    private fun invalidResponseMessage(): String = if (AppText.isRu) {
        "Некорректный ответ сервера"
    } else {
        "Invalid server response"
    }

    private fun deltaText(value: Any?): String = when (value) {
        is String -> value
        is JSONArray -> buildString {
            for (i in 0 until value.length()) {
                when (val item = value.opt(i)) {
                    is String -> append(item)
                    is JSONObject -> {
                        val text = item.optString("text")
                        if (text.isNotEmpty()) append(text)
                    }
                }
            }
        }
        else -> ""
    }

    private suspend fun streamOpenAi(
        request: Request,
        onRetry: ((Int, Long, String) -> Unit)?,
        onReasoning: (String) -> Unit,
        onContent: (String) -> Unit = {},
    ): LlmReplyText = withContext(Dispatchers.IO) {
        Log.d("LLDroid", "LLM stream request")
        var attempt = 0
        var emitted = false
        // После первой попытки (ошибка сети или пустой ответ) не дублируем
        // уже показанные мысли/черновик в UI: колбэки глушатся, финальный
        // контент всё равно заменяет черновик через setReply.
        var muted = false
        while (true) {
            val call = client.newCall(request)
            currentCoroutineContext().job.invokeOnCompletion { cause ->
                if (cause is kotlinx.coroutines.CancellationException) call.cancel()
            }
            val outcome: StreamOutcome = try {
                call.execute().use { response ->
                    if (!response.isSuccessful) {
                        val body = response.body?.string().orEmpty()
                        val retryable = response.code == 408 || response.code == 425 ||
                            response.code == 429 || response.code in 500..599
                        if (retryable && attempt < MAX_RETRIES) {
                            val wait = response.header("Retry-After")
                                ?.toLongOrNull()?.times(1000L)
                                ?.coerceIn(0L, 30_000L)
                                ?: backoffMs(attempt)
                            onRetry?.invoke(attempt + 1, wait, "HTTP ${response.code}")
                            delay(wait)
                            attempt++
                            if (emitted) muted = true
                            return@use StreamOutcome.Retry
                        }
                        throw Exception("HTTP ${response.code} — ${errorText(body)}")
                    }
                    val contentType = response.header("Content-Type").orEmpty()
                    if (!contentType.contains("text/event-stream", ignoreCase = true)) {
                        val body = response.body?.string().orEmpty()
                        val reply = try {
                            LlmReasoning.openAi(body)
                        } catch (e: JSONException) {
                            if (attempt < MAX_RETRIES) {
                                val wait = backoffMs(attempt)
                                onRetry?.invoke(attempt + 1, wait, "invalid response")
                                delay(wait)
                                attempt++
                                if (emitted) muted = true
                                return@use StreamOutcome.Retry
                            }
                            throw Exception(invalidResponseMessage(), e)
                        }
                        if (reply.reasoning.isNotBlank()) {
                            emitted = true
                            if (!muted) onReasoning.invoke(reply.reasoning)
                        }
                        return@use StreamOutcome.Done(reply)
                    }
                    val source = response.body?.source()
                        ?: throw Exception(AppText.t("пустой ответ"))
                    val content = StringBuilder()
                    val reasoning = StringBuilder()
                    val pendingReasoning = StringBuilder()
                    val pendingContent = StringBuilder()
                    var lastFlushAt = 0L
                    fun flushPending(force: Boolean) {
                        val now = System.nanoTime()
                        if (!force && now - lastFlushAt < 60_000_000L) return
                        lastFlushAt = now
                        if (muted) {
                            pendingReasoning.setLength(0)
                            pendingContent.setLength(0)
                            return
                        }
                        if (pendingReasoning.isNotEmpty()) {
                            val chunk = pendingReasoning.toString()
                            pendingReasoning.setLength(0)
                            onReasoning.invoke(chunk)
                        }
                        if (pendingContent.isNotEmpty()) {
                            val chunk = pendingContent.toString()
                            pendingContent.setLength(0)
                            onContent.invoke(chunk)
                        }
                    }
                    var promptTokens = 0
                    var finishReason = ""
                    var sawDone = false
                    fun processEvent(data: String): Boolean {
                        val trimmed = data.trim()
                        if (trimmed.isEmpty()) return false
                        if (trimmed == "[DONE]") return true
                        val json = try {
                            JSONObject(trimmed)
                        } catch (_: Exception) {
                            return false
                        }
                        json.optJSONObject("usage")?.let { usage ->
                            promptTokens = usage.optInt(
                                "prompt_tokens",
                                usage.optInt("input_tokens", promptTokens),
                            )
                        }
                        val choice = json.optJSONArray("choices")?.optJSONObject(0)
                            ?: return false
                        val finish = choice.optString("finish_reason", "")
                        if (finish.isNotBlank() && finish != "null") finishReason = finish
                        val delta = choice.optJSONObject("delta") ?: return false
                        val deltaReasoning = deltaText(delta.opt("reasoning_content"))
                            .ifEmpty { deltaText(delta.opt("reasoning")) }
                        if (deltaReasoning.isNotEmpty()) {
                            reasoning.append(deltaReasoning)
                            // Любой показанный дельта-пакет запрещает повторно
                            // стримить его в UI после ретрая.
                            emitted = true
                            if (!muted) {
                                pendingReasoning.append(deltaReasoning)
                                flushPending(false)
                            }
                        }
                        val deltaContent = deltaText(delta.opt("content"))
                        if (deltaContent.isNotEmpty()) {
                            content.append(deltaContent)
                            emitted = true
                            if (!muted) {
                                pendingContent.append(deltaContent)
                                flushPending(false)
                            }
                        }
                        return false
                    }
                    val dataLines = ArrayList<String>()
                    while (true) {
                        if (!currentCoroutineContext().isActive) {
                            call.cancel()
                            throw kotlinx.coroutines.CancellationException()
                        }
                        val line = source.readUtf8Line() ?: break
                        if (line.isEmpty()) {
                            // Событие SSE завершается пустой строкой; несколько
                            // строк data: склеиваются через перевод строки.
                            if (dataLines.isNotEmpty()) {
                                val lines = dataLines.toList()
                                dataLines.clear()
                                val event = lines.joinToString("\n")
                                if (processEvent(event)) {
                                    sawDone = true
                                    break
                                }
                                // Нестандартный шлюз может писать несколько data: без
                                // пустой строки между ними; разбираем построчно.
                                if (lines.size > 1) {
                                    for (line in lines) {
                                        if (processEvent(line)) {
                                            sawDone = true
                                            break
                                        }
                                    }
                                    if (sawDone) break
                                }
                            }
                            continue
                        }
                        if (line.startsWith(":")) continue
                        if (!line.startsWith("data:")) continue
                        val value = line.substring(5).removePrefix(" ")
                        dataLines += value
                    }
                    if (!sawDone && dataLines.isNotEmpty()) {
                        val lines = dataLines.toList()
                        dataLines.clear()
                        if (processEvent(lines.joinToString("\n"))) {
                            sawDone = true
                        } else if (lines.size > 1) {
                            for (line in lines) {
                                if (processEvent(line)) {
                                    sawDone = true
                                    break
                                }
                            }
                        }
                    }
                    if (!sawDone) {
                        // Обрыв SSE без [DONE] — неполный ответ; уходим в общий
                        // retry-цикл вместо тихого принятия обрезанного контента.
                        throw IOException("SSE stream ended without [DONE]")
                    }
                    flushPending(true)
                    val (clean, tagReasoning) = LlmReasoning.splitThinkTags(content.toString())
                    val allReasoning = listOf(reasoning.toString(), tagReasoning)
                        .filter { it.isNotBlank() }
                        .joinToString("\n\n")
                    StreamOutcome.Done(LlmReplyText(clean, allReasoning, promptTokens, finishReason))
                }
            } catch (e: IOException) {
                if (attempt >= MAX_RETRIES) throw e
                val wait = backoffMs(attempt)
                Log.w("LLDroid", "LLM stream error, retry ${attempt + 1}: ${e.message}")
                onRetry?.invoke(attempt + 1, wait, e.message ?: "network")
                delay(wait)
                attempt++
                if (emitted) muted = true
                continue
            }
            when (outcome) {
                is StreamOutcome.Done -> {
                    if (outcome.reply.content.isBlank()) {
                        if (attempt < MAX_RETRIES) {
                            val wait = backoffMs(attempt)
                            Log.w(
                                "LLDroid",
                                "LLM empty response, retry ${attempt + 1} (emitted=$emitted)",
                            )
                            onRetry?.invoke(attempt + 1, wait, "empty response")
                            delay(wait)
                            attempt++
                            muted = true
                            continue
                        }
                        throw EmptyResponseException(AppText.t("пустой ответ модели"))
                    }
                    return@withContext outcome.reply
                }
                StreamOutcome.Retry -> continue
            }
        }
        @Suppress("UNREACHABLE_CODE")
        throw IllegalStateException("stream loop")
    }

    private sealed interface StreamOutcome {
        data class Done(val reply: LlmReplyText) : StreamOutcome
        data object Retry : StreamOutcome
    }

    private suspend fun executeCall(request: Request): Triple<Int, String, Long?> =
        suspendCancellableCoroutine { cont ->
            val call = client.newCall(request)
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (cont.isActive) {
                        cont.resumeWith(Result.failure(e))
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        response.use { r ->
                            val code = r.code
                            val body = r.body?.string() ?: ""
                            val retryAfter = r.header("Retry-After")
                                ?.toLongOrNull()
                                ?.times(1000L)
                            if (cont.isActive) {
                                cont.resumeWith(Result.success(Triple(code, body, retryAfter)))
                            }
                        }
                    } catch (e: Exception) {
                        if (cont.isActive) {
                            cont.resumeWith(Result.failure(e))
                        }
                    }
                }
            })
        }

    private fun backoffMs(attempt: Int): Long =
        min(15_000L, 1_000L shl attempt.coerceIn(0, 4)) +
            Random.nextLong(0L, 400L)

    private fun openAiVision(
        url: String,
        apiKey: String,
        model: String,
        prompt: String,
        base64: String,
        maxTokens: Int,
        reasoning: ReasoningLevel? = null,
        providerKind: ProviderKind? = null,
    ): Request {
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(
                JSONObject().put("type", "image_url").put(
                    "image_url",
                    JSONObject().put("url", "data:image/png;base64,$base64"),
                ),
            )
        val messages = JSONArray().put(
            JSONObject().put("role", "user").put("content", content),
        )
        return openAiCompatible(
            url,
            apiKey,
            model,
            messages,
            maxTokens,
            reasoning,
            providerKind,
        )
    }

    private fun claudeVision(
        apiKey: String,
        model: String,
        prompt: String,
        base64: String,
        maxTokens: Int,
    ): Request {
        val content = JSONArray()
            .put(JSONObject().put("type", "text").put("text", prompt))
            .put(
                JSONObject().put("type", "image").put(
                    "source",
                    JSONObject().apply {
                        put("type", "base64")
                        put("media_type", "image/png")
                        put("data", base64)
                    },
                ),
            )
        val messages = JSONArray().put(
            JSONObject().put("role", "user").put("content", content),
        )
        val body = JSONObject().apply {
            put("model", model)
            put("max_tokens", maxTokens)
            put("messages", messages)
        }.toString().toRequestBody(jsonMediaType)
        return Request.Builder().url("https://api.anthropic.com/v1/messages")
            .addHeader("x-api-key", apiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()
    }

    private fun geminiVision(
        apiKey: String,
        model: String,
        prompt: String,
        base64: String,
        maxTokens: Int,
    ): Request {
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().apply {
                        put("mimeType", "image/png")
                        put("data", base64)
                    },
                ),
            )
        val contents = JSONArray().put(
            JSONObject().put("role", "user").put("parts", parts),
        )
        val body = JSONObject().apply {
            put("contents", contents)
            put("generationConfig", JSONObject().put("maxOutputTokens", maxTokens))
        }.toString().toRequestBody(jsonMediaType)
        val modelPath = URLEncoder.encode(model.removePrefix("models/"), "UTF-8")
        return Request.Builder()
            .url(
                "https://generativelanguage.googleapis.com/v1beta/models/" +
                    "$modelPath:generateContent",
            )
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()
    }

    private fun openAiCompatible(
        url: String,
        apiKey: String,
        model: String,
        messages: JSONArray,
        maxTokens: Int,
        reasoning: ReasoningLevel? = null,
        providerKind: ProviderKind? = null,
        stream: Boolean = false,
    ): Request {
        val body = JSONObject().apply {
            put("model", model)
            put("messages", messages)
            if (stream) {
                put("stream", true)
                // usage в последнем SSE-чанке: калибровка оценки токенов.
                put("stream_options", JSONObject().put("include_usage", true))
            }
            val useCompletionTokens = providerKind == ProviderKind.OPENAI &&
                model.lowercase().let {
                    it.startsWith("o1") || it.startsWith("o3") ||
                        it.startsWith("o4") || it.startsWith("gpt-5")
                }
            if (useCompletionTokens) {
                put("max_completion_tokens", maxTokens)
            } else {
                put("max_tokens", maxTokens)
            }
            if (reasoning != null) {
                when (providerKind) {
                    ProviderKind.DEEPSEEK -> {
                        put(
                            "thinking",
                            JSONObject().put(
                                "type",
                                if (reasoning.isOff) "disabled" else "enabled",
                            ),
                        )
                        if (!reasoning.isOff) {
                            put("reasoning_effort", reasoning.effortValue)
                        }
                    }
                    ProviderKind.NVIDIA -> if (!reasoning.isOff) {
                        put("reasoning_effort", reasoning.effortValue)
                    }
                    else -> if (!reasoning.isOff) {
                        put("reasoning_effort", reasoning.effortValue)
                    }
                }
            }
        }.toString().toRequestBody(jsonMediaType)
        val builder = Request.Builder().url(url)
            .addHeader("Content-Type", "application/json")
        if (apiKey.isNotBlank()) {
            builder.addHeader("Authorization", "Bearer ${apiKey.trim()}")
        }
        return builder.post(body).build()
    }

    private fun claude(
        apiKey: String,
        model: String,
        messages: JSONArray,
        maxTokens: Int,
        reasoning: ReasoningLevel? = null,
    ): Request {
        val system = StringBuilder()
        val chat = JSONArray()
        for (i in 0 until messages.length()) {
            val m = messages.getJSONObject(i)
            val role = m.optString("role")
            val text = m.optString("content")
            if (role == "system") {
                if (system.isNotEmpty()) system.append("\n\n")
                system.append(text)
                continue
            }
            val mapped = if (role == "assistant") "assistant" else "user"
            val last = if (chat.length() > 0) chat.getJSONObject(chat.length() - 1) else null
            if (last != null && last.optString("role") == mapped) {
                last.put("content", last.optString("content") + "\n\n" + text)
            } else {
                chat.put(JSONObject().put("role", mapped).put("content", text))
            }
        }
        if (chat.length() == 0) {
            chat.put(JSONObject().put("role", "user").put("content", "Continue."))
        }
        val normalized = ensureUserEdges(chat) {
            JSONObject().put("role", "user").put("content", "Continue.")
        }
        val body = JSONObject().apply {
            put("model", model)
            val budget = when (reasoning?.rank ?: 0) {
                0 -> 0
                1, 2 -> 1024
                3 -> 4096
                4 -> 8192
                5 -> 16384
                else -> 32768
            }
            val id = model.lowercase()
            val adaptive = id.contains("4-7") || id.contains("4-8") ||
                id.matches(Regex("^claude-(opus|sonnet|haiku)-5(-|$)")) ||
                id.contains("fable") || id.contains("mythos")
            if (budget > 0) {
                put("max_tokens", maxOf(maxTokens + budget, 8192))
                if (adaptive) {
                    put(
                        "thinking",
                        JSONObject().put("type", "adaptive").put("display", "summarized"),
                    )
                } else {
                    put(
                        "thinking",
                        JSONObject().put("type", "enabled").put("budget_tokens", budget),
                    )
                }
            } else {
                put("max_tokens", maxTokens)
            }
            if (system.isNotEmpty()) put("system", system.toString())
            put("messages", normalized)
        }.toString().toRequestBody(jsonMediaType)
        return Request.Builder().url("https://api.anthropic.com/v1/messages")
            .addHeader("x-api-key", apiKey)
            .addHeader("anthropic-version", "2023-06-01")
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()
    }

    private fun gemini(
        apiKey: String,
        model: String,
        messages: JSONArray,
        maxTokens: Int,
        reasoning: ReasoningLevel? = null,
    ): Request {
        val system = StringBuilder()
        val contents = JSONArray()
        for (i in 0 until messages.length()) {
            val m = messages.getJSONObject(i)
            val role = m.optString("role")
            val text = m.optString("content")
            if (role == "system") {
                if (system.isNotEmpty()) system.append("\n\n")
                system.append(text)
                continue
            }
            val mapped = if (role == "assistant") "model" else "user"
            val last = if (contents.length() > 0) {
                contents.getJSONObject(contents.length() - 1)
            } else {
                null
            }
            if (last != null && last.optString("role") == mapped) {
                val part = last.getJSONArray("parts").getJSONObject(0)
                part.put("text", part.optString("text") + "\n\n" + text)
            } else {
                contents.put(
                    JSONObject().apply {
                        put("role", mapped)
                        put("parts", JSONArray().put(JSONObject().put("text", text)))
                    },
                )
            }
        }
        if (contents.length() == 0) {
            contents.put(
                JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", "Continue.")))
                },
            )
        }
        val normalized = ensureUserEdges(contents) {
            // Gemini accepts only `parts`, not OpenAI-style `content`.
            JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", "Continue.")))
            }
        }
        val body = JSONObject().apply {
            put("contents", normalized)
            if (system.isNotEmpty()) {
                put(
                    "systemInstruction",
                    JSONObject().put(
                        "parts",
                        JSONArray().put(JSONObject().put("text", system.toString())),
                    ),
                )
            }
            put(
                "generationConfig",
                JSONObject().apply {
                    val id = model.lowercase()
                    val isGemini3 = id.matches(Regex("^gemini-(3|4)(\\.\\d+)?-.*"))
                    val is25Pro = id.contains("2.5-pro")
                    var extra = 0
                    if (reasoning != null) {
                        val thinking = JSONObject()
                        when {
                            isGemini3 -> {
                                if (!reasoning.isOff) {
                                    thinking.put(
                                        "thinkingLevel",
                                        if (reasoning.id == "on") "medium" else reasoning.id,
                                    )
                                    extra = 4096
                                }
                            }
                            is25Pro -> {
                                if (!reasoning.isOff) {
                                    val budget = when {
                                        reasoning.rank <= 2 -> 1024
                                        reasoning.rank == 3 -> 8192
                                        else -> 32768
                                    }
                                    thinking.put("thinkingBudget", budget)
                                    extra = budget
                                }
                            }
                            else -> {
                                val budget = when (reasoning.rank) {
                                    0 -> 0
                                    1, 2 -> 1024
                                    3 -> 8192
                                    else -> 24576
                                }
                                thinking.put("thinkingBudget", budget)
                                extra = budget
                            }
                        }
                        if (thinking.length() > 0) {
                            if (!reasoning.isOff) {
                                thinking.put("includeThoughts", true)
                            }
                            put("thinkingConfig", thinking)
                        }
                    }
                    put("maxOutputTokens", maxTokens + extra)
                },
            )
        }.toString().toRequestBody(jsonMediaType)

        val modelPath = URLEncoder.encode(model.removePrefix("models/"), "UTF-8")
        return Request.Builder()
            .url(
                "https://generativelanguage.googleapis.com/v1beta/models/" +
                    "$modelPath:generateContent",
            )
            .addHeader("x-goog-api-key", apiKey)
            .addHeader("Content-Type", "application/json")
            .post(body)
            .build()
    }

    /**
     * Anthropic и Gemini требуют, чтобы диалог начинался и заканчивался
     * сообщением пользователя. История из чата может начинаться с ответа
     * агента — добавляем служебную реплику.
     */
    internal fun ensureUserEdges(
        messages: JSONArray,
        synthetic: () -> JSONObject,
    ): JSONArray {
        val out = JSONArray()
        if (messages.length() == 0 || messages.getJSONObject(0).optString("role") != "user") {
            out.put(synthetic())
        }
        for (i in 0 until messages.length()) {
            out.put(messages.getJSONObject(i))
        }
        if (out.length() == 0 || out.getJSONObject(out.length() - 1).optString("role") != "user") {
            out.put(synthetic())
        }
        return out
    }

    private fun errorText(body: String): String {
        val fallback = body.trim().take(300).ifBlank { AppText.t("пустой ответ") }
        return try {
            val error = JSONObject(body).opt("error")
            when (error) {
                is JSONObject -> error.optString("message").ifBlank { fallback }
                is String -> error
                else -> fallback
            }
        } catch (_: Exception) {
            fallback
        }
    }
}

