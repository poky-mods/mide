package dev.mide.app.ui.code

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mide.app.data.fs.FileEntry
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.git.FileDiff
import dev.mide.app.data.git.JGitGateway
import dev.mide.app.data.settings.AppPreferences
import dev.mide.app.data.settings.EditorPrefs
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CodeViewModel @Inject constructor(
    private val files: ProjectFileRepository,
    private val git: JGitGateway,
    prefs: AppPreferences,
) : ViewModel() {
    val activeProject = files.activeProject.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val editorPrefs = prefs.editorPrefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), EditorPrefs())

    var currentDir by mutableStateOf(""); private set
    var entries by mutableStateOf<List<FileEntry>>(emptyList()); private set
    var tabs by mutableStateOf<List<String>>(emptyList()); private set
    var activePath by mutableStateOf<String?>(null); private set
    var content by mutableStateOf(""); private set
    var dirty by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var findSignal by mutableStateOf(0); private set
    var activeDiff by mutableStateOf<FileDiff?>(null); private set

    private var saveJob: Job? = null

    init {
        viewModelScope.launch {
            activeProject.collect { project ->
                tabs = emptyList()
                activePath = null
                content = ""
                currentDir = ""
                activeDiff = null
                if (project != null) refreshDir("")
            }
        }
    }

    fun clearError() { error = null }
    fun triggerFind() { findSignal++ }

    fun refreshDir(rel: String = currentDir) = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        currentDir = rel
        runCatching { files.listFiles(project, rel) }
            .onSuccess { entries = it }
            .onFailure { error = it.message }
    }

    fun openFile(path: String) = viewModelScope.launch {
        saveCurrent()
        val project = activeProject.value ?: return@launch
        runCatching { files.readText(project, path) }
            .onSuccess {
                if (path !in tabs) tabs = tabs + path
                activePath = path
                content = it
                dirty = false
                loadDiff(path)
            }
            .onFailure { error = it.message }
    }

    fun onContentChanged(value: String) {
        if (value == content) return
        content = value
        dirty = true
        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            delay(900)
            saveCurrent()
        }
    }

    fun saveCurrent() {
        saveJob?.cancel()
        val project = activeProject.value ?: return
        val path = activePath ?: return
        if (!dirty) return
        viewModelScope.launch {
            runCatching { files.writeText(project, path, content) }
                .onSuccess {
                    dirty = false
                    refreshDir(currentDir)
                    loadDiff(path)
                }
                .onFailure { error = it.message }
        }
    }

    fun closeTab(path: String) {
        if (dirty && path == activePath) saveCurrent()
        tabs = tabs.filterNot { it == path }
        if (activePath == path) {
            activePath = tabs.lastOrNull()
            if (activePath != null) openFile(activePath!!) else content = ""
        }
    }

    fun createFile(name: String) = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        val rel = if (currentDir.isBlank()) name else "$currentDir/$name"
        runCatching { files.createFile(project, rel) }
            .onSuccess { refreshDir(); openFile(rel) }
            .onFailure { error = it.message }
    }

    fun createDirectory(name: String) = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        val rel = if (currentDir.isBlank()) name else "$currentDir/$name"
        runCatching { files.createDirectory(project, rel) }
            .onSuccess { refreshDir() }
            .onFailure { error = it.message }
    }

    fun renamePath(from: String, to: String) = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        runCatching { files.rename(project, from, to) }
            .onSuccess {
                val idx = tabs.indexOf(from)
                if (idx >= 0) {
                    tabs = tabs.toMutableList().also { it[idx] = to }
                    if (activePath == from) activePath = to
                }
                refreshDir()
            }
            .onFailure { error = it.message }
    }

    fun deletePath(path: String) = viewModelScope.launch {
        val project = activeProject.value ?: return@launch
        runCatching { files.delete(project, path) }
            .onSuccess {
                closeTab(path)
                refreshDir()
            }
            .onFailure { error = it.message }
    }

    private suspend fun loadDiff(path: String) {
        val project = activeProject.value ?: return
        if (!git.isRepository(project)) { activeDiff = null; return }
        activeDiff = runCatching { git.diffs(project, staged = false).firstOrNull { it.path == path } }
            .getOrNull()
    }
}
