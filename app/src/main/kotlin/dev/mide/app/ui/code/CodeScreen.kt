package dev.mide.app.ui.code

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.mide.app.data.fs.FileEntry
import dev.mide.app.data.git.DiffLineKind
import dev.mide.app.ui.AppState
import dev.mide.app.ui.components.ConfirmSheet
import dev.mide.app.ui.components.EmptyState
import dev.mide.app.ui.components.ErrorBanner
import dev.mide.app.ui.components.MonoText

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CodeScreen(
    appState: AppState,
    onOpenAgent: () -> Unit,
    vm: CodeViewModel = hiltViewModel(),
) {
    val project by vm.activeProject.collectAsState(null)
    val prefs by vm.editorPrefs.collectAsState()
    val openRequest by appState.openFileRequest.collectAsState(null)
    var treeSheet by remember { mutableStateOf(false) }
    var diffSheet by remember { mutableStateOf(false) }
    var newItemSheet by remember { mutableStateOf<String?>(null) } // file | dir
    var newItemName by remember { mutableStateOf("") }
    var moreEntry by remember { mutableStateOf<FileEntry?>(null) }
    var deleteTarget by remember { mutableStateOf<FileEntry?>(null) }
    var renameTarget by remember { mutableStateOf<FileEntry?>(null) }
    var renameValue by remember { mutableStateOf("") }
    val wide = LocalConfiguration.current.screenWidthDp >= 760

    LaunchedEffect(openRequest) {
        if (openRequest != null) {
            vm.openFile(openRequest!!)
            appState.consumeOpenFile()
        }
    }

    if (project == null) {
        EmptyState(
            icon = "📂",
            title = "No project selected",
            body = "Go to Projects and open a device folder or clone a GitHub repository.",
        )
        return
    }

    val tree: @Composable (Modifier) -> Unit = { mod ->
        FileTree(
            currentDir = vm.currentDir,
            entries = vm.entries,
            activePath = vm.activePath,
            onNavigate = { vm.refreshDir(it) },
            onOpenFile = { vm.openFile(it); if (!wide) treeSheet = false },
            onMore = { moreEntry = it },
            modifier = mod,
        )
    }

    Column(Modifier.fillMaxSize()) {
        vm.error?.let { ErrorBanner(it, vm::clearError) }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (!wide) {
                IconButton(onClick = { treeSheet = true }) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = "Files")
                }
            }
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()).height(48.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                vm.tabs.forEach { path ->
                    val selected = path == vm.activePath
                    Surface(
                        onClick = { vm.openFile(path) },
                        color = if (selected) MaterialTheme.colorScheme.surfaceVariant
                        else MaterialTheme.colorScheme.background,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 8.dp)) {
                            Icon(
                                painter = painterResource(fileIconRes(path)),
                                contentDescription = null,
                                tint = Color.Unspecified,
                                modifier = Modifier.width(18.dp).height(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                path.substringAfterLast('/'),
                                style = MaterialTheme.typography.bodySmall,
                                color = if (selected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                            )
                            IconButton(onClick = { vm.closeTab(path) }, modifier = Modifier.width(34.dp).height(34.dp)) {
                                Icon(Icons.Filled.Close, contentDescription = "Close tab")
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider()

        Row(Modifier.weight(1f).fillMaxWidth()) {
            if (wide) {
                Box(Modifier.width(270.dp)) { tree(Modifier.fillMaxSize()) }
                VerticalDivider()
            }
            Column(Modifier.weight(1f).fillMaxSize()) {
                if (vm.activePath == null) {
                    EmptyState(
                        icon = "✏️",
                        title = "Open a file",
                        body = "Choose a file from the explorer to start editing with syntax highlighting.",
                    )
                } else {
                    SoraEditorView(
                        fileName = vm.activePath!!.substringAfterLast('/'),
                        text = vm.content,
                        prefs = prefs,
                        onTextChange = vm::onContentChanged,
                        findSignal = vm.findSignal,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().height(52.dp).padding(horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    IconButton(onClick = { vm.triggerFind() }) {
                        Icon(Icons.Filled.Search, contentDescription = "Find")
                    }
                    IconButton(onClick = { vm.saveCurrent() }) {
                        Icon(Icons.Filled.Save, contentDescription = "Save")
                    }
                    TextButton(onClick = { newItemSheet = "file"; newItemName = "" }) { Text("+ File") }
                    if (vm.activeDiff != null) {
                        TextButton(onClick = { diffSheet = true }) { Text("Diff") }
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = {
                        if (vm.activePath != null) appState.toggleAttachment(vm.activePath!!)
                        onOpenAgent()
                    }) { Text("Ask AI") }
                    IconButton(onClick = { appState.openTerminal() }) {
                        Icon(Icons.Filled.Terminal, contentDescription = "Terminal")
                    }
                }
            }
        }
    }

    if (treeSheet) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { treeSheet = false }, sheetState = state) {
            Column(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    TextButton(onClick = { newItemSheet = "file"; newItemName = "" }) { Text("+ File") }
                    TextButton(onClick = { newItemSheet = "dir"; newItemName = "" }) { Text("+ Folder") }
                }
                tree(Modifier.fillMaxWidth().height(420.dp))
            }
        }
    }

    newItemSheet?.let { kind ->
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { newItemSheet = null }, sheetState = state) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("New ${if (kind == "file") "file" else "folder"} in ${vm.currentDir.ifBlank { "root" }}",
                    style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                TextField(
                    value = newItemName,
                    onValueChange = { newItemName = it },
                    label = { Text("Name") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = {
                        val name = newItemName.trim()
                        if (name.isNotEmpty()) {
                            if (kind == "file") vm.createFile(name) else vm.createDirectory(name)
                            newItemSheet = null
                            treeSheet = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(48.dp),
                ) { Text("Create") }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    moreEntry?.let { entry ->
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { moreEntry = null }, sheetState = state) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text(entry.name, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = {
                    appState.toggleAttachment(entry.relPath)
                    moreEntry = null
                }) { Text("Attach to AI chat") }
                if (!entry.isDirectory) {
                    TextButton(onClick = {
                        renameTarget = entry
                        renameValue = entry.name
                        moreEntry = null
                    }) { Text("Rename") }
                }
                TextButton(onClick = {
                    deleteTarget = entry
                    moreEntry = null
                }) { Text("Delete") }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    renameTarget?.let { entry ->
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { renameTarget = null }, sheetState = state) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("Rename ${entry.name}", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(10.dp))
                TextField(value = renameValue, onValueChange = { renameValue = it }, singleLine = true,
                    modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Button(onClick = {
                    val next = if (vm.currentDir.isBlank()) renameValue else "${vm.currentDir}/$renameValue"
                    vm.renamePath(entry.relPath, next)
                    renameTarget = null
                }, modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Rename") }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    deleteTarget?.let { entry ->
        ConfirmSheet(
            title = "Delete ${entry.name}?",
            body = "This removes ${entry.relPath} from the project folder. You can undo with git if this is a repository.",
            confirmLabel = "Delete",
            destructive = true,
            onConfirm = { vm.deletePath(entry.relPath) },
            onDismiss = { deleteTarget = null },
        )
    }

    if (diffSheet) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { diffSheet = false }, sheetState = state) {
            val diff = vm.activeDiff
            Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text("Diff: ${diff?.path}", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(8.dp))
                if (diff == null) {
                    Text("No unstaged diff for this file.")
                } else {
                    LazyColumn(Modifier.height(420.dp)) {
                        items(diff.lines) { line ->
                            val bg = when (line.kind) {
                                DiffLineKind.ADD -> Color(0x223FB950)
                                DiffLineKind.DEL -> Color(0x22F85149)
                                DiffLineKind.HUNK -> Color(0x2258A6FF)
                                else -> Color.Transparent
                            }
                            MonoText(line.text, modifier = Modifier.fillMaxWidth().background(bg).padding(horizontal = 6.dp))
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun VerticalDivider() {
    Box(Modifier.width(1.dp).fillMaxSize().background(MaterialTheme.colorScheme.outline))
}
