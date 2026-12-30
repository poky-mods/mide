package dev.mide.app.ai

import kotlinx.serialization.Serializable

enum class Protocol {
    OPENAI_CHAT,
    OPENAI_RESPONSES,
    ANTHROPIC_MESSAGES,
}

@Serializable
data class ProviderConfig(
    val id: String,
    val name: String,
    val protocol: Protocol,
    val baseUrl: String,
    val authHeader: String = "Authorization",
    val authScheme: String = "Bearer",
    val extraHeaders: Map<String, String> = emptyMap(),
    val models: List<String> = emptyList(),
    val defaultModel: String = "",
    val isPreset: Boolean = false,
) {
    val hasKeySlot: Boolean get() = authScheme.isNotBlank()
}

data class AIProvider(
    val config: ProviderConfig,
    val apiKey: String,
)

enum class Role { SYSTEM, USER, ASSISTANT, TOOL }

data class ToolCall(
    val id: String,
    val name: String,
    val argumentsJson: String,
)

data class ToolResult(
    val toolCallId: String,
    val content: String,
    val isError: Boolean = false,
)

data class ChatMessage(
    val role: Role,
    val text: String = "",
    val toolCalls: List<ToolCall> = emptyList(),
    val toolResults: List<ToolResult> = emptyList(),
)

sealed interface StreamEvent {
    data class Text(val delta: String) : StreamEvent
    data class ToolCalls(val calls: List<ToolCall>) : StreamEvent
    data class Done(val finishReason: String? = null) : StreamEvent
}

interface ProviderAdapter {
    suspend fun stream(
        provider: AIProvider,
        model: String,
        messages: List<ChatMessage>,
        tools: List<ToolDefinition>,
        onEvent: suspend (StreamEvent) -> Unit,
    )

    suspend fun testConnection(provider: AIProvider): Result<String>
}
