package dev.mide.app.data.settings

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.mideDataStore by preferencesDataStore(name = "mide_prefs")

enum class ThemeMode { DARK, LIGHT, SYSTEM }

data class EditorPrefs(
    val fontSize: Int = 15,
    val tabSize: Int = 2,
    val wordWrap: Boolean = false,
    val showLineNumbers: Boolean = true,
    val themeMode: ThemeMode = ThemeMode.DARK,
)

data class SecurityPrefs(
    val biometricLock: Boolean = false,
    val toolsEnabled: Boolean = true,
    val requireApprovalForEdits: Boolean = true,
    val requireApprovalForCommands: Boolean = true,
    val commandAllowlist: Set<String> = DEFAULT_ALLOWLIST,
    /** Exposes web_search / web_fetch / download_file to the agent. Off by default. */
    val webEnabled: Boolean = false,
    val requireApprovalForDownloads: Boolean = true,
    /** Optional SearXNG base URL (JSON API); blank uses DuckDuckGo HTML search. */
    val webSearchEndpoint: String = "",
) {
    companion object {
        val DEFAULT_ALLOWLIST = setOf(
            "git", "ls", "cat", "pwd", "find", "grep", "rg", "node", "npm", "pnpm",
            "python", "python3", "go", "cargo", "gradle", "mvn", "make", "echo",
            "mkdir", "touch", "cp", "mv", "rm", "sed", "awk", "head", "tail", "diff",
        )
    }
}

@Singleton
class AppPreferences @Inject constructor(
    private val context: Context,
) {
    private object Keys {
        val ACTIVE_PROJECT = stringPreferencesKey("active_project_id")
        val FONT_SIZE = intPreferencesKey("editor_font_size")
        val TAB_SIZE = intPreferencesKey("editor_tab_size")
        val WORD_WRAP = booleanPreferencesKey("editor_word_wrap")
        val LINE_NUMBERS = booleanPreferencesKey("editor_line_numbers")
        val THEME_MODE = stringPreferencesKey("theme_mode")
        val BIOMETRIC = booleanPreferencesKey("biometric_lock")
        val TOOLS_ENABLED = booleanPreferencesKey("tools_enabled")
        val APPROVE_EDITS = booleanPreferencesKey("approve_edits")
        val APPROVE_COMMANDS = booleanPreferencesKey("approve_commands")
        val COMMAND_ALLOWLIST = stringSetPreferencesKey("command_allowlist")
        val WEB_ENABLED = booleanPreferencesKey("web_enabled")
        val APPROVE_DOWNLOADS = booleanPreferencesKey("approve_downloads")
        val WEB_SEARCH_ENDPOINT = stringPreferencesKey("web_search_endpoint")
        val TERMUX_HINT_DISMISSED = booleanPreferencesKey("termux_hint_dismissed")
    }

    val activeProjectId: Flow<String?> = context.mideDataStore.data.map { it[Keys.ACTIVE_PROJECT] }

    val editorPrefs: Flow<EditorPrefs> = context.mideDataStore.data.map { p ->
        EditorPrefs(
            fontSize = p[Keys.FONT_SIZE] ?: 15,
            tabSize = p[Keys.TAB_SIZE] ?: 2,
            wordWrap = p[Keys.WORD_WRAP] ?: false,
            showLineNumbers = p[Keys.LINE_NUMBERS] ?: true,
            themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME_MODE] ?: "DARK") }
                .getOrDefault(ThemeMode.DARK),
        )
    }

    val securityPrefs: Flow<SecurityPrefs> = context.mideDataStore.data.map { p ->
        SecurityPrefs(
            biometricLock = p[Keys.BIOMETRIC] ?: false,
            toolsEnabled = p[Keys.TOOLS_ENABLED] ?: true,
            requireApprovalForEdits = p[Keys.APPROVE_EDITS] ?: true,
            requireApprovalForCommands = p[Keys.APPROVE_COMMANDS] ?: true,
            commandAllowlist = p[Keys.COMMAND_ALLOWLIST] ?: SecurityPrefs.DEFAULT_ALLOWLIST,
            webEnabled = p[Keys.WEB_ENABLED] ?: false,
            requireApprovalForDownloads = p[Keys.APPROVE_DOWNLOADS] ?: true,
            webSearchEndpoint = p[Keys.WEB_SEARCH_ENDPOINT] ?: "",
        )
    }

    val termuxHintDismissed: Flow<Boolean> = context.mideDataStore.data.map {
        it[Keys.TERMUX_HINT_DISMISSED] ?: false
    }

    suspend fun setActiveProject(id: String?) = context.mideDataStore.edit {
        if (id == null) it.remove(Keys.ACTIVE_PROJECT) else it[Keys.ACTIVE_PROJECT] = id
    }

    suspend fun updateEditor(transform: (EditorPrefs) -> EditorPrefs) {
        context.mideDataStore.edit { p ->
            val current = EditorPrefs(
                fontSize = p[Keys.FONT_SIZE] ?: 15,
                tabSize = p[Keys.TAB_SIZE] ?: 2,
                wordWrap = p[Keys.WORD_WRAP] ?: false,
                showLineNumbers = p[Keys.LINE_NUMBERS] ?: true,
                themeMode = runCatching { ThemeMode.valueOf(p[Keys.THEME_MODE] ?: "DARK") }
                    .getOrDefault(ThemeMode.DARK),
            )
            val next = transform(current)
            p[Keys.FONT_SIZE] = next.fontSize
            p[Keys.TAB_SIZE] = next.tabSize
            p[Keys.WORD_WRAP] = next.wordWrap
            p[Keys.LINE_NUMBERS] = next.showLineNumbers
            p[Keys.THEME_MODE] = next.themeMode.name
        }
    }

    suspend fun updateSecurity(transform: (SecurityPrefs) -> SecurityPrefs) {
        context.mideDataStore.edit { p ->
            val current = SecurityPrefs(
                biometricLock = p[Keys.BIOMETRIC] ?: false,
                toolsEnabled = p[Keys.TOOLS_ENABLED] ?: true,
                requireApprovalForEdits = p[Keys.APPROVE_EDITS] ?: true,
                requireApprovalForCommands = p[Keys.APPROVE_COMMANDS] ?: true,
                commandAllowlist = p[Keys.COMMAND_ALLOWLIST] ?: SecurityPrefs.DEFAULT_ALLOWLIST,
                webEnabled = p[Keys.WEB_ENABLED] ?: false,
                requireApprovalForDownloads = p[Keys.APPROVE_DOWNLOADS] ?: true,
                webSearchEndpoint = p[Keys.WEB_SEARCH_ENDPOINT] ?: "",
            )
            val next = transform(current)
            p[Keys.BIOMETRIC] = next.biometricLock
            p[Keys.TOOLS_ENABLED] = next.toolsEnabled
            p[Keys.APPROVE_EDITS] = next.requireApprovalForEdits
            p[Keys.APPROVE_COMMANDS] = next.requireApprovalForCommands
            p[Keys.COMMAND_ALLOWLIST] = next.commandAllowlist
            p[Keys.WEB_ENABLED] = next.webEnabled
            p[Keys.APPROVE_DOWNLOADS] = next.requireApprovalForDownloads
            p[Keys.WEB_SEARCH_ENDPOINT] = next.webSearchEndpoint
        }
    }

    suspend fun dismissTermuxHint() = context.mideDataStore.edit {
        it[Keys.TERMUX_HINT_DISMISSED] = true
    }
}
