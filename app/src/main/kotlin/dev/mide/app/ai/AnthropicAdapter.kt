package dev.mide.app.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/** Anthropic Messages API with SSE streaming and tool_use / tool_result round-trips. */
@Singleton
class AnthropicAdapter @Inject constructor(private val sse: SseClient) : ProviderAdapter {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun endpoint(baseUrl: String): String {
        val base = baseUrl.trim().trimEnd('/')
        return when {
            base.endsWith("/v1/messages") -> base
            base.endsWith("/v1") -> "$base/messages"
            base.endsWith("/messages") -> base
            else -> "$base/v1/messages"
        }
    }

    override suspend fun stream(
        provider: AIProvider,
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        onEvent: suspend (StreamEvent) -> Unit,
    ) {
        val headers = sse.buildHeaders(provider) + mapOf(
            "x-api-key" to provider.apiKey,
            "anthropic-version" to "2023-06-01",
        )
        val body = buildBody(model, messages, tools)
        val toolAccums = mutableMapOf<Int, MutableToolAccum>()

        sse.streamPost(endpoint(provider.config.baseUrl), headers, body.toString()) { frame ->
            val root = runCatching { json.parseToJsonElement(frame.data).jsonObject }.getOrNull() ?: return@streamPost
            when (root["type"]?.jsonPrimitive?.contentOrNull) {
                "error" -> {
                    val msg = root["error"]?.jsonObject?.get("message")?.jsonPrimitive?.contentOrNull
                        ?: "Anthropic stream error"
                    throw ProviderHttpException(400, msg)
                }
                "content_block_start" -> {
                    val index = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                    val block = root["content_block"]?.jsonObject ?: return@streamPost
                    if (block["type"]?.jsonPrimitive?.contentOrNull == "tool_use") {
                        toolAccums[index] = MutableToolAccum(
                            id = block["id"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                            name = block["name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        )
                    }
                }
                "content_block_delta" -> {
                    val delta = root["delta"]?.jsonObject ?: return@streamPost
                    when (delta["type"]?.jsonPrimitive?.contentOrNull) {
                        "text_delta" -> delta["text"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }
                            ?.let { onEvent(StreamEvent.Text(it)) }
                        "input_json_delta" -> {
                            val index = root["index"]?.jsonPrimitive?.intOrNull ?: 0
                            val partial = delta["partial_json"]?.jsonPrimitive?.contentOrNull.orEmpty()
                            toolAccums.getOrPut(index) { MutableToolAccum() }.arguments += partial
                        }
                    }
                }
                "message_stop" -> {
                    flushTools(toolAccums, onEvent)
                    onEvent(StreamEvent.Done("end_turn"))
                }
                "message_delta" -> {
                    val reason = root["delta"]?.jsonObject?.get("stop_reason")?.jsonPrimitive?.contentOrNull
                    if (reason == "tool_use") flushTools(toolAccums, onEvent)
                }
            }
        }
        flushTools(toolAccums, onEvent)
    }

    private class MutableToolAccum(
        val id: String = "",
        val name: String = "",
        var arguments: String = "",
    )

    private suspend fun flushTools(
        accums: MutableMap<Int, MutableToolAccum>,
        onEvent: suspend (StreamEvent) -> Unit,
    ) {
        if (accums.isEmpty()) return
        val calls = accums.values.filter { it.name.isNotBlank() }.map { acc ->
            ToolCall(acc.id, acc.name, acc.arguments.ifBlank { "{}" })
        }
        accums.clear()
        if (calls.isNotEmpty()) onEvent(StreamEvent.ToolCalls(calls))
    }

    private fun buildBody(
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("max_tokens", 8192)
        put("stream", true)
        val systemText = messages.filter { it.role == Role.SYSTEM }.joinToString("\n\n") { it.text }
        if (systemText.isNotBlank()) put("system", systemText)

        put("messages", buildJsonArray {
            for (m in messages) {
                if (m.role == Role.SYSTEM) continue
                if (m.role == Role.TOOL) {
                    for (r in m.toolResults) {
                        add(buildJsonObject {
                            put("role", "user")
                            put("content", buildJsonArray {
                                add(buildJsonObject {
                                    put("type", "tool_result")
                                    put("tool_use_id", r.toolCallId)
                                    if (r.parts.any { it is ContentPart.Image }) {
                                        put("content", buildJsonArray {
                                            for (part in r.parts) add(part.toAnthropicJson())
                                        })
                                    } else {
                                        put("content", r.content.take(24_000))
                                    }
                                    if (r.isError) put("is_error", true)
                                })
                            })
                        })
                    }
                } else {
                    add(buildJsonObject {
                        put("role", if (m.role == Role.ASSISTANT) "assistant" else "user")
                        put("content", buildJsonArray {
                            if (m.text.isNotBlank()) {
                                add(buildJsonObject {
                                    put("type", "text")
                                    put("text", m.text.take(24_000))
                                })
                            }
                            for (part in m.parts) add(part.toAnthropicJson())
                            for (c in m.toolCalls) {
                                add(buildJsonObject {
                                    put("type", "tool_use")
                                    put("id", c.id)
                                    put("name", c.name)
                                    put("input", runCatching {
                                        json.parseToJsonElement(c.argumentsJson)
                                    }.getOrDefault(JsonObject(emptyMap())))
                                })
                            }
                        })
                    })
                }
            }
        })
        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                for (t in tools) {
                    add(buildJsonObject {
                        put("name", t.name)
                        put("description", t.description)
                        put("input_schema", json.parseToJsonElement(t.parametersJson))
                    })
                }
            })
        }
    }

    private fun ContentPart.toAnthropicJson(): JsonObject = when (this) {
        is ContentPart.Text -> buildJsonObject {
            put("type", "text")
            put("text", text.take(24_000))
        }
        is ContentPart.Image -> buildJsonObject {
            put("type", "image")
            put("source", buildJsonObject {
                put("type", "base64")
                put("media_type", mimeType)
                put("data", base64)
            })
        }
    }

    override suspend fun testConnection(provider: AIProvider): Result<String> = runCatching {
        val url = provider.config.baseUrl.trim().trimEnd('/') + "/v1/models"
        val response = sse.postJson(url, sse.buildHeaders(provider) + mapOf(
            "x-api-key" to provider.apiKey,
            "anthropic-version" to "2023-06-01",
        ), "{}")
        val parsed = runCatching { json.parseToJsonElement(response).jsonObject["data"]?.jsonArray }
            .getOrNull()
        val models = parsed?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull } ?: emptyList()
        if (models.isNotEmpty()) "Connected · ${models.size} models available" else "Connected to Anthropic API"
    }
}
