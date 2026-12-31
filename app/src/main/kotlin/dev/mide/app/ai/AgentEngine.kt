package dev.mide.app.ai

import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.ProjectFileRepository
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
    private val files: ProjectFileRepository,
) {
    companion object {
        private const val MAX_STEPS = 10
        private const val MAX_RESULT_CHARS = 24_000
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
        val visionEnabled = provider.config.supportsVision
        val system = ChatMessage(
            Role.SYSTEM,
            contextBuilder.systemPrompt(project, attachedPaths, visionEnabled, security.webEnabled),
        )
        val attachment = contextBuilder.attachmentMessage(project, attachedPaths, visionEnabled)
        val working = contextBuilder.trim(listOf(system) + history + listOfNotNull(attachment)).toMutableList()
        val adapter = registry.adapterFor(provider.config)
        val activeTools = ToolRegistry.active(
            toolsEnabled = security.toolsEnabled,
            shellEnabled = shellEnabled,
            visionEnabled = visionEnabled,
            webEnabled = security.webEnabled,
        )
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
                val outcome = tools.prepare(call, project, security, visionEnabled)
                when (outcome) {
                    is ToolOutcome.NeedsApproval -> {
                        onEvent(AgentEvent.ToolProposed(outcome.preview))
                        val approved = approval.requestApproval(outcome.preview)
                        val result = if (approved) {
                            maybeCheckpoint(project, checkpointDone).also { checkpointDone = true }
                            compactResult(
                                tools.execute(call, project, security, visionEnabled),
                                project,
                            )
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
                        val result = compactResult(outcome.result, project)
                        results += result
                        onEvent(AgentEvent.ToolFinished(result, true))
                    }
                }
            }
            working += ChatMessage(Role.TOOL, toolResults = results)
        }
        val message = "Agent reached the $MAX_STEPS step limit. Continue the conversation to keep going."
        onEvent(AgentEvent.Failed(message))
        return finalText.ifBlank { message }
    }

    /** Spills oversized text results into .mide/ so the model can page through them via read_file. */
    private suspend fun compactResult(result: ToolResult, project: ProjectEntity): ToolResult {
        if (result.content.length <= MAX_RESULT_CHARS || result.imageBase64 != null) return result
        val name = "tool_${System.currentTimeMillis().toString(36)}_" +
            "${result.toolCallId.hashCode() and 0xffff}.txt"
        val saved = runCatching { files.writeToolOutput(project, name, result.content) }.getOrNull()
        val note = if (saved != null) {
            "\n[full output saved to $saved; read with read_file start_line/end_line]"
        } else ""
        return result.copy(content = result.content.take(MAX_RESULT_CHARS) + note)
    }

    private suspend fun maybeCheckpoint(project: ProjectEntity, alreadyDone: Boolean) {
        if (alreadyDone || !git.isRepository(project)) return
        git.checkpoint(project, "MIde agent checkpoint")
    }
}
