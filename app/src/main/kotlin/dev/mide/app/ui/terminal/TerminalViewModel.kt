package dev.mide.app.ui.terminal

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.settings.AppPreferences
import dev.mide.app.data.settings.SecurityPrefs
import dev.mide.app.data.termux.CommandResult
import dev.mide.app.data.termux.TermuxBridge
import dev.mide.app.data.termux.TermuxStatus
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

enum class TermLineKind { CMD, OUT, ERR, SYS }
data class TermLine(val kind: TermLineKind, val text: String)

@HiltViewModel
class TerminalViewModel @Inject constructor(
    private val termux: TermuxBridge,
    private val files: ProjectFileRepository,
    prefs: AppPreferences,
) : ViewModel() {
    val activeProject = files.activeProject.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val security = prefs.securityPrefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SecurityPrefs())

    var lines by mutableStateOf<List<TermLine>>(emptyList()); private set
    var status by mutableStateOf(TermuxStatus()); private set
    var busy by mutableStateOf(false); private set

    init {
        viewModelScope.launch { activeProject.collect { p -> status = termux.status(p) } }
    }

    fun clear() { lines = emptyList() }

    fun probe() = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        busy = true
        val result = termux.probe(project)
        status = termux.status(project, probeOk = result.exitCode == 0 && result.combined.contains("mide-termux-ok"))
        append(TermLine(TermLineKind.SYS, if (status.externalAppsProbeOk == true) {
            "Termux connection OK"
        } else {
            "Probe failed: ${result.combined.ifBlank { "no response" }}"
        }))
        busy = false
    }

    fun run(command: String) = viewModelScope.launch {
        val project = activeProject.value
        if (project == null) { append(TermLine(TermLineKind.ERR, "Select a project first.")); return@launch }
        val trimmed = command.trim()
        if (trimmed.isEmpty()) return@launch
        append(TermLine(TermLineKind.CMD, "$ $trimmed"))
        val allow = security.value.commandAllowlist
        if (!termux.isCommandAllowed(trimmed, allow)) {
            append(TermLine(TermLineKind.ERR,
                "Blocked by command allowlist. Allowed: ${allow.joinToString(", ")}"))
            return@launch
        }
        busy = true
        val result = termux.execute(project, trimmed)
        handleResult(project, result)
        busy = false
    }

    private suspend fun handleResult(
        project: dev.mide.app.data.db.ProjectEntity,
        result: CommandResult,
    ) {
        if (result.combined.isNotBlank()) {
            append(TermLine(if (result.exitCode == 0) TermLineKind.OUT else TermLineKind.ERR, result.combined))
        }
        if (result.truncated) {
            val saved = runCatching { files.writeToolOutput(project, "last_output.txt", result.combined) }.getOrNull()
            append(TermLine(TermLineKind.SYS,
                "Output truncated by Termux (100 KB limit).${saved?.let { " Full output: $it" } ?: ""}"))
        }
        append(TermLine(TermLineKind.SYS, "[exit ${result.exitCode}]"))
        status = termux.status(project, probeOk = status.externalAppsProbeOk)
    }

    private fun append(line: TermLine) {
        lines = (lines + line).takeLast(400)
    }
}
