package dev.mide.app.data.git

data class GitChange(
    val path: String,
    val status: Char, // A, M, D, R, U
    val staged: Boolean,
)

data class GitStatus(
    val branch: String = "HEAD",
    val staged: List<GitChange> = emptyList(),
    val unstaged: List<GitChange> = emptyList(),
    val untracked: List<GitChange> = emptyList(),
    val conflicting: List<GitChange> = emptyList(),
    val ahead: Int = 0,
    val behind: Int = 0,
    val hasRemote: Boolean = false,
) {
    val isClean: Boolean
        get() = staged.isEmpty() && unstaged.isEmpty() && untracked.isEmpty() && conflicting.isEmpty()
}

enum class DiffLineKind { HEADER, HUNK, ADD, DEL, CONTEXT }

data class DiffLine(val kind: DiffLineKind, val text: String)

data class FileDiff(
    val path: String,
    val lines: List<DiffLine>,
    val additions: Int,
    val deletions: Int,
    val isBinary: Boolean = false,
)

data class CommitInfo(
    val hash: String,
    val shortHash: String,
    val message: String,
    val author: String,
    val date: Long,
)

data class GitOperationResult(
    val success: Boolean,
    val message: String = "",
    val conflict: Boolean = false,
)
