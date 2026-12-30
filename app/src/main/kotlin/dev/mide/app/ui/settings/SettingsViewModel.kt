package dev.mide.app.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mide.app.ai.ProviderConfig
import dev.mide.app.ai.ProviderRepository
import dev.mide.app.data.auth.GitHubAuthManager
import dev.mide.app.data.settings.AppPreferences
import dev.mide.app.data.settings.EditorPrefs
import dev.mide.app.data.settings.SecurityPrefs
import dev.mide.app.data.termux.TermuxBridge
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val providers: ProviderRepository,
    private val prefs: AppPreferences,
    val termux: TermuxBridge,
    val auth: GitHubAuthManager,
) : ViewModel() {
    val providerConfigs = providers.providers.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val editorPrefs = prefs.editorPrefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), EditorPrefs())
    val securityPrefs = prefs.securityPrefs.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SecurityPrefs())
    val account = auth.account

    var notice by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var testingId by mutableStateOf<String?>(null); private set

    fun hasKey(config: ProviderConfig): Boolean = providers.hasKey(config)

    fun clearMessages() { notice = null; error = null }

    fun saveProvider(config: ProviderConfig, apiKey: String) = viewModelScope.launch {
        providers.save(config, apiKey)
        notice = "Saved ${config.name}"
    }

    fun deleteProvider(config: ProviderConfig) = viewModelScope.launch {
        providers.delete(config)
        notice = "Removed ${config.name}"
    }

    fun testProvider(config: ProviderConfig) = viewModelScope.launch {
        testingId = config.id
        error = null
        notice = null
        providers.test(config)
            .onSuccess { notice = "${config.name}: $it" }
            .onFailure { error = "${config.name}: ${it.message}" }
        testingId = null
    }

    fun updateEditor(transform: (EditorPrefs) -> EditorPrefs) = viewModelScope.launch {
        prefs.updateEditor(transform)
    }

    fun updateSecurity(transform: (SecurityPrefs) -> SecurityPrefs) = viewModelScope.launch {
        prefs.updateSecurity(transform)
    }
}
