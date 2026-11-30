package com.lldroid.agent

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Web search and page fetch for the agent. Uses several no-key search methods
 * with fallbacks, like OpenCode's websearch/webfetch pair.
 */
object WebTools {
    data class SearchResult(val title: String, val url: String, val snippet: String)

    private const val MAX_PAGE_BYTES = 2_000_000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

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
            val duck = runCatching { duckDuckGo(q) }.getOrDefault(emptyList())
            if (duck.isNotEmpty()) return@withContext duck.take(limit)
            val bing = runCatching { bing(q) }.getOrDefault(emptyList())
            if (bing.isNotEmpty()) return@withContext bing.take(limit)
            runCatching { duckDuckGoInstant(q) }.getOrDefault(emptyList()).take(limit)
        }

    suspend fun fetch(url: String, maxChars: Int = 8000, rawHtml: Boolean = false): String =
        withContext(Dispatchers.IO) {
            val parsed = url.trim().toHttpUrlOrNull()
                ?: return@withContext "ERROR: Invalid URL"
            if (parsed.scheme != "http" && parsed.scheme != "https") {
                return@withContext "ERROR: Only http/https URLs are allowed"
            }
            if (isPrivateHost(parsed.host)) {
                return@withContext "ERROR: Local/private network URLs are blocked"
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
                    if (isPrivateHost(finalHost)) {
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
