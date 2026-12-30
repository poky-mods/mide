package dev.mide.app.ai

data class ToolDefinition(
    val name: String,
    val description: String,
    val parametersJson: String,
    val mutates: Boolean = false,
    val isShell: Boolean = false,
)

object ToolRegistry {
    private const val PATH = """{"type":"string","description":"Path relative to project root"}"""

    val ALL: List<ToolDefinition> = listOf(
        ToolDefinition(
            "list_files",
            "List files and folders in the project. Pass '' or '.' for root.",
            """{"type":"object","properties":{"path":{"type":"string","description":"Relative directory path"}},"required":[]}""",
        ),
        ToolDefinition(
            "read_file",
            "Read the full text content of a project file.",
            """{"type":"object","properties":{"path":$PATH},"required":["path"]}""",
        ),
        ToolDefinition(
            "write_file",
            "Create a new file or overwrite an existing file with the given content.",
            """{"type":"object","properties":{"path":$PATH,"content":{"type":"string","description":"Full file content"}},"required":["path","content"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "edit_file",
            "Replace an exact substring in a file (find and replace). Prefer this over write_file for small edits.",
            """{"type":"object","properties":{"path":$PATH,"old_text":{"type":"string"},"new_text":{"type":"string"}},"required":["path","old_text","new_text"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "delete_file",
            "Delete a file from the project.",
            """{"type":"object","properties":{"path":$PATH},"required":["path"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "create_dir",
            "Create a directory in the project.",
            """{"type":"object","properties":{"path":$PATH},"required":["path"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "grep",
            "Search file contents for a string or regex. Returns path:line matches (capped at 80).",
            """{"type":"object","properties":{"query":{"type":"string"},"path":{"type":"string","description":"Optional subdirectory to search"},"regex":{"type":"boolean"}},"required":["query"]}""",
        ),
        ToolDefinition(
            "git_status",
            "Show current git branch, staged/unstaged/untracked changes, and ahead/behind counts.",
            """{"type":"object","properties":{},"required":[]}""",
        ),
        ToolDefinition(
            "git_diff",
            "Show unified diff of working tree or staged changes.",
            """{"type":"object","properties":{"staged":{"type":"boolean"}},"required":[]}""",
        ),
        ToolDefinition(
            "git_commit",
            "Stage all changes and create a git commit with the given message. Only call when the user asks to commit.",
            """{"type":"object","properties":{"message":{"type":"string"}},"required":["message"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "run_command",
            "Run a shell command in the project directory via Termux. Restricted to the user's allowlist.",
            """{"type":"object","properties":{"command":{"type":"string","description":"Shell command to execute"}},"required":["command"]}""",
            mutates = true,
            isShell = true,
        ),
    )

    fun active(toolsEnabled: Boolean, shellEnabled: Boolean): List<ToolDefinition> =
        if (!toolsEnabled) emptyList()
        else ALL.filter { shellEnabled || !it.isShell }
}
