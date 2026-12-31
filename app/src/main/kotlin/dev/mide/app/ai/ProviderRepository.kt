package dev.mide.app.ai

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dev.mide.app.data.auth.SecureTokenStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

private val Context.providerDataStore by preferencesDataStore(name = "mide_providers")

@Singleton
class ProviderRepository @Inject constructor(
    private val context: Context,
    private val tokens: SecureTokenStore,
    private val openAI: OpenAIAdapter,
    private val anthropic: AnthropicAdapter,
) {
    private val json = Json { ignoreUnknownKeys = true; prettyPrint = false }
    private val key = stringPreferencesKey("provider_configs")

    val providers: Flow<List<ProviderConfig>> = context.providerDataStore.data.map { prefs ->
        val raw = prefs[key]
        if (raw == null) {
            PRESETS
        } else {
            val decoded = runCatching { json.decodeFromString<List<ProviderConfig>>(raw) }.getOrDefault(PRESETS)
            // Migrate configs saved before supportsVision existed, preserving preset defaults.
            if ("supportsVision" in raw) decoded else decoded.map { config ->
                PRESETS.firstOrNull { it.id == config.id }
                    ?.let { config.copy(supportsVision = it.supportsVision) } ?: config
            }
        }
    }

    suspend fun ensureSeeded() {
        context.providerDataStore.edit { prefs ->
            if (prefs[key] == null) prefs[key] = json.encodeToString(PRESETS)
        }
    }

    suspend fun save(config: ProviderConfig, apiKey: String? = null) {
        if (apiKey != null) {
            if (apiKey.isBlank()) tokens.delete(SecureTokenStore.providerKey(config.id))
            else tokens.save(SecureTokenStore.providerKey(config.id), apiKey)
        }
        val current = providers.first().toMutableList()
        val index = current.indexOfFirst { it.id == config.id }
        if (index >= 0) current[index] = config else current += config
        context.providerDataStore.edit { it[key] = json.encodeToString(current) }
    }

    suspend fun delete(config: ProviderConfig) {
        tokens.delete(SecureTokenStore.providerKey(config.id))
        context.providerDataStore.edit { prefs ->
            val remaining = providers.first().filterNot { it.id == config.id }
            prefs[key] = json.encodeToString(remaining)
        }
    }

    suspend fun resolve(config: ProviderConfig): AIProvider =
        AIProvider(config, tokens.get(SecureTokenStore.providerKey(config.id)).orEmpty())

    fun hasKey(config: ProviderConfig): Boolean =
        !config.hasKeySlot || tokens.has(SecureTokenStore.providerKey(config.id))

    fun adapterFor(config: ProviderConfig): ProviderAdapter =
        if (config.protocol == Protocol.ANTHROPIC_MESSAGES) anthropic else openAI

    suspend fun test(config: ProviderConfig): Result<String> =
        adapterFor(config).testConnection(resolve(config))

    companion object {
        val PRESETS = listOf(
            ProviderConfig(
                id = "openai",
                name = "OpenAI",
                protocol = Protocol.OPENAI_CHAT,
                baseUrl = "https://api.openai.com/v1",
                models = listOf("gpt-4.1", "gpt-4.1-mini", "gpt-4o-mini", "o4-mini"),
                defaultModel = "gpt-4.1-mini",
                isPreset = true,
                supportsVision = true,
            ),
            ProviderConfig(
                id = "anthropic",
                name = "Anthropic Claude",
                protocol = Protocol.ANTHROPIC_MESSAGES,
                baseUrl = "https://api.anthropic.com",
                authHeader = "x-api-key",
                authScheme = "", // AnthropicAdapter sets x-api-key directly
                models = listOf("claude-sonnet-4-20250514", "claude-3-5-haiku-latest"),
                defaultModel = "claude-sonnet-4-20250514",
                isPreset = true,
                supportsVision = true,
            ),
            ProviderConfig(
                id = "openrouter",
                name = "OpenRouter",
                protocol = Protocol.OPENAI_CHAT,
                baseUrl = "https://openrouter.ai/api/v1",
                extraHeaders = mapOf("HTTP-Referer" to "https://mide.app", "X-Title" to "MIde"),
                models = listOf("anthropic/claude-sonnet-4", "openai/gpt-4.1", "deepseek/deepseek-chat"),
                defaultModel = "anthropic/claude-sonnet-4",
                isPreset = true,
                supportsVision = true,
            ),
            ProviderConfig(
                id = "groq",
                name = "Groq",
                protocol = Protocol.OPENAI_CHAT,
                baseUrl = "https://api.groq.com/openai/v1",
                models = listOf("llama-3.3-70b-versatile", "qwen/qwen3-32b"),
                defaultModel = "llama-3.3-70b-versatile",
                isPreset = true,
            ),
            ProviderConfig(
                id = "deepseek",
                name = "DeepSeek",
                protocol = Protocol.OPENAI_CHAT,
                baseUrl = "https://api.deepseek.com/v1",
                models = listOf("deepseek-chat", "deepseek-reasoner"),
                defaultModel = "deepseek-chat",
                isPreset = true,
            ),
            ProviderConfig(
                id = "ollama",
                name = "Ollama (LAN / USB)",
                protocol = Protocol.OPENAI_CHAT,
                baseUrl = "http://10.0.2.2:11434/v1",
                authScheme = "",
                models = listOf("qwen2.5-coder:7b", "qwen2.5-coder:1.5b"),
                defaultModel = "qwen2.5-coder:7b",
                isPreset = true,
            ),
            ProviderConfig(
                id = "lmstudio",
                name = "LM Studio (LAN)",
                protocol = Protocol.OPENAI_CHAT,
                baseUrl = "http://10.0.2.2:1234/v1",
                authScheme = "",
                models = listOf("local-model"),
                defaultModel = "local-model",
                isPreset = true,
            ),
        )
    }
}
