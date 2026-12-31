package dev.mide.app.ui.terminal

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.mide.app.ui.AppState
import dev.mide.app.ui.components.SectionCard

private val QUICK = listOf("git status --short", "git diff", "git log --oneline -5", "ls -la", "npm test")

@Composable
fun TerminalScreen(
    onClose: () -> Unit,
    appState: AppState,
    vm: TerminalViewModel = hiltViewModel(),
) {
    val project by vm.activeProject.collectAsState(null)
    val pendingCommand by appState.terminalCommand.collectAsState(null)
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    LaunchedEffect(pendingCommand) {
        val cmd = pendingCommand
        if (!cmd.isNullOrBlank()) {
            input = cmd
            vm.run(cmd)
            appState.closeTerminal()
        }
    }
    LaunchedEffect(vm.lines.size) {
        if (vm.lines.isNotEmpty()) runCatching { listState.animateScrollToItem(vm.lines.size - 1) }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Termux / Shell", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.probe() }) { Text("Test connection") }
            TextButton(onClick = onClose) { Text("Close") }
        }
        Spacer(Modifier.height(6.dp))
        SectionCard("Termux status") {
            val s = vm.status
            Text(
                when {
                    s.ready -> "Ready · Termux ${s.version ?: ""}"
                    !s.installed -> "Termux not installed"
                    !s.permissionGranted -> "RUN_COMMAND permission not granted"
                    else -> "Setup incomplete"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = if (s.ready) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
            )
            if (s.setupIssues.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                s.setupIssues.forEach { issue ->
                    Text("• $issue", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(3.dp))
                }
            }
        }

        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
            QUICK.forEach { cmd ->
                TextButton(onClick = { vm.run(cmd) }, modifier = Modifier.padding(end = 2.dp)) { Text(cmd) }
            }
        }
        HorizontalDivider()

        Column(
            Modifier.fillMaxWidth().height(320.dp)
                .background(Color(0xFF080C11))
                .padding(8.dp),
        ) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxWidth()) {
                items(vm.lines) { line ->
                    Text(
                        line.text,
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.labelSmall,
                        color = when (line.kind) {
                            TermLineKind.CMD -> Color(0xFF58A6FF)
                            TermLineKind.ERR -> Color(0xFFF85149)
                            TermLineKind.SYS -> Color(0xFF8B98A9)
                            TermLineKind.OUT -> Color(0xFFC9D1D9)
                        },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(6.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("$", fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.tertiary)
            Spacer(Modifier.width(8.dp))
            TextField(
                value = input,
                onValueChange = { input = it },
                placeholder = { Text("git status") },
                singleLine = true,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(6.dp))
            Button(onClick = { val cmd = input; input = ""; vm.run(cmd) }, enabled = !vm.busy) {
                Text("Run")
            }
        }
        Row {
            TextButton(onClick = { vm.clear() }) { Text("Clear output") }
        }
        Spacer(Modifier.height(24.dp))
    }
}
