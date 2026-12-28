package com.lldroid.agent

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * Каталог context window моделей из models.dev — тот же источник, которым
 * пользуется OpenCode. Провайдеры (особенно NVIDIA NIM) не сообщают окно
 * в `/models`, поэтому берём его из каталога:
 * 1. встроенный компактный снимок [ASSET_NAME] (работает офлайн);
 * 2. обновление `https://models.dev/api.json` раз в сутки в кэш приложения.
 *
 * Приоритет в [ContextWindow.resolve]: сохранённое значение от провайдера/overflow →
 * каталог models.dev → семейная эвристика.
 */
internal object ModelsDevCatalog {
    private const val TAG = "LLDroid"
    private const val ASSET_NAME = "models_dev_contexts.json"
    private const val CACHE_FILE = "models_dev_contexts.json"
    private const val REASONING_ASSET = "models_dev_reasoning.json"
    private const val REASONING_CACHE_FILE = "models_dev_reasoning.json"
    private const val CACHE_AT_FILE = "models_dev_contexts.at"
    private const val CATALOG_URL = "https://models.dev/api.json"
    private const val REFRESH_TTL_MS = 24 * 60 * 60 * 1000L
    private const val RETRY_MIN_MS = 2 * 60 * 1000L

    @Volatile private var contexts: Map<String, Int> = emptyMap()
    @Volatile private var reasoning: Map<String, ReasoningOptions> = emptyMap()
    @Volatile private var loaded = false
    @Volatile private var appContext: Context? = null
    @Volatile private var refreshing = false
    @Volatile private var lastAttemptAt = 0L

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val client = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (!loaded) {
            synchronized(this) {
                if (!loaded) {
                    contexts = loadBundled(ctx)
                    reasoning = loadBundledReasoning(ctx)
                    loaded = true
                }
            }
        }
        val appUpdatedAt = try {
            ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime
        } catch (_: Exception) {
            0L
        }
        try {
            val cache = File(ctx.filesDir, CACHE_FILE)
            if (cache.exists() && cache.length() > 0 &&
                shouldUseCache(cache.lastModified(), appUpdatedAt)
            ) {
                val parsed = parseContextMap(cache.readText())
                if (parsed.isNotEmpty()) contexts = parsed
            }
        } catch (e: Exception) {
            Log.w(TAG, "models.dev cache load failed: ${e.message}")
        }
        try {
            val cache = File(ctx.filesDir, REASONING_CACHE_FILE)
            if (cache.exists() && cache.length() > 0 &&
                shouldUseCache(cache.lastModified(), appUpdatedAt)
            ) {
                val parsed = parseReasoningMap(cache.readText())
                if (parsed.isNotEmpty()) reasoning = parsed
            }
        } catch (e: Exception) {
            Log.w(TAG, "models.dev reasoning cache load failed: ${e.message}")
        }
        refreshIfStale()
    }

    /** Кэш старше установленного APK отбрасываем: встроенный каталог новее. */
    internal fun shouldUseCache(cacheModifiedMs: Long, appUpdatedMs: Long): Boolean =
        appUpdatedMs <= 0L || cacheModifiedMs >= appUpdatedMs

    fun contextFor(provider: ProviderConfig, model: String): Int? =
        lookup(contexts, provider, model)

    fun reasoningFor(provider: ProviderConfig, model: String): ReasoningOptions? =
        lookupReasoning(reasoning, provider, model)

    /** Поиск окна в компактной карте `provider|model -> context`. */
    internal fun lookup(
        map: Map<String, Int>,
        provider: ProviderConfig,
        model: String,
    ): Int? {
        val m = model.trim()
        if (m.isEmpty() || map.isEmpty()) return null
        val pid = catalogProviderId(provider)
        direct(map, pid, m)?.let { return it }
        direct(map, pid, m.lowercase())?.let { return it }
        if (!m.contains('/')) {
            val matches = map.entries
                .filter { (k, _) ->
                    k.startsWith("$pid|") &&
                        k.substringAfter('|').substringAfterLast('/').lowercase() == m.lowercase()
                }
                .map { it.value }
                .distinct()
            if (matches.size == 1) return matches.single()
        }
        if (provider.kind == ProviderKind.CUSTOM_OPENAI) {
            val matches = map.entries
                .filter { (k, _) -> k.substringAfter('|') == m }
                .map { it.value }
                .distinct()
            if (matches.size == 1) return matches.single()
            map["nvidia|$m"]?.let { return it }
        }
        return null
    }

    private fun direct(map: Map<String, Int>, pid: String, model: String): Int? =
        map["$pid|$model"] ?: map["$pid|${model.removePrefix("models/")}"]

    /** Поиск reasoning-опций по тем же правилам, что и окно контекста. */
    internal fun lookupReasoning(
        map: Map<String, ReasoningOptions>,
        provider: ProviderConfig,
        model: String,
    ): ReasoningOptions? {
        val m = model.trim()
        if (m.isEmpty() || map.isEmpty()) return null
        val pid = catalogProviderId(provider)
        map["$pid|$m"]?.let { return it }
        map["$pid|${m.removePrefix("models/")}"]?.let { return it }
        if (!m.contains('/')) {
            val matches = map.entries
                .filter { (k, _) ->
                    k.startsWith("$pid|") &&
                        k.substringAfter('|').substringAfterLast('/').equals(m, ignoreCase = true)
                }
                .map { it.value }
                .distinct()
            if (matches.size == 1) return matches.single()
        }
        if (provider.kind == ProviderKind.CUSTOM_OPENAI) {
            val matches = map.entries
                .filter { (k, _) -> k.substringAfter('|') == m }
                .map { it.value }
                .distinct()
            if (matches.size == 1) return matches.single()
            map["nvidia|$m"]?.let { return it }
        }
        return null
    }

    internal fun catalogProviderId(provider: ProviderConfig): String = when (provider.kind) {
        ProviderKind.GEMINI -> "google"
        ProviderKind.CLAUDE -> "anthropic"
        ProviderKind.OPENAI -> "openai"
        ProviderKind.DEEPSEEK -> "deepseek"
        ProviderKind.NVIDIA -> "nvidia"
        ProviderKind.CUSTOM_OPENAI -> provider.id.trim().lowercase()
    }

    internal fun parseContextMap(text: String): Map<String, Int> {
        val obj = try {
            JSONObject(text)
        } catch (_: Exception) {
            return emptyMap()
        }
        val out = HashMap<String, Int>(obj.length().coerceAtLeast(16))
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.optInt(key, 0)
            if (value in ContextWindow.MIN_TOKENS..ContextWindow.MAX_TOKENS) {
                out[key] = value
            }
        }
        return out
    }

    /** Разбор ответа models.dev `/api.json` в компактную карту контекстов. */
    internal fun parseModelsDevApi(json: String): Map<String, Int> {
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return emptyMap()
        }
        val out = HashMap<String, Int>(12_000)
        val providers = root.keys()
        while (providers.hasNext()) {
            val pid = providers.next()
            val provider = root.optJSONObject(pid) ?: continue
            val models = provider.optJSONObject("models") ?: continue
            val modelKeys = models.keys()
            while (modelKeys.hasNext()) {
                val mid = modelKeys.next()
                val model = models.optJSONObject(mid) ?: continue
                val limit = model.optJSONObject("limit") ?: continue
                val ctx = limit.optInt("context", 0)
                if (ctx in ContextWindow.MIN_TOKENS..ContextWindow.MAX_TOKENS) {
                    out["$pid|$mid"] = ctx
                }
            }
        }
        return out
    }

    /** Разбор reasoning-уровней (`reasoning_options`) из models.dev `/api.json`. */
    internal fun parseModelsDevReasoning(json: String): Map<String, ReasoningOptions> {
        val root = try {
            JSONObject(json)
        } catch (_: Exception) {
            return emptyMap()
        }
        val out = HashMap<String, ReasoningOptions>(12_000)
        val providers = root.keys()
        while (providers.hasNext()) {
            val pid = providers.next()
            val provider = root.optJSONObject(pid) ?: continue
            val models = provider.optJSONObject("models") ?: continue
            val modelKeys = models.keys()
            while (modelKeys.hasNext()) {
                val mid = modelKeys.next()
                val model = models.optJSONObject(mid) ?: continue
                val options = ReasoningOptions.parseModel(model) ?: continue
                out["$pid|$mid"] = options
            }
        }
        return out
    }

    internal fun parseReasoningMap(text: String): Map<String, ReasoningOptions> {
        val obj = try {
            JSONObject(text)
        } catch (_: Exception) {
            return emptyMap()
        }
        val out = HashMap<String, ReasoningOptions>(obj.length().coerceAtLeast(16))
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            val value = obj.optJSONObject(key) ?: continue
            ReasoningOptions.fromCompactJson(value)?.let { out[key] = it }
        }
        return out
    }

    private fun reasoningToCompact(map: Map<String, ReasoningOptions>): JSONObject =
        JSONObject().apply {
            map.forEach { (key, value) -> put(key, value.toCompactJson()) }
        }

    fun refreshIfStale(force: Boolean = false) {
        val ctx = appContext ?: return
        val now = System.currentTimeMillis()
        val cacheAt = try {
            File(ctx.filesDir, CACHE_AT_FILE)
                .takeIf { it.exists() }
                ?.readText()
                ?.trim()
                ?.toLongOrNull() ?: 0L
        } catch (_: Exception) {
            0L
        }
        synchronized(this) {
            if (!force && cacheAt > 0 && now - cacheAt < REFRESH_TTL_MS) return
            if (!force && now - lastAttemptAt < RETRY_MIN_MS) return
            if (refreshing) return
            refreshing = true
            lastAttemptAt = now
        }
        scope.launch {
            try {
                val request = Request.Builder()
                    .url(CATALOG_URL)
                    .header("Accept", "application/json")
                    .build()
                val body = client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) throw Exception("HTTP ${response.code}")
                    response.body?.string() ?: ""
                }
                val parsed = parseModelsDevApi(body)
                val parsedReasoning = parseModelsDevReasoning(body)
                if (parsed.isNotEmpty()) {
                    val compact = JSONObject()
                    parsed.forEach { (key, value) -> compact.put(key, value) }
                    val tmp = File.createTempFile(CACHE_FILE + ".", ".tmp", ctx.filesDir)
                    try {
                        tmp.writeText(compact.toString())
                        val target = File(ctx.filesDir, CACHE_FILE)
                        if (!tmp.renameTo(target)) {
                            target.writeText(compact.toString())
                            tmp.delete()
                        }
                    } finally {
                        if (tmp.exists()) tmp.delete()
                    }
                    val reasoningText = reasoningToCompact(parsedReasoning).toString()
                    val rtmp = File.createTempFile(
                        REASONING_CACHE_FILE + ".",
                        ".tmp",
                        ctx.filesDir,
                    )
                    try {
                        rtmp.writeText(reasoningText)
                        val rtarget = File(ctx.filesDir, REASONING_CACHE_FILE)
                        if (!rtmp.renameTo(rtarget)) {
                            rtarget.writeText(reasoningText)
                            rtmp.delete()
                        }
                    } finally {
                        if (rtmp.exists()) rtmp.delete()
                    }
                    File(ctx.filesDir, CACHE_AT_FILE).writeText(now.toString())
                    contexts = parsed
                    if (parsedReasoning.isNotEmpty()) reasoning = parsedReasoning
                    Log.d(
                        TAG,
                        "models.dev catalog updated: ${parsed.size} contexts, " +
                            "${parsedReasoning.size} reasoning entries",
                    )
                    Handler(Looper.getMainLooper()).post {
                        try {
                            AgentSession.refreshContextUsage()
                        } catch (_: Exception) {
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "models.dev refresh failed: ${e.message}")
            } finally {
                synchronized(this@ModelsDevCatalog) {
                    refreshing = false
                }
            }
        }
    }

    private fun loadBundled(ctx: Context): Map<String, Int> = try {
        ctx.assets.open(ASSET_NAME).bufferedReader().use { parseContextMap(it.readText()) }
    } catch (e: Exception) {
        Log.w(TAG, "models.dev bundled catalog load failed: ${e.message}")
        emptyMap()
    }

    private fun loadBundledReasoning(ctx: Context): Map<String, ReasoningOptions> = try {
        ctx.assets.open(REASONING_ASSET).bufferedReader().use { parseReasoningMap(it.readText()) }
    } catch (e: Exception) {
        Log.w(TAG, "models.dev bundled reasoning load failed: ${e.message}")
        emptyMap()
    }
}
