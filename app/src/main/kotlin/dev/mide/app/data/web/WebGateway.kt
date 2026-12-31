package dev.mide.app.data.web

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.HttpHeaders
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayOutputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import javax.inject.Inject
import javax.inject.Singleton

data class FetchedPage(
    val finalUrl: String,
    val title: String?,
    val text: String,
    val truncated: Boolean,
    val contentType: String,
)

data class SearchHit(val title: String, val url: String, val snippet: String)

data class DownloadedBytes(
    val finalUrl: String,
    val bytes: ByteArray,
    val contentType: String,
)

/**
 * HTTP gateway for agent web tools. Blocks private/loopback/link-local addresses on every
 * redirect so cleartext access granted to local model endpoints cannot be abused via web_fetch.
 */
@Singleton
class WebGateway @Inject constructor() {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val http = HttpClient(OkHttp) {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 10_000
            socketTimeoutMillis = 20_000
            requestTimeoutMillis = 30_000
        }
    }

    suspend fun fetch(url: String, maxChars: Int = 12_000): FetchedPage = withContext(Dispatchers.IO) {
        val response = requestWithRedirects(url, MAX_FETCH_BYTES)
        val raw = response.bytes.toString(Charsets.UTF_8)
        val type = response.contentType.lowercase()
        val (title, text) = if ("html" in type || "xhtml" in type) {
            HtmlTextExtractor.extract(raw)
        } else {
            null to raw
        }
        val cap = maxChars.coerceIn(500, 40_000)
        FetchedPage(
            finalUrl = response.finalUrl,
            title = title,
            text = text.take(cap),
            truncated = text.length > cap || response.truncated,
            contentType = response.contentType,
        )
    }

    suspend fun download(url: String, maxBytes: Int = MAX_DOWNLOAD_BYTES): DownloadedBytes =
        withContext(Dispatchers.IO) {
            val response = requestWithRedirects(url, maxBytes.coerceIn(1024, MAX_DOWNLOAD_BYTES))
            DownloadedBytes(response.finalUrl, response.bytes, response.contentType)
        }

    suspend fun search(query: String, maxResults: Int = 8, searxngBase: String = ""): List<SearchHit> =
        withContext(Dispatchers.IO) {
            val cap = maxResults.coerceIn(1, 15)
            val endpoint = searxngBase.trim().trimEnd('/')
            if (endpoint.isNotEmpty()) {
                val url = "$endpoint/search?q=${encode(query)}&format=json"
                require(validScheme(url, allowHttp = true)) { "SearXNG URL must be http(s)" }
                val response = requestWithRedirects(url, MAX_FETCH_BYTES, allowPrivateFirstHop = true)
                val root = runCatching { json.parseToJsonElement(response.bytes.toString(Charsets.UTF_8)).jsonObject }
                    .getOrElse { throw IllegalStateException("Invalid SearXNG JSON response") }
                val results = root["results"]?.jsonArray ?: emptyList()
                return@withContext results.take(cap).mapNotNull { item ->
                    val obj = runCatching { item.jsonObject }.getOrNull() ?: return@mapNotNull null
                    val link = obj["url"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    SearchHit(
                        title = obj["title"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { link },
                        url = link,
                        snippet = obj["content"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                    )
                }
            }
            val url = "https://html.duckduckgo.com/html/?q=${encode(query)}"
            val response = requestWithRedirects(url, MAX_FETCH_BYTES)
            HtmlTextExtractor.parseSearchResults(response.bytes.toString(Charsets.UTF_8), cap)
        }

    private suspend fun requestWithRedirects(
        startUrl: String,
        maxBytes: Int,
        allowPrivateFirstHop: Boolean = false,
    ): RawResponse {
        var current = startUrl
        for (hop in 0..4) {
            if (hop == 0 && allowPrivateFirstHop) {
                require(validScheme(current, allowHttp = true)) { "Only http(s) URLs are allowed" }
            } else {
                validatePublicUrl(current, allowHttp = false)
            }
            val response = http.get(current) {
                header(HttpHeaders.UserAgent, "MIde/0.1 (Android agent)")
                header(HttpHeaders.Accept, "text/html,application/xhtml+xml,text/plain,application/json;q=0.9,*/*;q=0.5")
            }
            val status = response.status.value
            if (status in 300..399) {
                val location = response.headers[HttpHeaders.Location]
                    ?: throw IllegalStateException("Redirect without Location header ($status)")
                val resolved = URI(current).resolve(location)?.toString()
                    ?: throw IllegalArgumentException("Invalid redirect: $location")
                require(resolved != current) { "Redirect loop at $current" }
                current = resolved
                continue
            }
            if (status !in 200..299) {
                throw IllegalStateException("HTTP $status for $current")
            }
            val type = response.headers[HttpHeaders.ContentType]?.substringBefore(';')?.trim().orEmpty()
            val channel = response.bodyAsChannel()
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            var truncated = false
            while (true) {
                val n = channel.readAvailable(buffer)
                if (n < 0) break
                val allowed = minOf(n, maxBytes - total)
                if (allowed > 0) out.write(buffer, 0, allowed)
                total += n
                if (total >= maxBytes) {
                    truncated = true
                    break
                }
            }
            return RawResponse(current, out.toByteArray(), type.ifBlank { "application/octet-stream" }, truncated)
        }
        throw IllegalStateException("Too many redirects")
    }

    private data class RawResponse(
        val finalUrl: String,
        val bytes: ByteArray,
        val contentType: String,
        val truncated: Boolean,
    )

    private fun validScheme(raw: String, allowHttp: Boolean): Boolean {
        val url = runCatching { URL(raw.trim()) }.getOrElse { return false }
        val scheme = url.protocol.lowercase()
        return scheme == "https" || (allowHttp && scheme == "http")
    }

    private fun validatePublicUrl(raw: String, allowHttp: Boolean = false) {
        val url = runCatching { URL(raw.trim()) }
            .getOrElse { throw IllegalArgumentException("Invalid URL: $raw") }
        require(url.protocol == "https" || (allowHttp && url.protocol == "http")) {
            "Only https URLs are allowed (except a configured SearXNG endpoint)"
        }
        val host = url.host.lowercase()
        require(host.isNotBlank() && !host.endsWith(".local") && !host.endsWith(".internal")) {
            "Blocked local hostname: $host"
        }
        val addresses = runCatching { InetAddress.getAllByName(host) }
            .getOrElse { throw IllegalArgumentException("Cannot resolve host: $host") }
        require(addresses.isNotEmpty() && addresses.all(::isPublicAddress)) {
            "Blocked private or loopback address for $host"
        }
    }

    private fun isPublicAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isMulticastAddress ||
            addr.isAnyLocalAddress || addr.isSiteLocalAddress
        ) return false
        val b = addr.address
        if (addr is Inet6Address) {
            // fc00::/7 unique local, fe80::/10 link local, ::ffff:0:0/96 IPv4-mapped
            if (b[0] == 0xfc.toByte() || b[0] == 0xfd.toByte()) return false
            if (b[0] == 0xfe.toByte() && (b[1].toInt() and 0xc0) == 0x80) return false
            if (b.take(10).all { it == 0.toByte() } && b[10] == 0xff.toByte() && b[11] == 0xff.toByte()) {
                val ipv4 = byteArrayOf(b[12], b[13], b[14], b[15])
                return isPublicAddress(InetAddress.getByAddress(ipv4))
            }
            return true
        }
        if (addr is Inet4Address) {
            val a = b[0].toInt() and 0xff
            val c = b[1].toInt() and 0xff
            return !(a == 0 || a == 10 || a == 127 || a >= 224 ||
                (a == 169 && c == 254) ||
                (a == 172 && c in 16..31) ||
                (a == 192 && c == 168) ||
                (a == 100 && c in 64..127))
        }
        return false
    }

    private fun encode(value: String): String = URLEncoder.encode(value, "UTF-8")

    companion object {
        const val MAX_FETCH_BYTES = 2 * 1024 * 1024
        const val MAX_DOWNLOAD_BYTES = 10 * 1024 * 1024
    }
}

/** Minimal HTML-to-readable-text and search-result extractor without extra dependencies. */
object HtmlTextExtractor {
    private val titleRegex = Regex("""<title[^>]*>(.*?)</title>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
    private val blockTags = Regex(
        """</?(?:p|div|br|li|h[1-6]|tr|section|article|header|footer|nav|pre|blockquote|table|ul|ol|hr|main|aside)[^>]*>""",
        RegexOption.IGNORE_CASE,
    )
    private val linkRegex = Regex(
        """<a[^>]*class="[^"]*result__a[^"]*"[^>]*href="([^"]+)"[^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val snippetRegex = Regex(
        """<(?:a|div)[^>]*class="[^"]*result__snippet[^"]*"[^>]*>(.*?)</(?:a|div)>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )

    fun extract(html: String): Pair<String?, String> {
        val title = titleRegex.find(html)?.groupValues?.get(1)
            ?.let { decodeEntities(stripTags(it)).trim() }?.takeIf { it.isNotEmpty() }
        var text = html
        text = text.replace(Regex("""<!--.*?-->""", RegexOption.DOT_MATCHES_ALL), " ")
        text = text.replace(Regex("""<(script|style|noscript|svg)\b[^>]*>.*?</\1>""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
        text = text.replace(blockTags, "\n")
        text = text.replace(Regex("""<[^>]+>"""), " ")
        text = decodeEntities(text)
        val readable = text.lineSequence()
            .map { it.replace(Regex("""[ \t\u00a0]+"""), " ").trim() }
            .filter { it.isNotEmpty() }
            .joinToString("\n")
        return title to readable
    }

    fun parseSearchResults(html: String, maxResults: Int): List<SearchHit> {
        val snippets = snippetRegex.findAll(html).map { decodeEntities(stripTags(it.groupValues[1])).trim() }.toList()
        return linkRegex.findAll(html).take(maxResults).mapIndexed { index, match ->
            val rawHref = decodeEntities(match.groupValues[1])
            val url = unwrapDuckDuckGo(rawHref)
            val title = decodeEntities(stripTags(match.groupValues[2])).trim()
            SearchHit(
                title = title.ifBlank { url },
                url = url,
                snippet = snippets.getOrNull(index).orEmpty(),
            )
        }.toList()
    }

    private fun unwrapDuckDuckGo(href: String): String {
        if (!href.contains("uddg=")) return href
        val query = href.substringAfter('?')
        val encoded = query.split('&').firstOrNull { it.startsWith("uddg=") }?.substringAfter('=')
            ?: return href
        return runCatching { java.net.URLDecoder.decode(encoded, "UTF-8") }.getOrDefault(href)
    }

    private fun stripTags(value: String): String = value.replace(Regex("""<[^>]+>"""), " ")

    private fun decodeEntities(value: String): String {
        var out = value
            .replace("&nbsp;", " ").replace("&amp;", "&").replace("&lt;", "<")
            .replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
            .replace("&apos;", "'").replace("&mdash;", "—").replace("&ndash;", "–")
        out = Regex("""&#(\d+);""").replace(out) { m ->
            runCatching { m.groupValues[1].toInt().toChar().toString() }.getOrDefault(m.value)
        }
        out = Regex("""&#x([0-9a-fA-F]+);""").replace(out) { m ->
            runCatching { m.groupValues[1].toInt(16).toChar().toString() }.getOrDefault(m.value)
        }
        return out
    }
}
