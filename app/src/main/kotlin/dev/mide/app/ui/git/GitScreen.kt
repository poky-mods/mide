package dev.mide.app.ui.git

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.mide.app.data.git.GitChange
import dev.mide.app.ui.components.ErrorBanner
import dev.mide.app.ui.components.InlineProgress
import dev.mide.app.ui.components.MonoText
import dev.mide.app.ui.components.SectionCard
import kotlinx.coroutines.flow.SharedFlow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GitScreen(
    vm: GitViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val project by vm.activeProject.collectAsState(null)
    val account by vm.account.collectAsState(null)
    var commitMessage by remember { mutableStateOf("") }
    var showAuthSheet by remember { mutableStateOf(false) }
    var showBranches by remember { mutableStateOf(false) }
    var showIdentity by remember { mutableStateOf(false) }
    var identityName by remember { mutableStateOf("") }
    var identityEmail by remember { mutableStateOf("") }
    var pat by remember { mutableStateOf("") }
    var expandedPath by remember { mutableStateOf<String?>(null) }

    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp, vertical = 10.dp)) {
        vm.error?.let { ErrorBanner(it, vm::clearMessages) }
        vm.notice?.let { Text("✓ $it", color = MaterialTheme.colorScheme.tertiary,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 6.dp)) }
        vm.busy?.let { InlineProgress(it) }

        // GitHub account card
        SectionCard("GitHub account", actions = {
            if (account != null) OutlinedButton(onClick = { vm.signOut() }) { Text("Sign out") }
        }) {
            if (account != null) {
                Text("Signed in as ${account!!.login}", color = MaterialTheme.colorScheme.tertiary,
                    style = MaterialTheme.typography.bodyMedium)
            } else {
                Text("Sign in to authenticate git pull/push and GitHub cloning.",
                    style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { showAuthSheet = true }, modifier = Modifier.fillMaxWidth().height(46.dp)) {
                    Text("Sign in to GitHub")
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        vm.deviceCode?.let { code ->
            SectionCard("Device authorization") {
                Text("Enter this code at ${code.verificationUri}", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(6.dp))
                Text(code.userCode, fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.headlineMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { vm.pollDeviceFlow() }, modifier = Modifier.fillMaxWidth().height(46.dp)) {
                    Text("I've entered the code")
                }
            }
            Spacer(Modifier.height(10.dp))
        }

        val current = project
        if (current == null) {
            Text("Select a project on the Projects tab to use Git.", style = MaterialTheme.typography.bodyMedium)
            return@Column
        }

        val isRepo = vm.branches.isNotEmpty() || vm.status.branch != "HEAD"
        if (current.realPath == null) {
            SectionCard("Git unavailable for this folder") {
                Text("SAF picked a virtual/removable volume with no direct filesystem path. " +
                    "Open a folder on internal storage to use JGit and Termux.")
            }
            return@Column
        }

        if (!isRepo) {
            SectionCard("Not a Git repository") {
                Text("${current.name} has no .git directory.", style = MaterialTheme.typography.bodySmall)
                Spacer(Modifier.height(8.dp))
                Button(onClick = { vm.initRepo() }, modifier = Modifier.fillMaxWidth().height(46.dp)) {
                    Text("Initialize Git repository")
                }
            }
            return@Column
        }

        SectionCard("Branch & sync", actions = {
            AssistChip(onClick = { showBranches = true }, label = { Text("🌿 ${vm.status.branch}") })
        }) {
            if (vm.status.hasRemote) {
                Text("Ahead ${vm.status.ahead} · Behind ${vm.status.behind}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.fetch() }, modifier = Modifier.weight(1f)) { Text("Fetch") }
                OutlinedButton(onClick = { vm.pull() }, modifier = Modifier.weight(1f)) { Text("Pull") }
                Button(onClick = { vm.push() }, modifier = Modifier.weight(1f)) { Text("Push") }
            }
        }

        Spacer(Modifier.height(10.dp))

        SectionCard("Changes") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { vm.stageAll() }, modifier = Modifier.weight(1f)) { Text("Stage all") }
                OutlinedButton(onClick = { showIdentity = true }, modifier = Modifier.weight(1f)) { Text("Identity") }
            }
            Spacer(Modifier.height(8.dp))
            TextField(
                value = commitMessage,
                onValueChange = { commitMessage = it },
                label = { Text("Commit message") },
                modifier = Modifier.fillMaxWidth(),
                maxLines = 2,
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = { vm.commit(commitMessage); commitMessage = "" },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                enabled = commitMessage.isNotBlank(),
            ) { Text("Commit staged changes") }

            Spacer(Modifier.height(10.dp))
            HorizontalDivider()
            val allChanges = vm.status.staged + vm.status.unstaged + vm.status.untracked + vm.status.conflicting
            if (allChanges.isEmpty()) {
                Text("Working tree clean", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary, modifier = Modifier.padding(vertical = 8.dp))
            } else {
                allChanges.forEach { change ->
                    ChangeRow(
                        change = change,
                        expanded = expandedPath == change.path,
                        onToggle = { expandedPath = if (expandedPath == change.path) null else change.path },
                        onStage = { vm.stage(change.path) },
                        onUnstage = { vm.unstage(change.path) },
                        onDiscard = { vm.discard(change.path) },
                    )
                }
                if (expandedPath != null) {
                    Spacer(Modifier.height(8.dp))
                    DiffViewer(vm.diffs.filter { it.path == expandedPath })
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        SectionCard("History") {
            if (vm.log.isEmpty()) {
                Text("No commits yet.", style = MaterialTheme.typography.bodySmall)
            } else {
                vm.log.take(30).forEach { commit ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Row {
                            Text(commit.shortHash, fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary,
                                style = MaterialTheme.typography.labelSmall)
                            Spacer(Modifier.width(8.dp))
                            Text(commit.message, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.weight(1f), maxLines = 2)
                        }
                        Text("${commit.author} · ${java.util.Date(commit.date)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    HorizontalDivider()
                }
            }
        }
        Spacer(Modifier.height(40.dp))
    }

    if (showAuthSheet) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showAuthSheet = false }, sheetState = state) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("Sign in to GitHub", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(10.dp))
                Button(onClick = { showAuthSheet = false; context.startActivity(vm.auth.createAuthorizationIntent()) },
                    modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Text("OAuth with PKCE (recommended)")
                }
                Spacer(Modifier.height(8.dp))
                OutlinedButton(onClick = { vm.startDeviceFlow(); showAuthSheet = false },
                    modifier = Modifier.fillMaxWidth().height(48.dp)) {
                    Text("Device code flow")
                }
                Spacer(Modifier.height(14.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))
                Text("Or use a Personal Access Token (repo scope)", style = MaterialTheme.typography.bodySmall)
                TextField(value = pat, onValueChange = { pat = it }, label = { Text("ghp_…") },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Button(onClick = { vm.signInWithPat(pat); pat = ""; showAuthSheet = false },
                    modifier = Modifier.fillMaxWidth().height(46.dp)) { Text("Save token") }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    if (showBranches) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showBranches = false }, sheetState = state) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("Switch branch", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(8.dp))
                vm.branches.forEach { branch ->
                    TextButton(onClick = { vm.checkout(branch); showBranches = false },
                        modifier = Modifier.fillMaxWidth()) { Text(branch) }
                }
                Spacer(Modifier.height(20.dp))
            }
        }
    }

    if (showIdentity) {
        val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showIdentity = false }, sheetState = state) {
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
                Text("Git commit identity", style = MaterialTheme.typography.titleLarge)
                Spacer(Modifier.height(10.dp))
                TextField(value = identityName, onValueChange = { identityName = it },
                    label = { Text("Name") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                TextField(value = identityEmail, onValueChange = { identityEmail = it },
                    label = { Text("Email") }, modifier = Modifier.fillMaxWidth())
                Spacer(Modifier.height(12.dp))
                Button(onClick = { vm.setCommitIdentity(identityName, identityEmail); showIdentity = false },
                    modifier = Modifier.fillMaxWidth().height(48.dp)) { Text("Save") }
                Spacer(Modifier.height(20.dp))
            }
        }
    }
}

@Composable
private fun ChangeRow(
    change: GitChange,
    expanded: Boolean,
    onToggle: () -> Unit,
    onStage: () -> Unit,
    onUnstage: () -> Unit,
    onDiscard: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(onClick = onToggle).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                when {
                    change.staged -> change.status.toString()
                    change.status == 'A' -> "?"
                    else -> " ${change.status}"
                },
                fontFamily = FontFamily.Monospace,
                color = when (change.status) {
                    'A' -> MaterialTheme.colorScheme.tertiary
                    'D' -> MaterialTheme.colorScheme.error
                    'U' -> MaterialTheme.colorScheme.error
                    else -> MaterialTheme.colorScheme.primary
                },
                modifier = Modifier.width(24.dp),
            )
            MonoText(change.path, modifier = Modifier.weight(1f), maxLines = 1)
            if (change.staged) {
                TextButton(onClick = onUnstage) { Text("Unstage") }
            } else {
                TextButton(onClick = onStage) { Text("Stage") }
            }
        }
        if (expanded && change.status != 'A') {
            TextButton(onClick = onDiscard) { Text("Discard local changes") }
        }
        HorizontalDivider()
    }
}
