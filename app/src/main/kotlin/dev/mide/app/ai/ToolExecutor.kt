package dev.mide.app.ai

import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.git.DiffLineKind
import dev.mide.app.data.git.JGitGateway
import dev.mide.app.data.settings.SecurityPrefs
import dev.mide.app.data.termux.TermuxBridge
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import javax.inject.Inject
import javax.inject.Singleton

data class ToolPreview(
    val call: ToolCall,
    val summary: String,
    val diffPreview: String? = null,
    val mutates: Boolean,
    val isShell: Boolean,
)

sealed interface ToolOutcome {
    data class NeedsApproval(val preview: ToolPreview) : ToolOutcome
    data class Done(val result: ToolResult, val changedPaths: List<String> = emptyList()) : ToolOutcome
}

@Singleton
class ToolExecutor @Inject constructor(
    private val files: ProjectFileRepository,
    private val git: JGitGateway,
    private val termux: TermuxBridge,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun args(call: ToolCall): JsonObject =
        runCatching { json.parseToJsonElement(call.argumentsJson).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))

    private fun str(obj: JsonObject, key: String): String =
        obj[key]?.jsonPrimitive?.contentOrNull ?: ""

    private fun safePath(raw: String): String {
        val path = raw.trim().trimStart('/').replace('\\', '/')
        require(path.isNotBlank() && path.split('/').none { it == ".." }) {
            "Invalid relative path: $raw"
        }
        return path
    }

    suspend fun prepare(
        call: ToolCall,
        project: ProjectEntity,
        security: SecurityPrefs,
    ): ToolOutcome {
        val def = ToolRegistry.ALL.firstOrNull { it.name == call.name }
            ?: return ToolOutcome.Done(ToolResult(call.id, "Unknown tool: ${call.name}", isError = true))
        val obj = args(call)
        val path = runCatching { safePath(str(obj, "path")) }.getOrNull()
        val needsApproval = def.mutates && (
            (def.isShell && security.requireApprovalForCommands) ||
                (!def.isShell && security.requireApprovalForEdits)
        )
        if (!needsApproval) return ToolOutcome.Done(execute(call, project, security))

        val summary = when (call.name) {
            "write_file" -> "Create/overwrite ${path ?: "?"}"
            "edit_file" -> "Edit ${path ?: "?"}"
            "delete_file" -> "Delete ${path ?: "?"}"
            "create_dir" -> "Create folder ${path ?: "?"}"
            "git_commit" -> "Commit: ${str(obj, "message")}"
            "run_command" -> "Run: ${str(obj, "command")}"
            else -> "Run ${call.name}"
        }
        val diffPreview = when (call.name) {
            "write_file" -> runCatching {
                val old = files.readText(project, safePath(str(obj, "path")))
                unifiedPreview(old, str(obj, "content"), path.orEmpty())
            }.getOrNull() ?: "+ ${str(obj, "content").take(1200)}"
            "edit_file" -> runCatching {
                val old = files.readText(project, safePath(str(obj, "path")))
                val next = old.replace(str(obj, "old_text"), str(obj, "new_text"))
                unifiedPreview(old, next, path.orEmpty())
            }.getOrNull()
            else -> null
        }
        return ToolOutcome.NeedsApproval(
            ToolPreview(call, summary, diffPreview, def.mutates, def.isShell)
        )
    }

    private fun unifiedPreview(old: String, new: String, path: String): String {
        if (old == new) return "(no changes)"
        val out = StringBuilder("--- a/$path\n+++ b/$path\n")
        val oldLines = old.lineSequence().take(200).toList()
        val newLines = new.lineSequence().take(200).toList()
        oldLines.forEach { out.append("- $it\n") }
        newLines.forEach { out.append("+ $it\n") }
        return out.toString().take(3000)
    }

    suspend fun execute(
        call: ToolCall,
        project: ProjectEntity,
        security: SecurityPrefs,
    ): ToolResult = try {
        val obj = args(call)
        val content = when (call.name) {
            "list_files" -> {
                val dir = safePath(str(obj, "path").ifBlank { "" })
                val entries = files.listFiles(project, dir)
                if (entries.isEmpty()) "(empty directory)"
                else entries.joinToString("\n") { "${if (it.isDirectory) "dir " else "file"} ${it.relPath}" }
            }
            "read_file" -> files.readText(project, safePath(str(obj, "path"))).take(40_000)
            "write_file" -> {
                val path = safePath(str(obj, "path"))
                files.writeText(project, path, str(obj, "content"))
                "Wrote ${str(obj, "content").length} characters to $path"
            }
            "edit_file" -> {
                val path = safePath(str(obj, "path"))
                val oldText = str(obj, "old_text")
                val newText = str(obj, "new_text")
                require(oldText.isNotEmpty()) { "old_text must not be empty" }
                val current = files.readText(project, path)
                val count = current.split(oldText).size - 1
                require(count > 0) { "old_text not found in $path" }
                files.writeText(project, path, current.replace(oldText, newText, ignoreCase = false))
                "Replaced $count occurrence(s) in $path"
            }
            "delete_file" -> {
                val path = safePath(str(obj, "path"))
                files.delete(project, path)
                "Deleted $path"
            }
            "create_dir" -> {
                val path = safePath(str(obj, "path"))
                files.createDirectory(project, path)
                "Created directory $path"
            }
            "grep" -> grep(project, str(obj, "query"), safePath(str(obj, "path")),
                obj["regex"]?.jsonPrimitive?.contentOrNull == "true")
            "git_status" -> {
                val s = git.status(project)
                buildString {
                    append("Branch: ${s.branch}")
                    if (s.hasRemote) append(" (ahead ${s.ahead}, behind ${s.behind})")
                    append('\n')
                    if (s.isClean) append("Working tree clean\n")
                    s.staged.forEach { append("M  ${it.path}\n") }
                    s.unstaged.forEach { append(" M ${it.path}\n") }
                    s.untracked.forEach { append("?? ${it.path}\n") }
                    s.conflicting.forEach { append("UU ${it.path}\n") }
                }
            }
            "git_diff" -> {
                val staged = obj["staged"]?.jsonPrimitive?.contentOrNull == "true"
                val diffs = git.diffs(project, staged)
                if (diffs.isEmpty()) "(no diff)"
                else diffs.joinToString("\n") { d ->
                    "--- a/${d.path}\n+++ b/${d.path}\n" +
                        d.lines.filter { it.kind != DiffLineKind.HEADER }.joinToString("\n") { it.text }
                }.take(24_000)
            }
            "git_commit" -> {
                val message = str(obj, "message")
                require(message.isNotBlank()) { "Commit message is required" }
                git.stageAll(project)
                val res = git.commit(project, message)
                if (!res.success) throw IllegalStateException(res.message)
                res.message
            }
            "run_command" -> {
                val command = str(obj, "command")
                require(command.isNotBlank()) { "command is required" }
                if (!termux.isCommandAllowed(command, security.commandAllowlist)) {
                    throw SecurityException(
                        "Command not in allowlist: ${command.substringBefore(' ')}. " +
                            "Allowed: ${security.commandAllowlist.joinToString(", ")}"
                    )
                }
                val res = termux.execute(project, command)
                buildString {
                    append(res.combined)
                    append("\n[exit code: ${res.exitCode}]")
                    if (res.truncated) append(" [output truncated by Termux]")
                }
            }
            else -> throw IllegalArgumentException("Unknown tool: ${call.name}")
        }
        ToolResult(call.id, content.ifBlank { "(no output)" })
    } catch (e: Exception) {
        ToolResult(call.id, "${e.javaClass.simpleName}: ${e.message}", isError = true)
    }

    private suspend fun grep(project: ProjectEntity, query: String, startDir: String, regex: Boolean): String {
        require(query.isNotEmpty()) { "query is required" }
        val pattern = if (regex) Regex(query) else Regex(Regex.escape(query))
        val matches = mutableListOf<String>()
        suspend fun walk(rel: String, depth: Int) {
            if (depth > 6 || matches.size >= 80) return
            for (entry in runCatching { files.listFiles(project, rel) }.getOrDefault(emptyList())) {
                if (matches.size >= 80) return
                if (entry.isDirectory) {
                    walk(entry.relPath, depth + 1)
                } else {
                    val text = runCatching { files.readText(project, entry.relPath) }.getOrNull()
                        ?: continue
                    if (text.length > 400_000) continue
                    text.lineSequence().forEachIndexed { index, line ->
                        if (matches.size >= 80) return@forEachIndexed
                        if (pattern.containsMatchIn(line)) {
                            matches += "${entry.relPath}:${index + 1}: ${line.take(240)}"
                        }
                    }
                }
            }
        }
        walk(startDir, 0)
        return if (matches.isEmpty()) "No matches for '$query'" else matches.joinToString("\n")
    }
}
