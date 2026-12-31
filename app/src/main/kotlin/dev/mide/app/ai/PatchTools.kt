package dev.mide.app.ai

/** Applies MIde's compact multi-hunk patch format used by the apply_patch tool. */
object PatchTools {
    private data class PatchLine(val kind: Char, val text: String)
    private data class Hunk(val lines: List<PatchLine>)
    private sealed interface PatchOp {
        data class Update(val path: String, val hunks: List<Hunk>) : PatchOp
        data class Add(val path: String, val lines: List<String>) : PatchOp
        data class Delete(val path: String) : PatchOp
    }

    /** Returns path -> new content (or null for deleted files) without writing anything. */
    suspend fun parseAndApply(patch: String, read: suspend (String) -> String?): Map<String, String?> {
        val ops = parse(patch)
        require(ops.isNotEmpty()) { "Patch contains no operations" }
        val result = LinkedHashMap<String, String?>()
        for (op in ops) {
            when (op) {
                is PatchOp.Add -> {
                    require(read(op.path) == null) { "File already exists: ${op.path}" }
                    result[op.path] = op.lines.joinToString("\n") + if (op.lines.isNotEmpty()) "\n" else ""
                }
                is PatchOp.Delete -> {
                    require(read(op.path) != null) { "File not found: ${op.path}" }
                    result[op.path] = null
                }
                is PatchOp.Update -> {
                    val original = read(op.path)
                        ?: throw IllegalArgumentException("File not found: ${op.path}")
                    require(op.hunks.isNotEmpty()) { "No hunks for ${op.path}" }
                    val trailingNewline = original.endsWith("\n")
                    val lines = original.lineSequence().toList().toMutableList()
                    var cursor = 0
                    for ((hunkIndex, hunk) in op.hunks.withIndex()) {
                        val needle = hunk.lines.filter { it.kind == ' ' || it.kind == '-' }.map { it.text }
                        val replacement = hunk.lines.filter { it.kind == ' ' || it.kind == '+' }.map { it.text }
                        val found = findHunk(lines, needle, cursor)
                            ?: throw IllegalArgumentException(
                                "Hunk ${hunkIndex + 1} does not match ${op.path} (context changed)"
                            )
                        lines.subList(found, found + needle.size).clear()
                        lines.addAll(found, replacement)
                        cursor = found + replacement.size
                    }
                    val joined = lines.joinToString("\n")
                    result[op.path] = joined + if (trailingNewline && joined.isNotEmpty()) "\n" else ""
                }
            }
        }
        return result
    }

    private fun findHunk(lines: List<String>, needle: List<String>, from: Int): Int? {
        if (needle.isEmpty()) return from.coerceAtMost(lines.size)
        if (needle.size > lines.size) return null
        for (start in from..(lines.size - needle.size)) {
            var matches = true
            for (i in needle.indices) {
                if (lines[start + i] != needle[i]) {
                    matches = false
                    break
                }
            }
            if (matches) return start
        }
        // Retry from the top in case hunks are listed out of order.
        if (from > 0) {
            for (start in 0..minOf(from, lines.size - needle.size)) {
                var matches = true
                for (i in needle.indices) {
                    if (lines[start + i] != needle[i]) {
                        matches = false
                        break
                    }
                }
                if (matches) return start
            }
        }
        return null
    }

    private fun parse(patch: String): List<PatchOp> {
        require(patch.trim().startsWith("*** Begin Patch")) {
            "Patch must start with '*** Begin Patch'"
        }
        val ops = mutableListOf<PatchOp>()
        var currentUpdate: PatchOp.Update? = null
        var currentHunk = mutableListOf<PatchLine>()
        var addPath: String? = null
        var addLines: MutableList<String>? = null
        var ended = false

        fun flushHunk() {
            currentUpdate?.let { update ->
                if (currentHunk.isNotEmpty()) {
                    currentUpdate = update.copy(hunks = update.hunks + Hunk(currentHunk.toList()))
                }
            }
            currentHunk.clear()
        }

        fun flushOp() {
            flushHunk()
            currentUpdate?.let { ops += it }
            currentUpdate = null
            val path = addPath
            val lines = addLines
            if (path != null && lines != null) ops += PatchOp.Add(path, lines.toList())
            addPath = null
            addLines = null
        }

        for (raw in patch.lineSequence()) {
            val line = raw.removeSuffix("\r")
            when {
                line == "*** End Patch" -> {
                    flushOp()
                    ended = true
                    break
                }
                line == "*** Begin Patch" -> Unit
                line.startsWith("*** Update File: ") -> {
                    flushOp()
                    currentUpdate = PatchOp.Update(line.removePrefix("*** Update File: ").trim(), emptyList())
                }
                line.startsWith("*** Add File: ") -> {
                    flushOp()
                    addPath = line.removePrefix("*** Add File: ").trim()
                    addLines = mutableListOf()
                }
                line.startsWith("*** Delete File: ") -> {
                    flushOp()
                    ops += PatchOp.Delete(line.removePrefix("*** Delete File: ").trim())
                }
                line.startsWith("@@") -> flushHunk()
                addLines != null -> addLines!! += line.removePrefix("+")
                currentUpdate != null && line.startsWith(" ") -> currentHunk += PatchLine(' ', line.drop(1))
                currentUpdate != null && line.startsWith("-") -> currentHunk += PatchLine('-', line.drop(1))
                currentUpdate != null && line.startsWith("+") -> currentHunk += PatchLine('+', line.drop(1))
            }
        }
        require(ended) { "Patch must end with '*** End Patch'" }
        flushOp()
        return ops
    }
}
