package dev.mide.app.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.contentOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Handles both /chat/completions and /responses OpenAI-compatible protocols. */
@Singleton
class OpenAIAdapter @Inject constructor(private val sse: SseClient) : ProviderAdapter {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun endpoint(config: ProviderConfig): String {
        val base = config.baseUrl.trim().trimEnd('/')
        val suffix = if (config.protocol == Protocol.OPENAI_RESPONSES) "/responses" else "/chat/completions"
        return if (base.endsWith(suffix)) base else "$base$suffix"
    }

    override suspend fun stream(
        provider: AIProvider,
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        onEvent: suspend (StreamEvent) -> Unit,
    ) {
        val useResponses = provider.config.protocol == Protocol.OPENAI_RESPONSES
        val body = if (useResponses) {
            buildResponsesBody(model, messages, tools)
        } else {
            buildChatBody(model, messages, tools)
        }
        val headers = sse.buildHeaders(provider)
        val calls = mutableMapOf<Int, MutableToolAccum>()
        sse.streamPost(endpoint(provider.config), headers, body.toString()) { frame ->
            if (frame.data == "[DONE]") {
                onEvent(StreamEvent.Done())
                return@streamPost
            }
            val root = runCatching { json.parseToJsonElement(frame.data).jsonObject }.getOrNull() ?: return@streamPost
            if (useResponses) {
                handleResponsesFrame(root, onEvent)
            } else {
                val choices = root["choices"]?.jsonArray ?: return@streamPost
                val first = choices.firstOrNull()?.jsonObject ?: return@streamPost
                first["delta"]?.jsonObject?.let { delta ->
                    delta["content"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotEmpty() }?.let {
                        onEvent(StreamEvent.Text(it))
                    }
                    delta["tool_calls"]?.jsonArray?.forEach { tc ->
                        val obj = tc.jsonObject
                        val index = obj["index"]?.jsonPrimitive?.intOrNull ?: 0
                        val acc = calls.getOrPut(index) { MutableToolAccum() }
                        obj["id"]?.jsonPrimitive?.contentOrNull?.let { acc.id = it }
                        obj["function"]?.jsonObject?.let { fn ->
                            fn["name"]?.jsonPrimitive?.contentOrNull?.let { acc.name += it }
                            fn["arguments"]?.jsonPrimitive?.contentOrNull?.let { acc.arguments += it }
                        }
                    }
                }
                first["finish_reason"]?.jsonPrimitive?.contentOrNull?.let {
                    if (it != "null") {
                        flushCalls(calls, onEvent)
                        onEvent(StreamEvent.Done(it))
                    }
                }
            }
        }
        flushCalls(calls, onEvent)
    }

    private class MutableToolAccum(
        var id: String = "",
        var name: String = "",
        var arguments: String = "",
    )

    private suspend fun flushCalls(
        calls: MutableMap<Int, MutableToolAccum>,
        onEvent: suspend (StreamEvent) -> Unit,
    ) {
        if (calls.isEmpty()) return
        val list = calls.values.filter { it.name.isNotBlank() }.mapIndexed { i, acc ->
            ToolCall(
                id = acc.id.ifBlank { "call_${i}_${acc.name}" },
                name = acc.name,
                argumentsJson = acc.arguments.ifBlank { "{}" },
            )
        }
        calls.clear()
        if (list.isNotEmpty()) onEvent(StreamEvent.ToolCalls(list))
    }

    private fun buildChatBody(
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("stream", true)
        put("temperature", 0.2)
        val toolImages = mutableListOf<ContentPart.Image>()
        put("messages", buildJsonArray {
            for (m in messages) {
                if (m.role == Role.TOOL) {
                    for (r in m.toolResults) {
                        add(buildJsonObject {
                            put("role", "tool")
                            put("tool_call_id", r.toolCallId)
                            put("content", r.content.take(24_000))
                        })
                        toolImages.addAll(r.parts.filterIsInstance<ContentPart.Image>())
                    }
                } else {
                    add(buildJsonObject {
                        put("role", when (m.role) {
                            Role.SYSTEM -> "system"
                            Role.USER -> "user"
                            Role.ASSISTANT -> "assistant"
                            Role.TOOL -> "tool"
                        })
                        put("content", chatContent(m))
                        if (m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty()) {
                            put("tool_calls", buildJsonArray {
                                for (c in m.toolCalls) {
                                    add(buildJsonObject {
                                        put("id", c.id)
                                        put("type", "function")
                                        put("function", buildJsonObject {
                                            put("name", c.name)
                                            put("arguments", c.argumentsJson)
                                        })
                                    })
                                }
                            })
                        }
                    })
                }
            }
            // Standard chat completions only accept images in user messages, so append
            // tool-returned images after the contiguous tool-result block.
            if (toolImages.isNotEmpty()) {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "text")
                            put("text", "Images returned by tools:")
                        })
                        for (img in toolImages) add(chatImageBlock(img))
                    })
                })
            }
        })
        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                for (t in tools) {
                    add(buildJsonObject {
                        put("type", "function")
                        put("function", buildJsonObject {
                            put("name", t.name)
                            put("description", t.description)
                            put("parameters", json.parseToJsonElement(t.parametersJson))
                        })
                    })
                }
            })
            put("tool_choice", "auto")
        }
    }

    private fun buildResponsesBody(
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
    ): JsonObject = buildJsonObject {
        put("model", model)
        put("stream", true)
        val toolImages = mutableListOf<ContentPart.Image>()
        put("input", buildJsonArray {
            for (m in messages) {
                when (m.role) {
                    Role.TOOL -> for (r in m.toolResults) {
                        add(buildJsonObject {
                            put("type", "function_call_output")
                            put("call_id", r.toolCallId)
                            put("output", r.content.take(24_000))
                        })
                        toolImages.addAll(r.parts.filterIsInstance<ContentPart.Image>())
                    }
                    Role.SYSTEM -> add(buildJsonObject {
                        put("role", "developer")
                        put("content", m.text)
                    })
                    Role.ASSISTANT -> {
                        if (m.text.isNotBlank()) add(buildJsonObject {
                            put("role", "assistant")
                            put("content", m.text)
                        })
                        for (c in m.toolCalls) add(buildJsonObject {
                            put("type", "function_call")
                            put("call_id", c.id)
                            put("name", c.name)
                            put("arguments", c.argumentsJson)
                        })
                    }
                    Role.USER -> add(buildJsonObject {
                        put("role", "user")
                        put("content", responsesContent(m))
                    })
                }
            }
            if (toolImages.isNotEmpty()) {
                add(buildJsonObject {
                    put("role", "user")
                    put("content", buildJsonArray {
                        add(buildJsonObject {
                            put("type", "input_text")
                            put("text", "Images returned by tools:")
                        })
                        for (img in toolImages) add(responsesImageBlock(img))
                    })
                })
            }
        })
        if (tools.isNotEmpty()) {
            put("tools", buildJsonArray {
                for (t in tools) {
                    add(buildJsonObject {
                        put("type", "function")
                        put("name", t.name)
                        put("description", t.description)
                        put("parameters", json.parseToJsonElement(t.parametersJson))
                    })
                }
            })
        }
    }

    private fun chatContent(m: ChatMessage): kotlinx.serialization.json.JsonElement {
        if (m.parts.none { it is ContentPart.Image }) return JsonPrimitive(m.text)
        return buildJsonArray {
            if (m.text.isNotBlank()) {
                add(buildJsonObject { put("type", "text"); put("text", m.text.take(24_000)) })
            }
            for (part in m.parts) when (part) {
                is ContentPart.Text -> add(buildJsonObject {
                    put("type", "text")
                    put("text", part.text.take(24_000))
                })
                is ContentPart.Image -> add(chatImageBlock(part))
            }
        }
    }

    private fun responsesContent(m: ChatMessage): kotlinx.serialization.json.JsonElement {
        if (m.parts.none { it is ContentPart.Image }) return JsonPrimitive(m.text)
        return buildJsonArray {
            if (m.text.isNotBlank()) {
                add(buildJsonObject { put("type", "input_text"); put("text", m.text.take(24_000)) })
            }
            for (part in m.parts) when (part) {
                is ContentPart.Text -> add(buildJsonObject {
                    put("type", "input_text")
                    put("text", part.text.take(24_000))
                })
                is ContentPart.Image -> add(responsesImageBlock(part))
            }
        }
    }

    private fun chatImageBlock(img: ContentPart.Image): JsonObject = buildJsonObject {
        put("type", "image_url")
        put("image_url", buildJsonObject {
            put("url", "data:${img.mimeType};base64,${img.base64}")
        })
    }

    private fun responsesImageBlock(img: ContentPart.Image): JsonObject = buildJsonObject {
        put("type", "input_image")
        put("image_url", "data:${img.mimeType};base64,${img.base64}")
    }

    private suspend fun handleResponsesFrame(
        root: JsonObject,
        onEvent: suspend (StreamEvent) -> Unit,
    ) {
        val type = root["type"]?.jsonPrimitive?.contentOrNull ?: return
        when (type) {
            "response.output_text.delta" -> root["delta"]?.jsonPrimitive?.contentOrNull?.let {
                onEvent(StreamEvent.Text(it))
            }
            "response.function_call_arguments.done" -> {
                val id = root["call_id"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val name = root["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val args = root["arguments"]?.jsonPrimitive?.contentOrNull ?: "{}"
                if (name.isNotBlank()) onEvent(StreamEvent.ToolCalls(listOf(ToolCall(id, name, args))))
            }
            "response.completed", "response.failed" -> onEvent(StreamEvent.Done(type))
        }
    }

    override suspend fun testConnection(provider: AIProvider): Result<String> = runCatching {
        val url = provider.config.baseUrl.trim().trimEnd('/') + "/models"
        val response = sse.postJson(url, sse.buildHeaders(provider), "{}")
        val parsed = runCatching { json.parseToJsonElement(response).jsonObject["data"]?.jsonArray }
            .getOrNull()
        val models = parsed?.mapNotNull { it.jsonObject["id"]?.jsonPrimitive?.contentOrNull } ?: emptyList()
        if (models.isNotEmpty()) "Connected · ${models.size} models available" else "Connected to $url"
    }
}
