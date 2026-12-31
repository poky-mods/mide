package dev.mide.app.ai

import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.FileEntry
import dev.mide.app.data.fs.ProjectFileRepository

object SearchTools {
    fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < glob.length) {
            when (glob[i]) {
                '*' -> {
                    if (i + 1 < glob.length && glob[i + 1] == '*') {
                        sb.append(".*")
                        i++
                    } else {
                        sb.append("[^/]*")
                    }
                }
                '?' -> sb.append("[^/]")
                else -> sb.append(Regex.escape(glob[i].toString()))
            }
            i++
        }
        sb.append('$')
        return Regex(sb.toString(), setOf(RegexOption.IGNORE_CASE))
    }

    suspend fun grep(
        files: ProjectFileRepository,
        project: ProjectEntity,
        query: String,
        startDir: String,
        regex: Boolean,
        ignoreCase: Boolean,
        include: String,
        contextLines: Int,
        maxResults: Int,
    ): String {
        require(query.isNotEmpty()) { "query is required" }
        val cap = maxResults.coerceIn(1, 200)
        val flags = buildSet {
            if (ignoreCase) add(RegexOption.IGNORE_CASE)
            add(RegexOption.DOT_MATCHES_ALL)
        }
        val pattern = if (regex) Regex(query, flags) else Regex(Regex.escape(query), flags)
        val filePattern = include.takeIf { it.isNotBlank() }?.let { globToRegex(it) }
        val context = contextLines.coerceIn(0, 5)
        val matches = mutableListOf<Match>()
        var filesSearched = 0

        suspend fun walk(rel: String, depth: Int) {
            if (depth > 8 || matches.size >= cap) return
            for (entry in runCatching { files.listFiles(project, rel) }.getOrDefault(emptyList())) {
                if (matches.size >= cap) return
                if (entry.isDirectory) {
                    walk(entry.relPath, depth + 1)
                } else {
                    if (filePattern != null && !filePattern.matches(entry.name) &&
                        !filePattern.matches(entry.relPath)
                    ) continue
                    if (entry.size > 1_000_000L) continue
                    val text = runCatching { files.readText(project, entry.relPath) }.getOrNull() ?: continue
                    if (text.length > 1_000_000 || text.indexOf('\u0000') >= 0) continue
                    filesSearched++
                    val lines = text.lineSequence().toList()
                    lines.forEachIndexed { index, line ->
                        if (matches.size >= cap) return@forEachIndexed
                        if (pattern.containsMatchIn(line)) {
                            matches += Match(entry.relPath, index, lines)
                        }
                    }
                }
            }
        }
        walk(startDir, 0)
        if (matches.isEmpty()) return "No matches for '$query' (searched $filesSearched files)"

        val out = StringBuilder()
        val emittedLines = mutableSetOf<String>()
        for (m in matches) {
            val keyPrefix = "${m.path}:"
            val from = maxOf(0, m.lineIndex - context)
            val to = minOf(m.lines.lastIndex, m.lineIndex + context)
            for (i in from..to) {
                val key = "$keyPrefix$i"
                if (!emittedLines.add(key)) continue
                val marker = if (i == m.lineIndex) ':' else '-'
                out.append("${m.path}:${i + 1}$marker ${m.lines[i].take(240)}\n")
            }
            if (context > 0) out.append("--\n")
        }
        val suffix = if (matches.size >= cap) {
            "\n[truncated at $cap matches; narrow query, path, or include glob]"
        } else {
            "\n[${matches.size} match(es) in $filesSearched files]"
        }
        return out.toString().trimEnd() + suffix
    }

    suspend fun findFiles(
        files: ProjectFileRepository,
        project: ProjectEntity,
        pattern: String,
        startDir: String,
        maxResults: Int,
    ): String {
        require(pattern.isNotBlank()) { "pattern is required" }
        val cap = maxResults.coerceIn(1, 200)
        val regex = globToRegex(pattern)
        val hits = mutableListOf<FileEntry>()

        suspend fun walk(rel: String, depth: Int) {
            if (depth > 8 || hits.size >= cap) return
            for (entry in runCatching { files.listFiles(project, rel) }.getOrDefault(emptyList())) {
                if (hits.size >= cap) return
                if (regex.matches(entry.name) || regex.matches(entry.relPath)) hits += entry
                if (entry.isDirectory) walk(entry.relPath, depth + 1)
            }
        }
        walk(startDir, 0)
        if (hits.isEmpty()) return "No files matching '$pattern'"
        return hits.joinToString("\n") {
            "${if (it.isDirectory) "dir " else "file"} ${it.relPath} (${formatSize(it.size)})"
        } + if (hits.size >= cap) "\n[truncated at $cap results]" else ""
    }

    suspend fun fileInfo(files: ProjectFileRepository, project: ProjectEntity, path: String): String {
        val info = files.fileInfo(project, path)
        return buildString {
            append("Path: ${info.relPath}\n")
            append("Type: ${if (info.isDirectory) "directory" else info.mimeType}\n")
            append("Size: ${formatSize(info.size)} (${info.size} bytes)\n")
            info.lineCount?.let { append("Lines: $it\n") }
        }.trimEnd()
    }

    fun formatSize(bytes: Long): String = when {
        bytes < 1024 -> "$bytes B"
        bytes < 1024 * 1024 -> "%.1f KB".format(bytes / 1024.0)
        else -> "%.1f MB".format(bytes / (1024.0 * 1024.0))
    }

    private data class Match(val path: String, val lineIndex: Int, val lines: List<String>)
}
