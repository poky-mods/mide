package dev.mide.app.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import dev.mide.app.ai.Protocol
import dev.mide.app.ai.ProviderConfig

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderEditorSheet(
    initial: ProviderConfig?,
    onSave: (ProviderConfig, String) -> Unit,
    onDelete: (ProviderConfig) -> Unit,
    onDismiss: () -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var name by remember { mutableStateOf(initial?.name ?: "Custom endpoint") }
    var protocol by remember { mutableStateOf(initial?.protocol ?: Protocol.OPENAI_CHAT) }
    var protocolExpanded by remember { mutableStateOf(false) }
    var baseUrl by remember { mutableStateOf(initial?.baseUrl ?: "https://api.example.com/v1") }
    var authHeader by remember { mutableStateOf(initial?.authHeader ?: "Authorization") }
    var authScheme by remember { mutableStateOf(initial?.authScheme ?: "Bearer") }
    var apiKey by remember { mutableStateOf("") }
    var models by remember { mutableStateOf(initial?.models?.joinToString(", ") ?: "") }
    var defaultModel by remember { mutableStateOf(initial?.defaultModel ?: "") }
    var headersText by remember { mutableStateOf(initial?.extraHeaders?.entries?.joinToString("\n") { "${it.key}=${it.value}" } ?: "") }
    var supportsVision by remember { mutableStateOf(initial?.supportsVision ?: false) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
            Text(if (initial == null) "Add AI provider" else "Edit ${initial.name}",
                style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(10.dp))

            TextField(value = name, onValueChange = { name = it }, label = { Text("Display name") },
                modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))

            ExposedDropdownMenuBox(expanded = protocolExpanded, onExpandedChange = { protocolExpanded = it }) {
                TextField(
                    value = protocol.name,
                    onValueChange = {},
                    readOnly = true,
                    label = { Text("API protocol") },
                    trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(protocolExpanded) },
                    modifier = Modifier.fillMaxWidth().menuAnchor(),
                )
                ExposedDropdownMenu(expanded = protocolExpanded, onDismissRequest = { protocolExpanded = false }) {
                    Protocol.entries.forEach { p ->
                        DropdownMenuItem(text = { Text(p.name) }, onClick = {
                            protocol = p
                            protocolExpanded = false
                        })
                    }
                }
            }
            Spacer(Modifier.height(8.dp))

            TextField(value = baseUrl, onValueChange = { baseUrl = it },
                label = { Text("Base URL (OpenAI-compatible or Anthropic)") },
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextField(value = authHeader, onValueChange = { authHeader = it },
                    label = { Text("Auth header") }, modifier = Modifier.weight(1f), singleLine = true)
                TextField(value = authScheme, onValueChange = { authScheme = it },
                    label = { Text("Scheme") }, modifier = Modifier.weight(1f), singleLine = true)
            }
            Spacer(Modifier.height(8.dp))
            TextField(value = apiKey, onValueChange = { apiKey = it },
                label = { Text(if (initial == null) "API key (stored in Android Keystore)" else "New API key (leave blank to keep)") },
                visualTransformation = PasswordVisualTransformation(),
                modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(8.dp))
            TextField(value = models, onValueChange = { models = it },
                label = { Text("Models (comma separated)") }, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            TextField(value = defaultModel, onValueChange = { defaultModel = it },
                label = { Text("Default model") }, modifier = Modifier.fillMaxWidth(), singleLine = true)
            Spacer(Modifier.height(8.dp))
            TextField(value = headersText, onValueChange = { headersText = it },
                label = { Text("Extra headers (KEY=VALUE per line)") }, modifier = Modifier.fillMaxWidth(),
                minLines = 2)
            Spacer(Modifier.height(6.dp))
            Row(
                Modifier.fillMaxWidth().height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Supports vision / images", style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f))
                Switch(checked = supportsVision, onCheckedChange = { supportsVision = it })
            }

            Spacer(Modifier.height(14.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (initial != null) {
                    OutlinedButton(onClick = { onDelete(initial); onDismiss() },
                        modifier = Modifier.height(48.dp)) { Text("Delete") }
                }
                Button(
                    onClick = {
                        val extra = headersText.lineSequence()
                            .map { it.trim() }
                            .filter { '=' in it }
                            .associate { val k = it.substringBefore('=').trim(); k to it.substringAfter('=').trim() }
                        val modelList = models.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                        val config = ProviderConfig(
                            id = initial?.id ?: "custom_${System.currentTimeMillis().toString(36)}",
                            name = name.trim().ifBlank { "Custom" },
                            protocol = protocol,
                            baseUrl = baseUrl.trim().trimEnd('/'),
                            authHeader = authHeader.trim().ifBlank { "Authorization" },
                            authScheme = authScheme.trim(),
                            extraHeaders = extra,
                            models = modelList,
                            defaultModel = defaultModel.trim().ifBlank { modelList.firstOrNull() }.orEmpty(),
                            isPreset = initial?.isPreset ?: false,
                            supportsVision = supportsVision,
                        )
                        onSave(config, apiKey.trim())
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text("Save provider") }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}
