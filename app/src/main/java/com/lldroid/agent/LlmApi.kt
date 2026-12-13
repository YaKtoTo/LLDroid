package com.lldroid.agent

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import kotlin.math.min
import kotlin.random.Random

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
    ): String {
        val reasoning = if (ModelSupport.supportsReasoning(provider, model)) {
            reasoningLevel
        } else {
            null
        }
        fun build(level: ReasoningLevel?): Request = when (provider.kind) {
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
            )
            ProviderKind.CLAUDE -> claude(apiKey, model, messages, maxTokens, level)
            ProviderKind.GEMINI -> gemini(apiKey, model, messages, maxTokens, level)
        }
        return try {
            send(provider, build(reasoning), onRetry)
        } catch (e: Exception) {
            // Кастомные/NVIDIA-шлюзы иногда отвергают reasoning-поля.
            if (reasoning != null && reasoning != ReasoningLevel.OFF && isReasoningRejected(e)) {
                Log.w("LLDroid", "Reasoning rejected, retrying without it: ${e.message}")
                send(provider, build(null), onRetry)
            } else {
                throw e
            }
        }
    }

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
        return send(provider, request, onRetry, maxRetries = 1)
    }

    suspend fun listModels(provider: ProviderConfig, apiKey: String): List<String> =
        when (provider.kind) {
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
            ProviderKind.CUSTOM_OPENAI -> listCustomModels(provider.baseUrl, apiKey)
            ProviderKind.CLAUDE -> modelsClaude(apiKey)
            ProviderKind.GEMINI -> modelsGemini(apiKey)
        }

    suspend fun listCustomModels(baseUrl: String, apiKey: String): List<String> =
        modelsOpenAi(modelsUrl(baseUrl), apiKey)

    private suspend fun modelsOpenAi(url: String, apiKey: String): List<String> {
        val headers = buildMap {
            if (apiKey.isNotBlank()) put("Authorization", "Bearer ${apiKey.trim()}")
        }
        val data = getJson(url, headers).optJSONArray("data") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until data.length()) {
            val id = data.optJSONObject(i)?.optString("id").orEmpty().trim()
            if (id.isNotEmpty()) out += id
        }
        return out
    }

    private suspend fun modelsClaude(apiKey: String): List<String> {
        val json = getJson(
            "https://api.anthropic.com/v1/models?limit=100",
            mapOf(
                "x-api-key" to apiKey,
                "anthropic-version" to "2023-06-01",
            ),
        )
        val data = json.optJSONArray("data") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until data.length()) {
            val id = data.optJSONObject(i)?.optString("id").orEmpty().trim()
            if (id.isNotEmpty()) out += id
        }
        return out
    }

    private suspend fun modelsGemini(apiKey: String): List<String> {
        val url = "https://generativelanguage.googleapis.com/v1beta/models" +
            "?pageSize=1000&key=" + URLEncoder.encode(apiKey, "UTF-8")
        val models = getJson(url, emptyMap()).optJSONArray("models") ?: return emptyList()
        val out = ArrayList<String>()
        for (i in 0 until models.length()) {
            val item = models.optJSONObject(i) ?: continue
            val name = item.optString("name").removePrefix("models/").trim()
            val methods = item.optJSONArray("supportedGenerationMethods")
            val canGenerate = methods == null ||
                (0 until methods.length()).any { methods.optString(it) == "generateContent" }
            if (name.isNotEmpty() && canGenerate) out += name
            if (out.size >= 200) break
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

    private fun normalizeChatUrl(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return when {
            base.endsWith("/chat/completions") -> base
            base.endsWith("/v1") -> "$base/chat/completions"
            else -> "$base/v1/chat/completions"
        }
    }

    private fun modelsUrl(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return when {
            base.endsWith("/chat/completions") ->
                base.removeSuffix("/chat/completions") + "/models"
            base.endsWith("/v1") -> "$base/models"
            else -> "$base/v1/models"
        }
    }

    private suspend fun send(
        provider: ProviderConfig,
        request: Request,
        onRetry: ((Int, Long, String) -> Unit)? = null,
        maxRetries: Int = MAX_RETRIES,
    ): String {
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
                val text = when (provider.kind) {
                    ProviderKind.OPENAI,
                    ProviderKind.DEEPSEEK,
                    ProviderKind.NVIDIA,
                    ProviderKind.CUSTOM_OPENAI,
                    -> parseOpenAi(body)
                    ProviderKind.CLAUDE -> parseClaude(body)
                    ProviderKind.GEMINI -> parseGemini(body)
                }
                if (text.isBlank()) {
                    Log.d("LLDroid", "LLM empty body: ${body.take(1200)}")
                    if (attempt < maxRetries) {
                        val wait = backoffMs(attempt)
                        Log.w("LLDroid", "LLM empty response, retry ${attempt + 1}")
                        onRetry?.invoke(attempt + 1, wait, "empty response")
                        delay(wait)
                        attempt++
                        continue
                    }
                    throw Exception(AppText.f("{0}: пустой ответ модели", provider.label))
                }
                return text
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
    ): Request {
        val body = JSONObject().apply {
            put("model", model)
            put("messages", messages)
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
                                if (reasoning == ReasoningLevel.OFF) "disabled" else "enabled",
                            ),
                        )
                        if (reasoning != ReasoningLevel.OFF) {
                            put(
                                "reasoning_effort",
                                if (reasoning == ReasoningLevel.LOW) "low" else "high",
                            )
                        }
                    }
                    ProviderKind.NVIDIA -> if (reasoning != ReasoningLevel.OFF) {
                        // Часть NIM-моделей не принимает medium.
                        put(
                            "reasoning_effort",
                            if (reasoning == ReasoningLevel.MEDIUM) "high" else reasoning.id,
                        )
                    }
                    else -> if (reasoning != ReasoningLevel.OFF) {
                        put("reasoning_effort", reasoning.id)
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
        val normalized = ensureUserEdges(chat)
        val body = JSONObject().apply {
            put("model", model)
            val budget = when (reasoning) {
                ReasoningLevel.LOW -> 1024
                ReasoningLevel.MEDIUM -> 4096
                ReasoningLevel.HIGH -> 8192
                else -> 0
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
        val normalized = ensureUserEdges(contents)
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
                                if (reasoning != ReasoningLevel.OFF) {
                                    thinking.put("thinkingLevel", reasoning.id)
                                    extra = 4096
                                }
                            }
                            is25Pro -> {
                                if (reasoning != ReasoningLevel.OFF) {
                                    val budget = when (reasoning) {
                                        ReasoningLevel.LOW -> 1024
                                        ReasoningLevel.MEDIUM -> 8192
                                        else -> 32768
                                    }
                                    thinking.put("thinkingBudget", budget)
                                    extra = budget
                                }
                            }
                            else -> {
                                val budget = when (reasoning) {
                                    ReasoningLevel.OFF -> 0
                                    ReasoningLevel.LOW -> 1024
                                    ReasoningLevel.MEDIUM -> 8192
                                    else -> 24576
                                }
                                thinking.put("thinkingBudget", budget)
                                extra = budget
                            }
                        }
                        if (thinking.length() > 0) {
                            if (reasoning != ReasoningLevel.OFF) {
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
    private fun ensureUserEdges(messages: JSONArray): JSONArray {
        val out = JSONArray()
        if (messages.length() == 0 || messages.getJSONObject(0).optString("role") != "user") {
            out.put(JSONObject().put("role", "user").put("content", "Continue."))
        }
        for (i in 0 until messages.length()) {
            out.put(messages.getJSONObject(i))
        }
        if (out.length() == 0 || out.getJSONObject(out.length() - 1).optString("role") != "user") {
            out.put(JSONObject().put("role", "user").put("content", "Continue."))
        }
        return out
    }

    private fun parseOpenAi(body: String): String {
        val choices = JSONObject(body).optJSONArray("choices") ?: return ""
        if (choices.length() == 0) return ""
        val message = choices.getJSONObject(0).optJSONObject("message") ?: return ""
        val content = message.opt("content")
        val text = when (content) {
            is String -> content
            is JSONArray -> buildString {
                for (i in 0 until content.length()) {
                    val part = content.optJSONObject(i) ?: continue
                    val value = part.optString("text")
                    if (value.isNotBlank()) append(value)
                }
            }
            else -> ""
        }
        // Пустой content при непустом reasoning_content означает, что модель
        // потратила весь лимит на рассуждения; это ошибка бюджета, не ответ.
        return text
    }

    private fun parseClaude(body: String): String {
        val blocks = JSONObject(body).optJSONArray("content") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until blocks.length()) {
            val block = blocks.getJSONObject(i)
            if (block.optString("type") == "text") {
                (block.opt("text") as? String)?.let { sb.append(it) }
            }
        }
        return sb.toString()
    }

    private fun parseGemini(body: String): String {
        val json = JSONObject(body)
        val candidates = json.optJSONArray("candidates") ?: return ""
        if (candidates.length() == 0) {
            val reason = json.optJSONObject("promptFeedback")?.optString("blockReason")
            if (!reason.isNullOrBlank()) {
                throw Exception(AppText.f("Gemini: запрос заблокирован ({0})", reason))
            }
            return ""
        }
        val candidate = candidates.getJSONObject(0)
        val parts = candidate.optJSONObject("content")?.optJSONArray("parts")
        val sb = StringBuilder()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val part = parts.getJSONObject(i)
                if (part.optBoolean("thought", false)) continue
                (part.opt("text") as? String)?.let { sb.append(it) }
            }
        }
        if (sb.isEmpty()) {
            val finish = candidate.optString("finishReason")
            if (finish.isNotBlank() && finish != "STOP") {
                throw Exception("Gemini: finishReason=$finish")
            }
        }
        return sb.toString()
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

