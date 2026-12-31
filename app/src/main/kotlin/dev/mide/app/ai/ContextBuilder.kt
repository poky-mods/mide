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
    suspend fun systemPrompt(
        project: ProjectEntity,
        attachedPaths: List<String> = emptyList(),
        visionEnabled: Boolean = false,
        webEnabled: Boolean = false,
    ): String =
        buildString {
            append("You are MIde, a coding agent running inside a native Android IDE on the user's device.\n")
            append("Workspace: ${project.name} (${project.realPath ?: project.treeUri})\n")
            if (git.isRepository(project)) {
                runCatching { git.status(project).branch }.getOrNull()?.let { append("Git branch: $it\n") }
            }
            append("\nRules:\n")
            append("- Always use paths relative to the project root. Never use absolute paths in tool calls.\n")
            append("- For large files, use read_file with start_line/end_line instead of reading everything.\n")
            append("- Prefer edit_file with a unique old_text or apply_patch for multi-hunk changes; use write_file only for new files or full rewrites.\n")
            append("- Inspect files with read_file / grep / find_files before editing. Keep changes minimal.\n")
            append("- After code changes, run relevant checks with run_command when Termux is available.\n")
            append("- Never call git_commit unless the user explicitly asks to commit.\n")
            if (visionEnabled) {
                append("- You can view images in the project with read_file or read_media.\n")
            }
            if (webEnabled) {
                append("- web_search / web_fetch / download_file are available; never fetch private or local addresses.\n")
            }
            append("- Explain changes briefly after finishing.\n")

            val tree = runCatching { compactTree(project) }.getOrNull()
            if (!tree.isNullOrBlank()) {
                append("\nProject files (top levels):\n```\n")
                append(tree)
                append("\n```\n")
            }
            if (attachedPaths.isNotEmpty()) {
                append("\nAttached files selected by the user: ${attachedPaths.take(12).joinToString(", ")}\n")
            }
        }

    /** Builds a user message carrying attached text and (for vision models) downscaled images. */
    suspend fun attachmentMessage(
        project: ProjectEntity,
        attachedPaths: List<String>,
        visionEnabled: Boolean,
    ): ChatMessage? {
        if (attachedPaths.isEmpty()) return null
        val parts = mutableListOf<ContentPart>()
        val notes = mutableListOf<String>()
        for (path in attachedPaths.take(12)) {
            val mime = runCatching { files.mimeType(project, path) }.getOrDefault("text/plain")
            if (visionEnabled && mime.startsWith("image/") && mime != "image/svg+xml") {
                val media = runCatching { files.readMedia(project, path) }.getOrNull() ?: continue
                parts += ContentPart.Image(media.mimeType, media.base64)
                notes += "Attached image: $path (${media.width}x${media.height})"
            } else {
                val content = runCatching { files.readText(project, path) }.getOrNull() ?: continue
                val capped = content.take(10_000)
                notes += "--- $path ---\n$capped" +
                    if (content.length > 10_000) "\n... [truncated]" else ""
            }
        }
        if (notes.isEmpty() && parts.isEmpty()) return null
        if (notes.isNotEmpty()) parts.add(0, ContentPart.Text(notes.joinToString("\n\n")))
        return ChatMessage(Role.USER, "", parts = parts)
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
                m.toolResults.sumOf { it.content.length } +
                m.parts.sumOf { (it as? ContentPart.Text)?.text?.length ?: 0 }
            val pairsWithKeptTools = m.role == Role.ASSISTANT && m.toolCalls.isNotEmpty() &&
                kept.any { it.role == Role.TOOL }
            if (!pairsWithKeptTools && size + cost > maxChars && kept.isNotEmpty()) break
            kept.addFirst(m)
            size += cost
        }
        return dropOrphanToolResults(system + kept.toList())
    }

    /** Providers reject tool_result blocks without a matching assistant tool_calls message. */
    private fun dropOrphanToolResults(messages: List<ChatMessage>): List<ChatMessage> {
        var declaredIds = emptySet<String>()
        val out = mutableListOf<ChatMessage>()
        for (m in messages) {
            when (m.role) {
                Role.TOOL -> {
                    val valid = m.toolResults.filter { it.toolCallId in declaredIds }
                    if (valid.isNotEmpty()) out += m.copy(toolResults = valid)
                }
                Role.ASSISTANT -> {
                    out += m
                    declaredIds += m.toolCalls.map { it.id }
                }
                else -> out += m
            }
        }
        return out
    }
}
