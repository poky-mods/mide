package dev.mide.app.ui.agent

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.mide.app.ai.Protocol
import dev.mide.app.data.db.ChatMessageEntity
import dev.mide.app.ui.AppState
import dev.mide.app.ui.code.fileIconRes
import dev.mide.app.ui.components.ErrorBanner
import dev.mide.app.ui.components.MonoText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AgentScreen(
    appState: AppState,
    onOpenCode: () -> Unit,
    onOpenSettings: () -> Unit = {},
    vm: AgentViewModel = hiltViewModel(),
) {
    val providers by vm.providerConfigs.collectAsState(emptyList())
    val project by vm.activeProject.collectAsState(null)
    val attachments by appState.attachedPaths.collectAsState(emptyList())
    val selectedProviderId by appState.selectedProviderId.collectAsState("")
    val selectedModel by appState.selectedModel.collectAsState("")
    val activeConfig = providers.firstOrNull { it.id == selectedProviderId } ?: providers.firstOrNull()

    var input by remember { mutableStateOf("") }
    var showProviderSheet by remember { mutableStateOf(false) }
    var showHistorySheet by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    LaunchedEffect(vm.messages.size, vm.partialText.length) {
        if (vm.messages.isNotEmpty() || vm.partialText.isNotEmpty()) {
            runCatching { listState.animateScrollToItem(vm.messages.size) }
        }
    }

    Column(Modifier.fillMaxSize()) {
        // Provider + model selector lives in the Agent top bar, not buried in settings.
        Row(
            Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceVariant)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FilledTonalButton(onClick = { showProviderSheet = true }, modifier = Modifier.height(40.dp)) {
                Text(
                    "${activeConfig?.name ?: "Provider"} · " +
                        selectedModel.ifBlank { activeConfig?.defaultModel ?: "select model" },
                    maxLines = 1,
                )
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { showHistorySheet = true }) {
                Icon(Icons.Filled.History, contentDescription = "Conversations")
            }
            IconButton(onClick = { vm.newConversation() }) {
                Icon(Icons.Filled.Add, contentDescription = "New chat")
            }
        }

        vm.error?.let { ErrorBanner(it, vm::clearError) }
        vm.statusMessage?.let { Text(it, style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 12.dp)) }

        if (project == null) {
            Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Select a project on the Projects tab to start coding with AI.")
            }
        } else {
            if (attachments.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp)) {
                    attachments.forEach { path ->
                        AssistChip(
                            onClick = { appState.toggleAttachment(path) },
                            leadingIcon = {
                                Icon(
                                    painter = painterResource(fileIconRes(path)),
                                    contentDescription = null,
                                    tint = Color.Unspecified,
                                    modifier = Modifier.size(16.dp),
                                )
                            },
                            label = { Text(path.substringAfterLast('/'), maxLines = 1) },
                            modifier = Modifier.padding(end = 6.dp),
                        )
                    }
                }
            }

            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(vm.messages, key = { it.id }) { msg -> ChatBubble(msg, onOpenCode) }
                if (vm.partialText.isNotEmpty()) {
                    item {
                        ChatCard(Modifier.fillMaxWidth()) {
                            MarkdownLite(vm.partialText + " ▍")
                        }
                    }
                }
                if (vm.running && vm.partialText.isEmpty()) {
                    item { Text("Thinking…", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(8.dp)) }
                }
                item { Spacer(Modifier.height(12.dp)) }
            }

            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.Bottom,
            ) {
                TextField(
                    value = input,
                    onValueChange = { input = it },
                    placeholder = { Text("Ask AI to edit, create, debug…") },
                    modifier = Modifier.weight(1f),
                    maxLines = 4,
                )
                Spacer(Modifier.width(6.dp))
                if (vm.running) {
                    IconButton(onClick = { vm.stop() }, modifier = Modifier.height(56.dp).width(48.dp)) {
                        Icon(Icons.Filled.Stop, contentDescription = "Stop")
                    }
                } else {
                    IconButton(
                        onClick = { val text = input; input = ""; vm.send(text) },
                        modifier = Modifier.height(56.dp).width(48.dp),
                    ) { Icon(Icons.Filled.Send, contentDescription = "Send") }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, bottom = 6.dp)) {
                FilledTonalButton(onClick = { vm.createCheckpoint() }, modifier = Modifier.height(36.dp)) {
                    Text("Checkpoint")
                }
                Spacer(Modifier.width(6.dp))
                OutlinedButton(onClick = { vm.restoreCheckpoint() }, modifier = Modifier.height(36.dp)) {
                    Text("Undo checkpoint")
                }
            }
        }
    }

    vm.pendingApproval?.let { preview ->
        ToolApprovalCard(preview, onApprove = { vm.approve(true) }, onDeny = { vm.approve(false) })
    }

    if (showProviderSheet) {
        ProviderPickerSheet(
            providers = providers,
            appState = appState,
            onDismiss = { showProviderSheet = false },
            onOpenSettings = onOpenSettings,
        )
    }

    if (showHistorySheet) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showHistorySheet = false }, sheetState = state) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("Conversations", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                if (vm.conversations.isEmpty()) Text("No conversations yet.")
                vm.conversations.forEach { c ->
                    TextButton(onClick = { vm.selectConversation(c.id); showHistorySheet = false },
                        modifier = Modifier.fillMaxWidth()) {
                        Text(c.title, modifier = Modifier.weight(1f))
                    }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun ChatBubble(msg: ChatMessageEntity, onOpenCode: () -> Unit) {
    val isUser = msg.role == "user"
    val isTool = msg.role == "tool"
    ChatCard(modifier = Modifier.fillMaxWidth(), isUser = isUser) {
        if (isTool) {
            val approved = msg.toolApproved
            val color = when (approved) {
                false -> MaterialTheme.colorScheme.error
                true -> MaterialTheme.colorScheme.tertiary
                null -> MaterialTheme.colorScheme.secondary
            }
            Text(
                "${msg.toolName ?: "tool result"}${if (approved == false) " · DENIED" else ""}",
                style = MaterialTheme.typography.labelMedium,
                color = color,
            )
            Spacer(Modifier.height(4.dp))
            MonoText(msg.content, maxLines = 12)
            if (msg.toolArgs != null) {
                Spacer(Modifier.height(2.dp))
                MonoText("args: ${msg.toolArgs}", maxLines = 3)
            }
        } else {
            MarkdownLite(msg.content)
        }
    }
}

@Composable
private fun ChatCard(
    modifier: Modifier = Modifier,
    isUser: Boolean = false,
    content: @Composable () -> Unit,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(
            containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surface,
        ),
    ) {
        Column(Modifier.fillMaxWidth().padding(10.dp)) { content() }
    }
}

/** Minimal markdown with fenced code blocks and inline `code`, no heavy dependency. */
@Composable
private fun MarkdownLite(text: String) {
    val clipboard = LocalClipboardManager.current
    val parts = text.split(Regex("```"))
    parts.forEachIndexed { index, part ->
        if (index % 2 == 1) {
            val block = part.removePrefix("kotlin\n").removePrefix("java\n").removePrefix("json\n")
                .removePrefix("xml\n").removePrefix("python\n").removePrefix("javascript\n")
                .removePrefix("bash\n").removePrefix("js\n").removePrefix("ts\n")
            Card(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            ) {
                Column {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp)) {
                        Text("Code", style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
                        androidx.compose.material3.TextButton(onClick = {
                            clipboard.setText(AnnotatedString(block.trimEnd()))
                        }) { Text("Copy") }
                    }
                    Text(
                        block.trimEnd(),
                        modifier = Modifier.fillMaxWidth()
                            .heightIn(max = 320.dp)
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(8.dp),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        } else if (part.isNotBlank()) {
            Text(part.trim(), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

