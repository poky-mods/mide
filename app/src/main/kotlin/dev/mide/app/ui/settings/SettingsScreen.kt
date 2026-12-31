package dev.mide.app.ui.settings

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.mide.app.ai.ProviderConfig
import dev.mide.app.data.settings.ThemeMode
import dev.mide.app.ui.components.ErrorBanner
import dev.mide.app.ui.components.InlineProgress
import dev.mide.app.ui.components.MonoText
import dev.mide.app.ui.components.SectionCard
import kotlinx.coroutines.flow.SharedFlow

@Composable
fun SettingsScreen(
    vm: SettingsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val providers by vm.providerConfigs.collectAsState(emptyList())
    val editor by vm.editorPrefs.collectAsState()
    val security by vm.securityPrefs.collectAsState()
    val account by vm.account.collectAsState(null)
    var editing by remember { mutableStateOf<ProviderConfig?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var allowlistText by remember { mutableStateOf(security.commandAllowlist.joinToString(", ")) }
    var searchEndpointText by remember { mutableStateOf(security.webSearchEndpoint) }
    var keyStatus by remember { mutableStateOf<Map<String, Boolean>>(emptyMap()) }

    LaunchedEffect(providers) {
        keyStatus = providers.associate { it.id to vm.hasKey(it) }
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
        vm.error?.let { ErrorBanner(it, vm::clearMessages) }
        vm.notice?.let { Text("✓ $it", color = MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp)) }
        vm.testingId?.let { InlineProgress("Testing $it…") }

        SectionCard("AI providers", actions = {
            TextButton(onClick = { editing = null; showEditor = true }) { Text("+ Custom") }
        }) {
            Text("Configure OpenAI, Anthropic, OpenRouter, Ollama, LM Studio or any custom endpoint. " +
                "API keys are encrypted in Android Keystore.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.height(8.dp))
            providers.forEach { p ->
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(p.name, style = MaterialTheme.typography.bodyMedium)
                        MonoText(
                            "${p.protocol.name} · ${p.baseUrl} · " +
                                if (keyStatus[p.id] == true) "key set" else "no key",
                            maxLines = 1,
                        )
                    }
                    TextButton(onClick = { vm.testProvider(p) }) { Text("Test") }
                    TextButton(onClick = { editing = p; showEditor = true }) { Text("Edit") }
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        SectionCard("GitHub account") {
            Text(account?.let { "Signed in as ${it.login}" } ?: "Not signed in",
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { context.startActivity(vm.auth.createAuthorizationIntent()) }) {
                    Text("OAuth sign in")
                }
                if (account != null) OutlinedButton(onClick = { vm.auth.signOut() }) { Text("Sign out") }
            }
            Text("Device code and PAT sign-in are on the Git tab.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }

        Spacer(Modifier.height(10.dp))
        SectionCard("Termux binding") {
            val s = vm.termux.status(null)
            Text(if (s.ready) "Connected · Termux ${s.version ?: ""}" else "Not ready",
                color = if (s.ready) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium)
            s.setupIssues.forEach { Text("• $it", style = MaterialTheme.typography.bodySmall) }
        }

        Spacer(Modifier.height(10.dp))
        SectionCard("Editor") {
            Text("Font size: ${editor.fontSize} sp", style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(12, 14, 16, 18, 20).forEach { size ->
                    FilterChip(selected = editor.fontSize == size, onClick = {
                        vm.updateEditor { it.copy(fontSize = size) }
                    }, label = { Text("$size") })
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(2, 4).forEach { tab ->
                    FilterChip(selected = editor.tabSize == tab, onClick = {
                        vm.updateEditor { it.copy(tabSize = tab) }
                    }, label = { Text("Indent $tab") })
                }
            }
            ToggleRow("Word wrap", editor.wordWrap) { vm.updateEditor { p -> p.copy(wordWrap = it) } }
            ToggleRow("Line numbers", editor.showLineNumbers) {
                vm.updateEditor { p -> p.copy(showLineNumbers = it) }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ThemeMode.entries.forEach { mode ->
                    FilterChip(selected = editor.themeMode == mode, onClick = {
                        vm.updateEditor { it.copy(themeMode = mode) }
                    }, label = { Text(mode.name) })
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        SectionCard("Security & agent tools") {
            ToggleRow("Enable agent tools", security.toolsEnabled) {
                vm.updateSecurity { p -> p.copy(toolsEnabled = it) }
            }
            ToggleRow("Approve file edits", security.requireApprovalForEdits) {
                vm.updateSecurity { p -> p.copy(requireApprovalForEdits = it) }
            }
            ToggleRow("Approve shell commands", security.requireApprovalForCommands) {
                vm.updateSecurity { p -> p.copy(requireApprovalForCommands = it) }
            }
            ToggleRow("Web access (search / fetch / download)", security.webEnabled) {
                vm.updateSecurity { p -> p.copy(webEnabled = it) }
            }
            if (security.webEnabled) {
                ToggleRow("Approve downloads", security.requireApprovalForDownloads) {
                    vm.updateSecurity { p -> p.copy(requireApprovalForDownloads = it) }
                }
                TextField(
                    value = searchEndpointText,
                    onValueChange = { searchEndpointText = it },
                    label = { Text("SearXNG base URL (optional, blank = DuckDuckGo)") },
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true,
                )
                Spacer(Modifier.height(6.dp))
                TextButton(onClick = {
                    vm.updateSecurity { it.copy(webSearchEndpoint = searchEndpointText.trim().trimEnd('/')) }
                }) { Text("Save search endpoint") }
            }
            ToggleRow("Biometric app lock", security.biometricLock) {
                vm.updateSecurity { p -> p.copy(biometricLock = it) }
            }
            Spacer(Modifier.height(8.dp))
            TextField(
                value = allowlistText,
                onValueChange = { allowlistText = it },
                label = { Text("Allowed command executables (comma separated)") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
            Spacer(Modifier.height(6.dp))
            Button(onClick = {
                val set = allowlistText.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
                vm.updateSecurity { it.copy(commandAllowlist = set) }
            }, modifier = Modifier.fillMaxWidth().height(44.dp)) { Text("Save allowlist") }
        }
        Spacer(Modifier.height(40.dp))
    }

    if (showEditor) {
        ProviderEditorSheet(
            initial = editing,
            onSave = { config, key -> vm.saveProvider(config, key) },
            onDelete = { config -> vm.deleteProvider(config) },
            onDismiss = { showEditor = false },
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
