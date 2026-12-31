package dev.mide.app.ai

import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.git.DiffLineKind
import dev.mide.app.data.git.JGitGateway
import dev.mide.app.data.settings.SecurityPrefs
import dev.mide.app.data.termux.TermuxBridge
import dev.mide.app.data.web.WebGateway
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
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
    private val web: WebGateway,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private fun args(call: ToolCall): JsonObject =
        runCatching { json.parseToJsonElement(call.argumentsJson).jsonObject }
            .getOrDefault(JsonObject(emptyMap()))

    private fun str(obj: JsonObject, key: String): String =
        obj[key]?.jsonPrimitive?.contentOrNull ?: ""

    private fun intArg(obj: JsonObject, key: String, default: Int): Int =
        obj[key]?.jsonPrimitive?.intOrNull ?: default

    private fun boolArg(obj: JsonObject, key: String, default: Boolean = false): Boolean =
        obj[key]?.jsonPrimitive?.contentOrNull?.lowercase()
            ?.let { it == "true" || it == "1" } ?: default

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
        visionEnabled: Boolean = false,
    ): ToolOutcome {
        val def = ToolRegistry.ALL.firstOrNull { it.name == call.name }
            ?: return ToolOutcome.Done(ToolResult(call.id, "Unknown tool: ${call.name}", isError = true))
        val obj = args(call)
        val path = try { safePath(str(obj, "path")) } catch (_: Exception) { null }
        val needsApproval = def.mutates && when {
            def.isShell -> security.requireApprovalForCommands
            call.name == "download_file" -> security.requireApprovalForDownloads
            else -> security.requireApprovalForEdits
        }
        if (!needsApproval) return ToolOutcome.Done(execute(call, project, security, visionEnabled))

        val summary = when (call.name) {
            "write_file" -> "Create/overwrite ${path ?: "?"}"
            "edit_file" -> "Edit ${path ?: "?"}"
            "apply_patch" -> "Apply patch to ${str(obj, "patch").lineSequence().count { it.startsWith("*** ") }} file(s)"
            "delete_file" -> "Delete ${path ?: "?"}"
            "create_dir" -> "Create folder ${path ?: "?"}"
            "rename_file" -> {
                val from = try { safePath(str(obj, "from")) } catch (_: Exception) { "?" }
                val to = try { safePath(str(obj, "to")) } catch (_: Exception) { "?" }
                "Rename $from → $to"
            }
            "git_commit" -> "Commit: ${str(obj, "message")}"
            "download_file" -> "Download ${str(obj, "url").take(120)} → ${path ?: "?"}"
            "run_command" -> "Run: ${str(obj, "command")}"
            else -> "Run ${call.name}"
        }
        val diffPreview = runCatching {
            when (call.name) {
                "write_file" -> {
                    val old = if (path != null) try { files.readText(project, path) } catch (_: Exception) { "" } else ""
                    DiffPreview.unified(old, str(obj, "content"), path.orEmpty())
                }
                "edit_file" -> {
                    val plan = planEdit(
                        project,
                        safePath(str(obj, "path")),
                        str(obj, "old_text"),
                        str(obj, "new_text"),
                        boolArg(obj, "replace_all"),
                        intArg(obj, "start_line", 0),
                        intArg(obj, "end_line", 0),
                    )
                    DiffPreview.unified(files.readText(project, plan.path), plan.next, plan.path)
                }
                "apply_patch" -> {
                    val oldByPath = mutableMapOf<String, String>()
                    val changes = PatchTools.parseAndApply(str(obj, "patch")) { rel ->
                        val old = oldByPath[rel]
                        if (old == null) {
                            try {
                                val text = files.readText(project, rel)
                                oldByPath[rel] = text
                                text
                            } catch (_: Exception) {
                                null
                            }
                        } else old
                    }
                    buildString {
                        for ((rel, next) in changes) {
                            append(DiffPreview.unified(oldByPath[rel].orEmpty(), next.orEmpty(), rel))
                            append('\n')
                        }
                    }
                }
                else -> null
            }
        }.getOrNull()
        return ToolOutcome.NeedsApproval(
            ToolPreview(call, summary, diffPreview, def.mutates, def.isShell)
        )
    }

    suspend fun execute(
        call: ToolCall,
        project: ProjectEntity,
        security: SecurityPrefs,
        visionEnabled: Boolean = false,
    ): ToolResult = try {
        val def = ToolRegistry.ALL.firstOrNull { it.name == call.name }
            ?: throw IllegalArgumentException("Unknown tool: ${call.name}")
        require(!def.requiresVision || visionEnabled) {
            "This model does not support vision; enable vision for this provider to use ${call.name}"
        }
        require(!def.isNetwork || security.webEnabled) {
            "Web tools are disabled. Enable 'Web access' in Settings → Security."
        }
        val obj = args(call)
        val content = when (call.name) {
            "list_files" -> {
                val dir = safePath(str(obj, "path").ifBlank { "" })
                val cap = intArg(obj, "max_entries", 200).coerceIn(1, 400)
                val entries = files.listFiles(project, dir)
                if (entries.isEmpty()) "(empty directory)"
                else entries.take(cap).joinToString("\n") {
                    "${if (it.isDirectory) "dir " else "file"} ${it.relPath}" +
                        if (it.isDirectory) "" else " (${SearchTools.formatSize(it.size)})"
                } + if (entries.size > cap) "\n[showing $cap of ${entries.size} entries]" else ""
            }
            "read_file" -> readFile(project, obj, visionEnabled)
            "read_media" -> {
                require(visionEnabled) { "This model does not support vision" }
                val media = files.readMedia(project, safePath(str(obj, "path")), intArg(obj, "max_edge", 1280))
                "data:${media.mimeType};base64,${media.base64}"
            }
            "write_file" -> {
                val path = safePath(str(obj, "path"))
                val text = str(obj, "content")
                files.writeText(project, path, text)
                "Wrote ${text.length} characters to $path"
            }
            "edit_file" -> {
                val plan = planEdit(
                    project,
                    safePath(str(obj, "path")),
                    str(obj, "old_text"),
                    str(obj, "new_text"),
                    boolArg(obj, "replace_all"),
                    intArg(obj, "start_line", 0),
                    intArg(obj, "end_line", 0),
                )
                files.writeText(project, plan.path, plan.next)
                "Replaced ${plan.count} occurrence(s) in ${plan.path}"
            }
            "apply_patch" -> {
                val patch = str(obj, "patch")
                val changes = PatchTools.parseAndApply(patch) { rel ->
                    try {
                        files.readText(project, rel)
                    } catch (_: Exception) {
                        null
                    }
                }
                for ((rel, next) in changes) {
                    if (next == null) files.delete(project, rel)
                    else files.writeText(project, rel, next)
                }
                "Applied patch to ${changes.size} file(s): ${changes.keys.joinToString(", ")}"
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
            "rename_file" -> {
                val from = safePath(str(obj, "from"))
                val to = safePath(str(obj, "to"))
                require(from != to) { "Source and destination are the same" }
                require(from.substringBeforeLast('/') == to.substringBeforeLast('/')) {
                    "Moving between folders is not supported; use write_file + delete_file"
                }
                require(!files.exists(project, to)) { "Destination already exists: $to" }
                files.rename(project, from, to)
                "Renamed $from → $to"
            }
            "find_files" -> SearchTools.findFiles(
                files, project, str(obj, "pattern"),
                safePath(str(obj, "path").ifBlank { "" }),
                intArg(obj, "max_results", 80),
            )
            "get_file_info" -> SearchTools.fileInfo(files, project, safePath(str(obj, "path")))
            "grep" -> SearchTools.grep(
                files, project, str(obj, "query"),
                safePath(str(obj, "path").ifBlank { "" }),
                boolArg(obj, "regex"),
                boolArg(obj, "ignore_case"),
                str(obj, "include"),
                intArg(obj, "context_lines", 0),
                intArg(obj, "max_results", 80),
            )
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
                val staged = boolArg(obj, "staged")
                val prefix = try { safePath(str(obj, "path")) } catch (_: Exception) { "" }
                val diffs = git.diffs(project, staged).filter { prefix.isEmpty() || it.path.startsWith(prefix) }
                if (diffs.isEmpty()) "(no diff)"
                else diffs.joinToString("\n") { d ->
                    "--- a/${d.path}\n+++ b/${d.path}\n" +
                        d.lines.filter { it.kind != DiffLineKind.HEADER }.joinToString("\n") { it.text }
                }.let { text ->
                    val cap = 24_000
                    text.take(cap) + if (text.length > cap) "\n[git diff truncated at $cap chars]" else ""
                }
            }
            "git_log" -> {
                val max = intArg(obj, "max", 15).coerceIn(1, 50)
                val commits = git.log(project, max)
                if (commits.isEmpty()) "(no commits)" else commits.joinToString("\n") { c ->
                    "${c.shortHash} ${c.message} (${c.author}, ${java.util.Date(c.date)})"
                }
            }
            "git_commit" -> {
                val message = str(obj, "message")
                require(message.isNotBlank()) { "Commit message is required" }
                val rawPaths = obj["paths"]?.jsonArray
                    ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                    ?.filter { it.isNotBlank() }
                    .orEmpty()
                val paths = rawPaths.map { safePath(it) }
                if (paths.isNotEmpty()) {
                    val staged = git.stage(project, paths)
                    if (!staged.success) throw IllegalStateException(staged.message)
                } else {
                    git.stageAll(project)
                }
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
                val cap = 24_000
                buildString {
                    append(res.combined.take(cap))
                    if (res.combined.length > cap) append("\n[output truncated at $cap chars]")
                    append("\n[exit code: ${res.exitCode}]")
                    if (res.truncated) append(" [output truncated by Termux]")
                }
            }
            "web_search" -> {
                val query = str(obj, "query")
                require(query.isNotBlank()) { "query is required" }
                val hits = web.search(query, intArg(obj, "max_results", 8), security.webSearchEndpoint)
                if (hits.isEmpty()) "No results for '$query'" else buildString {
                    hits.forEachIndexed { i, hit ->
                        append("${i + 1}. ${hit.title}\n   ${hit.url}\n")
                        if (hit.snippet.isNotBlank()) append("   ${hit.snippet.take(300)}\n")
                    }
                }
            }
            "web_fetch" -> {
                val url = str(obj, "url")
                require(url.isNotBlank()) { "url is required" }
                val page = web.fetch(url, intArg(obj, "max_chars", 12_000))
                buildString {
                    page.title?.let { append("Title: $it\n") }
                    append("URL: ${page.finalUrl}\nContent-Type: ${page.contentType}\n---\n")
                    append(page.text)
                    if (page.truncated) append("\n[page truncated]")
                }
            }
            "download_file" -> {
                val url = str(obj, "url")
                val dest = safePath(str(obj, "path"))
                require(url.isNotBlank()) { "url is required" }
                require(!files.exists(project, dest) || boolArg(obj, "overwrite")) {
                    "File already exists: $dest (set overwrite=true to replace)"
                }
                val downloaded = web.download(url)
                files.writeBytes(project, dest, downloaded.bytes)
                "Downloaded ${SearchTools.formatSize(downloaded.bytes.size.toLong())} from " +
                    "${downloaded.finalUrl} to $dest (${downloaded.contentType})"
            }
            else -> throw IllegalArgumentException("Unknown tool: ${call.name}")
        }
        if (content.startsWith("data:image/")) {
            val mime = content.substringAfter("data:").substringBefore(';')
            val data = content.substringAfter(',')
            ToolResult(
                call.id,
                "Image returned ($mime, ${SearchTools.formatSize(data.length * 3L / 4)}).",
                imageMimeType = mime,
                imageBase64 = data,
            )
        } else {
            ToolResult(call.id, content.ifBlank { "(no output)" })
        }
    } catch (e: Exception) {
        ToolResult(call.id, "${e.javaClass.simpleName}: ${e.message}", isError = true)
    }

    private suspend fun readFile(project: ProjectEntity, obj: JsonObject, visionEnabled: Boolean): String {
        val path = safePath(str(obj, "path"))
        val mime = try { files.mimeType(project, path) } catch (_: Exception) { "text/plain" }
        if (visionEnabled && mime.startsWith("image/") && mime != "image/svg+xml") {
            val media = files.readMedia(project, path, intArg(obj, "max_edge", 1280))
            return "data:${media.mimeType};base64,${media.base64}"
        }
        val start = intArg(obj, "start_line", 1).coerceAtLeast(1)
        val end = intArg(obj, "end_line", Int.MAX_VALUE).coerceAtLeast(start)
        val cap = intArg(obj, "max_chars", 24_000).coerceIn(500, 40_000)
        val slice = files.readLines(project, path, start, end)
        if (slice.lines.isEmpty()) {
            return "$path [empty file; ${slice.totalLines} line(s)]"
        }
        val out = StringBuilder()
        var emitted = 0
        var truncatedByChars = false
        for ((index, line) in slice.lines.withIndex()) {
            val lineNo = slice.startLine + index
            val row = "$lineNo: $line\n"
            if (out.length + row.length > cap) {
                truncatedByChars = true
                break
            }
            out.append(row)
            emitted++
        }
        val lastShown = slice.startLine + emitted - 1
        val rangeNote = "[lines ${slice.startLine}-$lastShown of ${slice.totalLines}]"
        val more = slice.totalLines > lastShown || truncatedByChars
        return "$path $rangeNote\n$out" + if (more) {
            "[truncated — use start_line/end_line to read the rest]"
        } else ""
    }

    private data class EditPlan(val path: String, val next: String, val count: Int)

    private suspend fun planEdit(
        project: ProjectEntity,
        path: String,
        oldText: String,
        newText: String,
        replaceAll: Boolean,
        startLine: Int,
        endLine: Int,
    ): EditPlan {
        require(oldText.isNotEmpty()) { "old_text must not be empty" }
        val scoped = startLine > 0 || endLine > 0
        if (!scoped) {
            val current = files.readText(project, path)
            val count = current.split(oldText).size - 1
            require(count > 0) { "old_text not found in $path" }
            require(replaceAll || count == 1) {
                "old_text matches $count times in $path; set replace_all=true or provide more context"
            }
            val next = if (replaceAll) current.replace(oldText, newText)
            else current.replaceFirst(oldText, newText)
            return EditPlan(path, next, if (replaceAll) count else 1)
        }
        val slice = files.readLines(project, path, startLine.coerceAtLeast(1), endLine.coerceAtLeast(startLine))
        val body = slice.lines.joinToString("\n")
        val count = body.split(oldText).size - 1
        require(count > 0) { "old_text not found in lines ${slice.startLine}-${slice.endLine} of $path" }
        require(replaceAll || count == 1) {
            "old_text matches $count times in lines ${slice.startLine}-${slice.endLine}; " +
                "set replace_all=true or narrow the range"
        }
        val replacement = (if (replaceAll) body.replace(oldText, newText)
        else body.replaceFirst(oldText, newText)).lineSequence().toList()
        val original = files.readText(project, path)
        val trailingNewline = original.endsWith("\n")
        val lines = original.lineSequence().toList().toMutableList()
        val from = slice.startLine - 1
        if (from + slice.lines.size <= lines.size) {
            lines.subList(from, from + slice.lines.size).clear()
            lines.addAll(from, replacement)
        } else {
            lines.addAll(from, replacement)
        }
        val joined = lines.joinToString("\n")
        return EditPlan(path, joined + if (trailingNewline && joined.isNotEmpty()) "\n" else "",
            if (replaceAll) count else 1)
    }
}
