package dev.mide.app.ui.agent

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mide.app.ai.AgentEngine
import dev.mide.app.ai.AgentEvent
import dev.mide.app.ai.ChatMessage
import dev.mide.app.ai.ProviderRepository
import dev.mide.app.ai.Role
import dev.mide.app.ai.ToolApprovalRequester
import dev.mide.app.ai.ToolCall
import dev.mide.app.ai.ToolPreview
import dev.mide.app.ai.ToolResult
import dev.mide.app.data.db.ChatMessageEntity
import dev.mide.app.data.db.ConversationEntity
import dev.mide.app.data.db.MIdeDao
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.git.JGitGateway
import dev.mide.app.data.settings.AppPreferences
import dev.mide.app.data.settings.SecurityPrefs
import dev.mide.app.data.termux.TermuxBridge
import dev.mide.app.ui.AppState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject

@HiltViewModel
class AgentViewModel @Inject constructor(
    private val providers: ProviderRepository,
    private val engine: AgentEngine,
    private val files: ProjectFileRepository,
    private val git: JGitGateway,
    private val termux: TermuxBridge,
    private val dao: MIdeDao,
    prefs: AppPreferences,
    val appState: AppState,
) : ViewModel() {
    private val json = Json { ignoreUnknownKeys = true }

    val providerConfigs = providers.providers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val activeProject = files.activeProject.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val security = prefs.securityPrefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SecurityPrefs())

    var activeConversationId by mutableStateOf<String?>(null); private set
    var conversations by mutableStateOf<List<ConversationEntity>>(emptyList()); private set
    var messages by mutableStateOf<List<ChatMessageEntity>>(emptyList()); private set
    var partialText by mutableStateOf(""); private set
    var running by mutableStateOf(false); private set
    var pendingApproval by mutableStateOf<ToolPreview?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var statusMessage by mutableStateOf<String?>(null); private set

    private var runJob: Job? = null
    private var conversationsJob: Job? = null
    private var messagesJob: Job? = null
    private var approvalDeferred: CompletableDeferred<Boolean>? = null

    init {
        viewModelScope.launch { providers.ensureSeeded() }
        viewModelScope.launch {
            activeProject.collect { project ->
                stop()
                activeConversationId = null
                messages = emptyList()
                conversations = emptyList()
                conversationsJob?.cancel()
                if (project != null) {
                    conversationsJob = launch {
                        dao.conversations(project.id).collect { list ->
                            conversations = list
                            if (activeConversationId == null) {
                                activeConversationId = list.firstOrNull()?.id
                                loadMessages()
                            }
                        }
                    }
                }
            }
        }
    }

    private fun loadMessages() {
        messagesJob?.cancel()
        val id = activeConversationId ?: return
        messagesJob = viewModelScope.launch {
            dao.messages(id).collect { messages = it }
        }
    }

    fun selectConversation(id: String) {
        activeConversationId = id
        loadMessages()
    }

    fun newConversation() {
        stop()
        activeConversationId = null
        messages = emptyList()
    }

    fun clearError() { error = null }

    fun stop() {
        runJob?.cancel()
        runJob = null
        running = false
        partialText = ""
        approvalDeferred?.complete(false)
        approvalDeferred = null
        pendingApproval = null
    }

    fun approve(allowed: Boolean) {
        approvalDeferred?.complete(allowed)
        approvalDeferred = null
        pendingApproval = null
    }

    fun send(text: String) = viewModelScope.launch {
        val project = activeProject.value
        if (project == null) { error = "Select a project first."; return@launch }
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return@launch
        val config = providerConfigs.value.firstOrNull { it.id == appState.selectedProviderId.value }
            ?: providerConfigs.value.firstOrNull()
        if (config == null) { error = "No AI provider configured."; return@launch }
        val provider = providers.resolve(config)
        if (config.hasKeySlot && provider.apiKey.isBlank()) {
            error = "Add an API key for ${config.name} in Settings → Providers."
            return@launch
        }
        val model = appState.selectedModel.value.ifBlank {
            config.defaultModel.ifBlank { config.models.firstOrNull() }.orEmpty()
        }
        if (model.isBlank()) { error = "Choose a model for ${config.name}."; return@launch }

        var convoId = activeConversationId
        if (convoId == null) {
            convoId = "c_${System.currentTimeMillis().toString(36)}"
            dao.upsertConversation(ConversationEntity(convoId, project.id, trimmed.take(48)))
            activeConversationId = convoId
            loadMessages()
        }
        dao.insertMessage(ChatMessageEntity(conversationId = convoId, role = "user", content = trimmed))

        val history = messages.toDomain() + ChatMessage(Role.USER, trimmed)
        val attached = appState.attachedPaths.value
        appState.clearAttachments()
        partialText = ""
        running = true
        error = null

        runJob = launch {
            try {
                val finalText = engine.run(
                    provider = provider,
                    model = model,
                    history = history,
                    project = project,
                    security = security.value,
                    shellEnabled = termux.isInstalled() && termux.isPermissionGranted() && project.realPath != null,
                    attachedPaths = attached,
                    approval = ToolApprovalRequester { preview ->
                        val deferred = CompletableDeferred<Boolean>()
                        approvalDeferred = deferred
                        pendingApproval = preview
                        deferred.await()
                    },
                    onEvent = { event ->
                        when (event) {
                            is AgentEvent.TextDelta -> partialText += event.delta
                            is AgentEvent.AssistantToolCalls -> viewModelScope.launch {
                                dao.insertMessage(
                                    ChatMessageEntity(
                                        conversationId = convoId,
                                        role = "assistant",
                                        content = event.text,
                                        toolCallsJson = json.encodeToString(event.calls),
                                    )
                                )
                            }
                            is AgentEvent.ToolProposed -> viewModelScope.launch {
                                dao.insertMessage(
                                    ChatMessageEntity(
                                        conversationId = convoId,
                                        role = "tool",
                                        content = event.preview.summary,
                                        toolName = event.preview.call.name,
                                        toolArgs = event.preview.call.argumentsJson,
                                        toolCallId = event.preview.call.id,
                                        toolApproved = null,
                                    )
                                )
                            }
                            is AgentEvent.ToolFinished -> viewModelScope.launch {
                                dao.insertMessage(
                                    ChatMessageEntity(
                                        conversationId = convoId,
                                        role = "tool",
                                        content = "Result: ${event.result.content.take(4000)}",
                                        toolResult = event.result.content.take(4000),
                                        toolCallId = event.result.toolCallId,
                                        toolApproved = event.approved,
                                    )
                                )
                            }
                            is AgentEvent.Status -> statusMessage = event.message
                            is AgentEvent.Finished -> Unit
                            is AgentEvent.Failed -> error = event.message
                        }
                    },
                )
                if (finalText.isNotBlank()) {
                    dao.insertMessage(ChatMessageEntity(conversationId = convoId, role = "assistant", content = finalText))
                }
            } catch (e: Exception) {
                error = e.message ?: "Agent failed"
            } finally {
                running = false
                partialText = ""
                pendingApproval = null
            }
        }
    }

    /** Rebuilds provider-valid history, pairing assistant tool_calls with tool_result blocks. */
    private fun List<ChatMessageEntity>.toDomain(): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        for (e in this) {
            when (e.role) {
                "user" -> out += ChatMessage(Role.USER, e.content)
                "assistant" -> {
                    val calls = e.toolCallsJson?.let {
                        runCatching { json.decodeFromString<List<ToolCall>>(it) }.getOrDefault(emptyList())
                    } ?: emptyList()
                    if (calls.isNotEmpty() || e.content.isNotBlank()) {
                        out += ChatMessage(Role.ASSISTANT, e.content, toolCalls = calls)
                    }
                }
                "tool" -> if (e.toolResult != null) {
                    out += ChatMessage(
                        Role.TOOL,
                        toolResults = listOf(
                            ToolResult(e.toolCallId.orEmpty(), e.toolResult!!, e.toolApproved == false)
                        ),
                    )
                }
            }
        }
        return out
    }

    fun createCheckpoint() = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        statusMessage = git.checkpoint(project, "Manual checkpoint").message
    }

    fun restoreCheckpoint() = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        statusMessage = git.restoreCheckpoint(project).message
    }
}
