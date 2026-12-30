package dev.mide.app.ai

import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.git.JGitGateway
import dev.mide.app.data.settings.SecurityPrefs
import javax.inject.Inject
import javax.inject.Singleton

sealed interface AgentEvent {
    data class TextDelta(val text: String) : AgentEvent
    data class AssistantToolCalls(val calls: List<ToolCall>, val text: String) : AgentEvent
    data class ToolProposed(val preview: ToolPreview) : AgentEvent
    data class ToolFinished(val result: ToolResult, val approved: Boolean) : AgentEvent
    data class Status(val message: String) : AgentEvent
    data class Finished(val text: String) : AgentEvent
    data class Failed(val message: String) : AgentEvent
}

/** UI implements this to show an approval sheet and suspend until the user decides. */
fun interface ToolApprovalRequester {
    suspend fun requestApproval(preview: ToolPreview): Boolean
}

@Singleton
class AgentEngine @Inject constructor(
    private val registry: ProviderRepository,
    private val tools: ToolExecutor,
    private val contextBuilder: ContextBuilder,
    private val git: JGitGateway,
) {
    companion object {
        private const val MAX_STEPS = 6
    }

    suspend fun run(
        provider: AIProvider,
        model: String,
        history: List<ChatMessage>,
        project: ProjectEntity,
        security: SecurityPrefs,
        shellEnabled: Boolean,
        attachedPaths: List<String>,
        approval: ToolApprovalRequester,
        onEvent: (AgentEvent) -> Unit,
    ): String {
        val system = ChatMessage(Role.SYSTEM, contextBuilder.systemPrompt(project, attachedPaths))
        val working = contextBuilder.trim(listOf(system) + history).toMutableList()
        val adapter = registry.adapterFor(provider.config)
        val activeTools = ToolRegistry.active(security.toolsEnabled, shellEnabled)
        var checkpointDone = false
        var finalText = ""

        for (step in 0 until MAX_STEPS) {
            val calls = mutableListOf<ToolCall>()
            val stepText = StringBuilder()
            adapter.stream(provider, model, working, activeTools) { event ->
                when (event) {
                    is StreamEvent.Text -> {
                        stepText.append(event.delta)
                        onEvent(AgentEvent.TextDelta(event.delta))
                    }
                    is StreamEvent.ToolCalls -> calls.addAll(event.calls)
                    is StreamEvent.Done -> Unit
                }
            }
            finalText = stepText.toString()
            if (calls.isEmpty()) {
                onEvent(AgentEvent.Finished(finalText))
                return finalText
            }
            onEvent(AgentEvent.AssistantToolCalls(calls, finalText))
            working += ChatMessage(Role.ASSISTANT, finalText, toolCalls = calls)
            val results = mutableListOf<ToolResult>()
            for (call in calls) {
                val outcome = tools.prepare(call, project, security)
                when (outcome) {
                    is ToolOutcome.NeedsApproval -> {
                        onEvent(AgentEvent.ToolProposed(outcome.preview))
                        val approved = approval.requestApproval(outcome.preview)
                        val result = if (approved) {
                            maybeCheckpoint(project, checkpointDone).also { checkpointDone = true }
                            tools.execute(call, project, security)
                        } else {
                            ToolResult(call.id, "User denied this tool call.", isError = true)
                        }
                        results += result
                        onEvent(AgentEvent.ToolFinished(result, approved))
                    }
                    is ToolOutcome.Done -> {
                        val def = ToolRegistry.ALL.firstOrNull { it.name == call.name }
                        if (def?.mutates == true && !checkpointDone) {
                            maybeCheckpoint(project, false)
                            checkpointDone = true
                        }
                        results += outcome.result
                        onEvent(AgentEvent.ToolFinished(outcome.result, true))
                    }
                }
            }
            working += ChatMessage(Role.TOOL, toolResults = results)
        }
        val message = "Agent reached the $MAX_STEPS step limit. Continue the conversation to keep going."
        onEvent(AgentEvent.Failed(message))
        return finalText.ifBlank { message }
    }

    private suspend fun maybeCheckpoint(project: ProjectEntity, alreadyDone: Boolean) {
        if (alreadyDone || !git.isRepository(project)) return
        git.checkpoint(project, "MIde agent checkpoint")
    }
}
