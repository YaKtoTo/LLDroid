package com.lldroid.agent

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Web search and page fetch for the agent. Search uses a configured
 * agent-oriented provider (SearXNG, Tavily, Brave, Serper); the no-key
 * DuckDuckGo/Bing chain is only a fallback.
 */
object WebTools {
    data class SearchResult(val title: String, val url: String, val snippet: String)

    private const val MAX_PAGE_BYTES = 2_000_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun search(query: String, maxResults: Int = 5): List<SearchResult> =
        withContext(Dispatchers.IO) {
            val q = query.trim().take(400)
            if (q.isBlank()) return@withContext emptyList()
            val limit = maxResults.coerceIn(1, 10)
            val provider = SettingsManager.searchProvider
            Log.d("LLDroid", "web_search provider=${provider.id}")
            when (provider) {
                SearchProvider.SEARXNG -> searxng(q, limit)
                SearchProvider.DEEPSEEK -> deepseek(q, limit)
                SearchProvider.TAVILY -> tavily(q, limit)
                SearchProvider.EXA -> exa(q, limit)
                SearchProvider.BRAVE -> brave(q, limit)
                SearchProvider.SERPER -> serper(q, limit)
                SearchProvider.DUCKDUCKGO -> fallbackSearch(q, limit)
            }
        }

    private fun fallbackSearch(query: String, limit: Int): List<SearchResult> {
        val duck = runCatching { duckDuckGo(query) }.getOrDefault(emptyList())
        if (duck.isNotEmpty()) return duck.take(limit)
        val bing = runCatching { bing(query) }.getOrDefault(emptyList())
        if (bing.isNotEmpty()) return bing.take(limit)
        return runCatching { duckDuckGoInstant(query) }.getOrDefault(emptyList()).take(limit)
    }

    private fun searxng(query: String, limit: Int): List<SearchResult> {
        val base = SettingsManager.searchEndpoint.trim().trimEnd('/')
        if (base.isBlank()) {
            throw IllegalStateException(
                "SearXNG endpoint is not set (Settings → Web search)",
            )
        }
        val url = "$base/search?q=" + URLEncoder.encode(query, "UTF-8") +
            "&format=json&language=all&safesearch=0"
        val (code, body) = execute(
            Request.Builder().url(url).header("User-Agent", USER_AGENT).build(),
        )
        if (code !in 200..299) {
            throw IllegalStateException(
                "SearXNG HTTP $code: ${body.take(200)}. " +
                    "Enable json in searxng settings.yml (search.formats).",
            )
        }
        val json = JSONObject(body)
        val results = json.optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            if (title.isBlank() || link.isBlank()) continue
            val snippet = item.optString("content").trim()
            out += SearchResult(title, link, snippet)
            if (out.size >= limit) break
        }
        return out
    }

    private fun deepseek(query: String, limit: Int): List<SearchResult> {
        val key = SettingsManager.apiKey(LlmProvider.DEEPSEEK)
        if (key.isBlank()) {
            throw IllegalStateException("DeepSeek API key is not set (Settings → API)")
        }
        val payload = JSONObject().apply {
            put("query", query.take(128))
            put("count", limit)
            put("need_content", false)
        }
        val request = Request.Builder()
            .url("https://api.deepseek.com/v1/tools/search")
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        val (code, body) = execute(request)
        if (code !in 200..299) {
            throw IllegalStateException("DeepSeek Search HTTP $code: ${body.take(200)}")
        }
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            if (title.isBlank() || link.isBlank()) continue
            val summary = item.optString("summary").trim()
            val snippet = summary.ifBlank { item.optString("snippet").trim() }
            val site = if (item.isNull("site_name")) "" else item.optString("site_name").trim()
            val date = if (item.isNull("date")) "" else item.optString("date").trim().take(10)
            val meta = listOf(site, date).filter { it.isNotBlank() }.joinToString(", ")
            out += SearchResult(title, link, if (meta.isBlank()) snippet else "[$meta] $snippet")
            if (out.size >= limit) break
        }
        return out
    }

    private fun tavily(query: String, limit: Int): List<SearchResult> {
        val key = SettingsManager.searchApiKey
        if (key.isBlank()) {
            throw IllegalStateException("Tavily API key is not set (Settings → Web search)")
        }
        val payload = JSONObject().apply {
            put("query", query)
            put("max_results", limit)
            put("search_depth", "basic")
            put("include_answer", false)
            put("include_raw_content", false)
        }
        val request = Request.Builder()
            .url("https://api.tavily.com/search")
            .header("Authorization", "Bearer $key")
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        val (code, body) = execute(request)
        if (code !in 200..299) {
            throw IllegalStateException("Tavily HTTP $code: ${body.take(200)}")
        }
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            if (title.isBlank() || link.isBlank()) continue
            out += SearchResult(title, link, item.optString("content").trim())
            if (out.size >= limit) break
        }
        return out
    }

    private fun exa(query: String, limit: Int): List<SearchResult> {
        val key = SettingsManager.searchApiKey
        if (key.isBlank()) {
            throw IllegalStateException("Exa API key is not set (Settings → Web search)")
        }
        val payload = JSONObject().apply {
            put("query", query)
            put("numResults", limit)
            put("type", "auto")
            put("contents", JSONObject().put("text", JSONObject().put("maxCharacters", 600)))
        }
        val request = Request.Builder()
            .url("https://api.exa.ai/search")
            .header("x-api-key", key)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        val (code, body) = execute(request)
        if (code !in 200..299) {
            throw IllegalStateException("Exa HTTP $code: ${body.take(200)}")
        }
        val results = JSONObject(body).optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            if (title.isBlank() || link.isBlank()) continue
            val text = item.optString("text").trim()
            out += SearchResult(title, link, text.take(300))
            if (out.size >= limit) break
        }
        return out
    }

    private fun brave(query: String, limit: Int): List<SearchResult> {
        val key = SettingsManager.searchApiKey
        if (key.isBlank()) {
            throw IllegalStateException("Brave API key is not set (Settings → Web search)")
        }
        val url = "https://api.search.brave.com/res/v1/web/search?q=" +
            URLEncoder.encode(query, "UTF-8") + "&count=$limit"
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("X-Subscription-Token", key)
            .build()
        val (code, body) = execute(request)
        if (code !in 200..299) {
            throw IllegalStateException("Brave HTTP $code: ${body.take(200)}")
        }
        val web = JSONObject(body).optJSONObject("web") ?: return emptyList()
        val results = web.optJSONArray("results") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("url").trim()
            if (title.isBlank() || link.isBlank()) continue
            out += SearchResult(title, link, item.optString("description").trim())
            if (out.size >= limit) break
        }
        return out
    }

    private fun serper(query: String, limit: Int): List<SearchResult> {
        val key = SettingsManager.searchApiKey
        if (key.isBlank()) {
            throw IllegalStateException("Serper API key is not set (Settings → Web search)")
        }
        val payload = JSONObject().apply {
            put("q", query)
            put("num", limit)
        }
        val request = Request.Builder()
            .url("https://google.serper.dev/search")
            .header("X-API-KEY", key)
            .header("Content-Type", "application/json")
            .post(payload.toString().toRequestBody(jsonMediaType))
            .build()
        val (code, body) = execute(request)
        if (code !in 200..299) {
            throw IllegalStateException("Serper HTTP $code: ${body.take(200)}")
        }
        val results = JSONObject(body).optJSONArray("organic") ?: return emptyList()
        val out = mutableListOf<SearchResult>()
        for (i in 0 until results.length()) {
            val item = results.optJSONObject(i) ?: continue
            val title = item.optString("title").trim()
            val link = item.optString("link").trim()
            if (title.isBlank() || link.isBlank()) continue
            out += SearchResult(title, link, item.optString("snippet").trim())
            if (out.size >= limit) break
        }
        return out
    }

    suspend fun fetchImage(url: String, maxBytes: Int = 5_000_000): ByteArray? =
        withContext(Dispatchers.IO) {
            val parsed = url.trim().toHttpUrlOrNull() ?: return@withContext null
            if (parsed.scheme != "http" && parsed.scheme != "https") {
                return@withContext null
            }
            if (isPrivateHost(parsed.host)) return@withContext null
            val request = Request.Builder()
                .url(parsed)
                .header("User-Agent", USER_AGENT)
                .header("Accept", "image/*")
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return@withContext null
                    if (isPrivateHost(response.request.url.host)) return@withContext null
                    val type = response.header("Content-Type").orEmpty()
                    if (!type.startsWith("image/", ignoreCase = true)) {
                        return@withContext null
                    }
                    val body = response.body ?: return@withContext null
                    if (body.contentLength() > maxBytes) return@withContext null
                    val bytes = readLimited(body.byteStream(), maxBytes)
                    if (bytes.size > maxBytes) return@withContext null
                    bytes
                }
            } catch (_: Exception) {
                null
            }
        }

    private fun execute(request: Request): Pair<Int, String> {
        return client.newCall(request).execute().use { response ->
            response.code to (response.body?.string() ?: "")
        }
    }

    suspend fun fetch(url: String, maxChars: Int = 8000, rawHtml: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val parsed = url.trim().toHttpUrlOrNull()
                ?: return@withContext "ERROR: Invalid URL"
            if (parsed.scheme != "http" && parsed.scheme != "https") {
                return@withContext "ERROR: Only http/https URLs are allowed"
            }
            if (isPrivateHost(parsed.host) && !SettingsManager.allowLocalWeb) {
                return@withContext "ERROR: Local/private network URLs are blocked. " +
                    "Enable Settings → Web → Allow local hosts."
            }
            val request = Request.Builder()
                .url(parsed)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Language", "en-US,en;q=0.9,ru;q=0.8")
                .build()
            try {
                client.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        return@withContext "ERROR: HTTP ${response.code} for ${response.request.url}"
                    }
                    val finalHost = response.request.url.host
                    if (isPrivateHost(finalHost) && !SettingsManager.allowLocalWeb) {
                        return@withContext "ERROR: Redirect to a local/private host is blocked"
                    }
                    val contentType = response.header("Content-Type").orEmpty()
                    val body = response.body ?: return@withContext "ERROR: Empty response"
                    if (body.contentLength() > MAX_PAGE_BYTES) {
                        return@withContext "ERROR: Page is too large (${body.contentLength()} bytes)"
                    }
                    val bytes = readLimited(body.byteStream(), MAX_PAGE_BYTES)
                    val text = bytes.toString(Charsets.UTF_8)
                    val limit = maxChars.coerceIn(500, 20000)
                    if (contentType.contains("html", ignoreCase = true) ||
                        text.trimStart().startsWith("<")
                    ) {
                        val doc = Jsoup.parse(text, response.request.url.toString())
                        doc.select("script, style, noscript, svg, iframe").remove()
                        if (rawHtml) {
                            return@withContext text.take(limit) +
                                if (text.length > limit) "\n...[truncated at $limit chars]" else ""
                        }
                        val title = doc.title().ifBlank { parsed.host }
                        val bodyText = doc.body()?.text().orEmpty()
                        return@withContext buildString {
                            append("URL: ${response.request.url}\n")
                            append("Title: $title\n\n")
                            append(bodyText)
                        }.take(limit) +
                            if (bodyText.length > limit) "\n...[truncated at $limit chars]" else ""
                    }
                    if (contentType.contains("image", ignoreCase = true) ||
                        contentType.contains("octet-stream", ignoreCase = true)
                    ) {
                        return@withContext "ERROR: Binary content ($contentType, ${bytes.size} bytes) is not shown"
                    }
                    text.take(limit) +
                        if (text.length > limit) "\n...[truncated at $limit chars]" else ""
                }
            } catch (e: Exception) {
                "ERROR: Fetch failed: ${e.message}"
            }
        }

    private fun duckDuckGo(query: String): List<SearchResult> {
        val url = "https://html.duckduckgo.com/html/?q=" +
            URLEncoder.encode(query, "UTF-8")
        val html = getText(url) ?: return emptyList()
        val doc = Jsoup.parse(html, "https://html.duckduckgo.com")
        val results = mutableListOf<SearchResult>()
        for (result in doc.select("div.result")) {
            val link = result.selectFirst("a.result__a") ?: continue
            val title = link.text().trim()
            if (title.isBlank()) continue
            val href = resolveDuckDuckGo(link.attr("href"))
            if (href.isBlank()) continue
            val snippet = result.selectFirst(".result__snippet")?.text()?.trim().orEmpty()
            results += SearchResult(title, href, snippet)
            if (results.size >= 10) break
        }
        return results
    }

    private fun bing(query: String): List<SearchResult> {
        val url = "https://www.bing.com/search?q=" +
            URLEncoder.encode(query, "UTF-8") + "&setlang=en&cc=us"
        val html = getText(url) ?: return emptyList()
        val doc = Jsoup.parse(html, "https://www.bing.com")
        val results = mutableListOf<SearchResult>()
        for (item in doc.select("li.b_algo")) {
            val link = item.selectFirst("h2 a") ?: continue
            val title = link.text().trim()
            if (title.isBlank()) continue
            val href = link.absUrl("href")
            if (href.isBlank()) continue
            val snippet = item.selectFirst(".b_caption p")?.text()?.trim()
                ?: item.selectFirst("p")?.text()?.trim().orEmpty()
            results += SearchResult(title, href, snippet)
            if (results.size >= 10) break
        }
        return results
    }

    private fun duckDuckGoInstant(query: String): List<SearchResult> {
        val url = "https://api.duckduckgo.com/?q=" +
            URLEncoder.encode(query, "UTF-8") +
            "&format=json&no_html=1&skip_disambig=1"
        val text = getText(url) ?: return emptyList()
        val json = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        val results = mutableListOf<SearchResult>()
        val heading = json.optString("Heading")
        val abstract = json.optString("AbstractText")
        val abstractUrl = json.optString("AbstractURL")
        if (abstract.isNotBlank() && abstractUrl.isNotBlank()) {
            results += SearchResult(
                heading.ifBlank { abstractUrl },
                abstractUrl,
                abstract,
            )
        }
        val topics = json.optJSONArray("RelatedTopics") ?: return results
        for (i in 0 until topics.length()) {
            val topic = topics.optJSONObject(i) ?: continue
            val textValue = topic.optString("Text")
            val firstUrl = topic.optString("FirstURL")
            if (textValue.isNotBlank() && firstUrl.isNotBlank()) {
                results += SearchResult(textValue.take(80), firstUrl, textValue)
            }
            if (results.size >= 10) break
        }
        return results
    }

    private fun getText(url: String): String? {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept-Language", "en-US,en;q=0.9,ru;q=0.8")
            .build()
        return client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentLength() > MAX_PAGE_BYTES) return null
            readLimited(body.byteStream(), MAX_PAGE_BYTES).toString(Charsets.UTF_8)
        }
    }

    private fun resolveDuckDuckGo(href: String): String {
        val normalized = if (href.startsWith("//")) "https:$href" else href
        val http = normalized.toHttpUrlOrNull() ?: return ""
        val target = http.queryParameter("uddg") ?: return http.toString()
        return target
    }

    private fun isPrivateHost(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "0.0.0.0") return true
        if (h.endsWith(".local") || h.endsWith(".internal")) return true
        if (h.startsWith("10.") || h.startsWith("127.") || h.startsWith("169.254.")) {
            return true
        }
        if (h.startsWith("192.168.")) return true
        if (h.startsWith("172.")) {
            val second = h.split(".").getOrNull(1)?.toIntOrNull() ?: return false
            return second in 16..31
        }
        return false
    }

    private fun readLimited(input: InputStream, max: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (total < max) {
            val read = input.read(buffer)
            if (read <= 0) break
            val take = minOf(read, max - total)
            out.write(buffer, 0, take)
            total += take
        }
        return out.toByteArray()
    }
}
