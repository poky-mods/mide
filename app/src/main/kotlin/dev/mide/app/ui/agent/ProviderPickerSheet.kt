package dev.mide.app.ui.agent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mide.app.ai.ProviderConfig
import dev.mide.app.ui.AppState

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProviderPickerSheet(
    providers: List<ProviderConfig>,
    appState: AppState,
    onDismiss: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var selectedId by remember { mutableStateOf(appState.selectedProviderId.value) }
    val selected = providers.firstOrNull { it.id == selectedId } ?: providers.firstOrNull()
    var model by remember { mutableStateOf(appState.selectedModel.value.ifBlank { selected?.defaultModel.orEmpty() }) }

    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = state) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
            Text("Choose AI provider", style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(10.dp))
            providers.forEach { p ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
                        .clickable {
                            selectedId = p.id
                            model = p.defaultModel.ifBlank { p.models.firstOrNull() }.orEmpty()
                        },
                    colors = CardDefaults.cardColors(
                        containerColor = if (p.id == selectedId) MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant,
                    ),
                ) {
                    Row(Modifier.fillMaxWidth().padding(12.dp)) {
                        Column(Modifier.weight(1f)) {
                            Text(p.name, style = MaterialTheme.typography.bodyMedium)
                            Text(
                                "${p.protocol.name} · ${p.baseUrl}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            if (selected != null) {
                Spacer(Modifier.height(12.dp))
                Text("Model", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(6.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    selected.models.forEach { m ->
                        FilterChip(
                            selected = m == model,
                            onClick = { model = m },
                            label = { Text(m, maxLines = 1) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                TextField(
                    value = model,
                    onValueChange = { model = it },
                    label = { Text("Model ID (custom allowed)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { onDismiss(); onOpenSettings() }, modifier = Modifier.weight(1f).height(48.dp)) {
                    Text("Manage providers")
                }
                Button(
                    onClick = {
                        if (selected != null && model.isNotBlank()) {
                            appState.selectProvider(selected.id, model.trim())
                        }
                        onDismiss()
                    },
                    modifier = Modifier.weight(1f).height(48.dp),
                ) { Text("Use") }
            }
            Spacer(Modifier.height(20.dp))
        }
    }
}
