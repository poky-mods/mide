package dev.mide.app.ai

data class ToolDefinition(
    val name: String,
    val description: String,
    val parametersJson: String,
    val mutates: Boolean = false,
    val isShell: Boolean = false,
    val isNetwork: Boolean = false,
    val requiresVision: Boolean = false,
)

object ToolRegistry {
    private const val PATH = """{"type":"string","description":"Path relative to project root"}"""
    private const val MAX_RESULTS = """{"type":"integer","description":"Maximum results to return"}"""

    val ALL: List<ToolDefinition> = listOf(
        ToolDefinition(
            "list_files",
            "List files and folders in the project with sizes. Pass '' or '.' for root.",
            """{"type":"object","properties":{"path":{"type":"string","description":"Relative directory path"},"max_entries":{"type":"integer","description":"Maximum entries (default 200)"}},"required":[]}""",
        ),
        ToolDefinition(
            "read_file",
            "Read text from a project file, optionally a specific line range. For image files on vision-capable models, returns the image instead of text. Always reports total line count and truncation.",
            """{"type":"object","properties":{"path":$PATH,"start_line":{"type":"integer","description":"1-based first line (inclusive)"},"end_line":{"type":"integer","description":"1-based last line (inclusive)"},"max_chars":{"type":"integer","description":"Character cap for the returned slice (default 24000)"}},"required":["path"]}""",
        ),
        ToolDefinition(
            "read_media",
            "View an image file in the project (PNG, JPEG, WebP, GIF) as an image attachment. Downscaled for mobile; use start_line/end_line with read_file for text.",
            """{"type":"object","properties":{"path":$PATH,"max_edge":{"type":"integer","description":"Maximum image edge in pixels (default 1280, max 1536)"}},"required":["path"]}""",
            requiresVision = true,
        ),
        ToolDefinition(
            "write_file",
            "Create a new file or overwrite an existing file with the given content.",
            """{"type":"object","properties":{"path":$PATH,"content":{"type":"string","description":"Full file content"}},"required":["path","content"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "edit_file",
            "Replace an exact substring in a file. Requires a unique match by default; set replace_all=true to replace every occurrence, or start_line/end_line to scope the search to a line range.",
            """{"type":"object","properties":{"path":$PATH,"old_text":{"type":"string"},"new_text":{"type":"string"},"replace_all":{"type":"boolean","description":"Replace all occurrences instead of requiring a unique match"},"start_line":{"type":"integer","description":"1-based first line to search"},"end_line":{"type":"integer","description":"1-based last line to search"}},"required":["path","old_text","new_text"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "apply_patch",
            "Apply a multi-hunk patch using '*** Begin Patch' / '*** Update File: path' / '@@' / context lines prefixed with ' ', '+' and '-' / '*** End Patch'. Ideal for several edits at once.",
            """{"type":"object","properties":{"patch":{"type":"string","description":"Patch text in MIde apply_patch format"}},"required":["patch"]}""",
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
            "rename_file",
            "Rename a file or folder within its current folder (moving across folders is not supported).",
            """{"type":"object","properties":{"from":{"type":"string","description":"Current relative path"},"to":{"type":"string","description":"New relative path"}},"required":["from","to"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "find_files",
            "Find files by name glob (e.g. '*.kt', '**/test*'). Returns paths with sizes.",
            """{"type":"object","properties":{"pattern":{"type":"string","description":"Filename glob, case-insensitive"},"path":{"type":"string","description":"Optional subdirectory to search"},"max_results":$MAX_RESULTS},"required":["pattern"]}""",
        ),
        ToolDefinition(
            "get_file_info",
            "Get a file's size, MIME type, and line count without loading its content.",
            """{"type":"object","properties":{"path":$PATH},"required":["path"]}""",
        ),
        ToolDefinition(
            "grep",
            "Search file contents for a string or regex. Returns path:line matches with optional context and truncation metadata.",
            """{"type":"object","properties":{"query":{"type":"string"},"path":{"type":"string","description":"Optional subdirectory to search"},"regex":{"type":"boolean"},"ignore_case":{"type":"boolean"},"include":{"type":"string","description":"Optional filename glob, e.g. '*.kt'"},"context_lines":{"type":"integer","description":"Lines of context around each match"},"max_results":$MAX_RESULTS},"required":["query"]}""",
        ),
        ToolDefinition(
            "git_status",
            "Show current git branch, staged/unstaged/untracked changes, and ahead/behind counts.",
            """{"type":"object","properties":{},"required":[]}""",
        ),
        ToolDefinition(
            "git_diff",
            "Show unified diff of working tree or staged changes, optionally filtered to one path.",
            """{"type":"object","properties":{"staged":{"type":"boolean"},"path":{"type":"string","description":"Optional path prefix filter"}},"required":[]}""",
        ),
        ToolDefinition(
            "git_log",
            "Show recent git commits (hash, message, author, date).",
            """{"type":"object","properties":{"max":{"type":"integer","description":"Maximum commits (default 15)"}},"required":[]}""",
        ),
        ToolDefinition(
            "git_commit",
            "Create a git commit with the given message. Stages all changes when paths is omitted, otherwise stages only the listed paths. Only call when the user asks to commit.",
            """{"type":"object","properties":{"message":{"type":"string"},"paths":{"type":"array","items":{"type":"string"},"description":"Optional paths to stage before committing"}},"required":["message"]}""",
            mutates = true,
        ),
        ToolDefinition(
            "run_command",
            "Run a shell command in the project directory via Termux. Restricted to the user's allowlist.",
            """{"type":"object","properties":{"command":{"type":"string","description":"Shell command to execute"}},"required":["command"]}""",
            mutates = true,
            isShell = true,
        ),
        ToolDefinition(
            "web_search",
            "Search the web for current information and return titles, URLs and snippets.",
            """{"type":"object","properties":{"query":{"type":"string"},"max_results":{"type":"integer","description":"Maximum results (default 8, max 15)"}},"required":["query"]}""",
            isNetwork = true,
        ),
        ToolDefinition(
            "web_fetch",
            "Fetch a public http(s) URL and return its title and readable text. Private/local addresses are blocked.",
            """{"type":"object","properties":{"url":{"type":"string"},"max_chars":{"type":"integer","description":"Maximum characters to return (default 12000)"}},"required":["url"]}""",
            isNetwork = true,
        ),
        ToolDefinition(
            "download_file",
            "Download a public http(s) URL into a path in the project. Private/local addresses are blocked.",
            """{"type":"object","properties":{"url":{"type":"string"},"path":$PATH,"overwrite":{"type":"boolean","description":"Overwrite an existing file (default false)"}},"required":["url","path"]}""",
            mutates = true,
            isNetwork = true,
        ),
    )

    fun active(
        toolsEnabled: Boolean,
        shellEnabled: Boolean = false,
        visionEnabled: Boolean = false,
        webEnabled: Boolean = false,
    ): List<ToolDefinition> = if (!toolsEnabled) emptyList() else ALL.filter {
        (shellEnabled || !it.isShell) &&
            (visionEnabled || !it.requiresVision) &&
            (webEnabled || !it.isNetwork)
    }
}
