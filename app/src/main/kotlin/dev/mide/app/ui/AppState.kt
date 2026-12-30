package dev.mide.app.ui

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Cross-screen coordination for a single-Activity Compose app. */
@Singleton
class AppState @Inject constructor() {
    private val _openFileRequest = MutableStateFlow<String?>(null)
    val openFileRequest: StateFlow<String?> = _openFileRequest

    private val _terminalOpen = MutableStateFlow(false)
    val terminalOpen: StateFlow<Boolean> = _terminalOpen

    private val _terminalCommand = MutableStateFlow<String?>(null)
    val terminalCommand: StateFlow<String?> = _terminalCommand

    private val _attachedPaths = MutableStateFlow<List<String>>(emptyList())
    val attachedPaths: StateFlow<List<String>> = _attachedPaths

    private val _selectedProviderId = MutableStateFlow<String>("openai")
    val selectedProviderId: StateFlow<String> = _selectedProviderId

    private val _selectedModel = MutableStateFlow<String>("")
    val selectedModel: StateFlow<String> = _selectedModel

    fun openFile(path: String) { _openFileRequest.value = path }
    fun consumeOpenFile() { _openFileRequest.value = null }

    fun openTerminal(command: String? = null) {
        _terminalCommand.value = command
        _terminalOpen.value = true
    }
    fun closeTerminal() {
        _terminalOpen.value = false
        _terminalCommand.value = null
    }

    fun toggleAttachment(path: String) {
        _attachedPaths.value = if (path in _attachedPaths.value) {
            _attachedPaths.value - path
        } else {
            _attachedPaths.value + path
        }
    }
    fun clearAttachments() { _attachedPaths.value = emptyList() }

    fun selectProvider(id: String, model: String) {
        _selectedProviderId.value = id
        _selectedModel.value = model
    }
}
