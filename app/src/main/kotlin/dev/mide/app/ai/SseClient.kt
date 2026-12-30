package dev.mide.app.ai

import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.utils.io.readRemaining
import io.ktor.utils.io.readUtf8
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import javax.inject.Inject
import javax.inject.Singleton

data class SseFrame(val event: String? = null, val data: String)

@Singleton
class SseClient @Inject constructor() {
    val http = HttpClient(OkHttp)

    fun buildHeaders(provider: AIProvider, extra: Map<String, String> = emptyMap()): Map<String, String> {
        val base = mutableMapOf<String, String>(
            "Content-Type" to "application/json",
            "Accept" to "text/event-stream, application/json",
        )
        val cfg = provider.config
        if (cfg.authScheme.isNotBlank() && provider.apiKey.isNotBlank()) {
            base[cfg.authHeader] = "${cfg.authScheme} ${provider.apiKey}".trim()
        }
        base.putAll(cfg.extraHeaders)
        base.putAll(extra)
        return base
    }

    suspend fun postJson(url: String, headers: Map<String, String>, body: String): String =
        http.post(url) {
            headers.forEach { (k, v) -> header(k, v) }
            contentType(ContentType.Application.Json)
            setBody(body)
        }.bodyAsText()

    /** Streams SSE frames from a POST endpoint; cancels cleanly on coroutine cancellation. */
    suspend fun streamPost(
        url: String,
        headers: Map<String, String>,
        body: String,
        onFrame: suspend (SseFrame) -> Unit,
    ) {
        http.post(url) {
            headers.forEach { (k, v) -> header(k, v) }
            contentType(ContentType.Application.Json)
            setBody(body)
        }.let { response ->
            if (response.status.value !in 200..299) {
                val errorBody = runCatching { response.bodyAsText() }.getOrDefault("")
                throw ProviderHttpException(response.status.value, errorBody)
            }
            val reader = response.bodyAsChannel()
            var eventName: String? = null
            val dataLines = StringBuilder()
            val lineBuf = StringBuilder()
            suspend fun nextLine(): String? {
                lineBuf.clear()
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val chunk = reader.readRemaining().readUtf8()
                    if (chunk.isEmpty()) return if (lineBuf.isEmpty()) null else lineBuf.toString()
                    for (ch in chunk) {
                        if (ch == '\n') {
                            if (lineBuf.isNotEmpty() && lineBuf.last() == '\r') lineBuf.deleteCharAt(lineBuf.length - 1)
                            return lineBuf.toString()
                        }
                        lineBuf.append(ch)
                    }
                }
            }
            while (true) {
                val line = nextLine() ?: break
                when {
                    line.isEmpty() -> {
                        if (dataLines.isNotEmpty()) {
                            onFrame(SseFrame(eventName, dataLines.toString().trimEnd('\n')))
                            dataLines.clear()
                            eventName = null
                        }
                    }
                    line.startsWith(":") -> Unit // keepalive comment
                    line.startsWith("event:") -> eventName = line.removePrefix("event:").trim()
                    line.startsWith("data:") -> {
                        if (dataLines.isNotEmpty()) dataLines.append('\n')
                        dataLines.append(line.removePrefix("data:").trimStart())
                    }
                    else -> Unit
                }
            }
            if (dataLines.isNotEmpty()) onFrame(SseFrame(eventName, dataLines.toString()))
        }
    }
}

class ProviderHttpException(val code: Int, val body: String) : Exception(
    when (code) {
        401, 403 -> "Authentication failed ($code). Check the API key and provider permissions."
        404 -> "Endpoint or model not found ($code). Check base URL and model ID."
        429 -> "Rate limited or out of quota (429). Try again later or switch provider."
        else -> "Provider error $code: ${body.take(300)}"
    }
)
