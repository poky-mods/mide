package dev.mide.app.ai

import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.git.JGitGateway
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class ContextBuilder @Inject constructor(
    private val files: ProjectFileRepository,
    private val git: JGitGateway,
) {
    suspend fun systemPrompt(project: ProjectEntity, attachedPaths: List<String> = emptyList()): String =
        buildString {
            append("You are MIde, a coding agent running inside a native Android IDE on the user's device.\n")
            append("Workspace: ${project.name} (${project.realPath ?: project.treeUri})\n")
            if (git.isRepository(project)) {
                runCatching { git.status(project).branch }.getOrNull()?.let { append("Git branch: $it\n") }
            }
            append("\nRules:\n")
            append("- Always use paths relative to the project root. Never use absolute paths in tool calls.\n")
            append("- Prefer edit_file for targeted changes; use write_file only for new files or full rewrites.\n")
            append("- Inspect files with read_file / grep before editing. Keep changes minimal.\n")
            append("- After code changes, run relevant checks with run_command when Termux is available.\n")
            append("- Never call git_commit unless the user explicitly asks to commit.\n")
            append("- Explain changes briefly after finishing.\n")

            val tree = runCatching { compactTree(project) }.getOrNull()
            if (!tree.isNullOrBlank()) {
                append("\nProject files (top levels):\n```\n")
                append(tree)
                append("\n```\n")
            }
            if (attachedPaths.isNotEmpty()) {
                append("\nAttached files selected by the user:\n")
                for (path in attachedPaths.take(12)) {
                    val content = runCatching { files.readText(project, path) }.getOrNull() ?: continue
                    append("\n--- $path ---\n")
                    append(content.take(10_000))
                    if (content.length > 10_000) append("\n... [truncated]")
                }
            }
        }

    private suspend fun compactTree(project: ProjectEntity): String = buildString {
        for (entry in files.listFiles(project).take(120)) {
            append(if (entry.isDirectory) "${entry.relPath}/\n" else "${entry.relPath}\n")
            if (entry.isDirectory) {
                runCatching { files.listFiles(project, entry.relPath).take(20) }
                    .getOrNull()
                    ?.forEach { child ->
                        append("  ${child.name}${if (child.isDirectory) "/" else ""}\n")
                    }
            }
        }
    }

    /** Keeps the most recent turns within a character budget so long chats stay usable on mobile. */
    fun trim(messages: List<ChatMessage>, maxChars: Int = 48_000): List<ChatMessage> {
        val system = messages.filter { it.role == Role.SYSTEM }
        val rest = messages.filterNot { it.role == Role.SYSTEM }
        val kept = ArrayDeque<ChatMessage>()
        var size = system.sumOf { it.text.length }
        for (m in rest.asReversed()) {
            val cost = m.text.length + m.toolCalls.sumOf { it.argumentsJson.length } +
                m.toolResults.sumOf { it.content.length }
            if (size + cost > maxChars && kept.isNotEmpty()) break
            kept.addFirst(m)
            size += cost
        }
        return system + kept.toList()
    }
}
