package dev.mide.app.ui.projects

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.git.GitHubRepo
import dev.mide.app.ui.components.ConfirmSheet
import dev.mide.app.ui.components.EmptyState
import dev.mide.app.ui.components.ErrorBanner
import dev.mide.app.ui.components.InlineProgress
import dev.mide.app.ui.components.MonoText
import kotlinx.coroutines.flow.SharedFlow
import java.text.DateFormat

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ProjectsScreen(
    onProjectOpened: () -> Unit,
    onManageAccounts: () -> Unit,
    authRedirects: SharedFlow<Intent>,
    vm: ProjectsViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val projects by vm.projects.collectAsState(emptyList())
    val account by vm.account.collectAsState(null)
    var pendingPick by remember { mutableStateOf<String?>(null) } // ADD_FOLDER | CLONE_PARENT
    var pendingCloneRepo by remember { mutableStateOf<GitHubRepo?>(null) }
    var showCloneSheet by remember { mutableStateOf(false) }
    var toDelete by remember { mutableStateOf<ProjectEntity?>(null) }

    LaunchedEffect(authRedirects) {
        authRedirects.collect { vm.handleAuthRedirect(it) }
    }

    val treePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        val purpose = pendingPick
        pendingPick = null
        when {
            uri == null -> Unit
            purpose == "ADD_FOLDER" -> vm.addFolder(uri)
            purpose == "CLONE_PARENT" -> pendingCloneRepo?.let { vm.cloneRepo(it, uri) }
        }
    }

    LaunchedEffect(showCloneSheet) {
        if (showCloneSheet && account != null && vm.repos.isEmpty()) vm.loadRepos()
    }

    Column(Modifier.fillMaxSize().padding(horizontal = 14.dp, vertical = 12.dp)) {
        vm.error?.let { ErrorBanner(it, vm::clearError) }
        vm.busy?.let { InlineProgress(it) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = { pendingPick = "ADD_FOLDER"; treePicker.launch(null) },
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text("Open device folder") }
            OutlinedButton(
                onClick = { showCloneSheet = true },
                modifier = Modifier.weight(1f).height(48.dp),
            ) { Text("Clone GitHub") }
        }

        Spacer(Modifier.height(12.dp))
        Text("Your projects", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(8.dp))

        if (projects.isEmpty()) {
            EmptyState(
                icon = "📁",
                title = "No project yet",
                body = "Pick a folder on your device or clone a GitHub repository. MIde edits real files in place.",
            )
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(projects, key = { it.id }) { project ->
                    ProjectCard(
                        project = project,
                        onOpen = { vm.selectProject(project.id); onProjectOpened() },
                        onDelete = { toDelete = project },
                    )
                }
                item { Spacer(Modifier.height(70.dp)) }
            }
        }

        Spacer(Modifier.height(10.dp))
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
            Column(Modifier.fillMaxWidth().padding(12.dp)) {
                Text("GitHub account", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                if (account != null) {
                    Text("Signed in as ${account!!.login}", style = MaterialTheme.typography.bodyMedium)
                } else {
                    Text("Sign in to clone private repos, pull and push.", style = MaterialTheme.typography.bodySmall)
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            context.startActivity(vm.auth.createAuthorizationIntent())
                        }, modifier = Modifier.height(44.dp)) { Text("Sign in with OAuth") }
                        OutlinedButton(onClick = onManageAccounts, modifier = Modifier.height(44.dp)) {
                            Text("Other options")
                        }
                    }
                }
            }
        }
    }

    toDelete?.let { project ->
        ConfirmSheet(
            title = "Remove project?",
            body = "MIde will forget ${project.name} and release its folder permission. Files on your device are not deleted.",
            confirmLabel = "Remove",
            destructive = true,
            onConfirm = { vm.removeProject(project) },
            onDismiss = { toDelete = null },
        )
    }

    if (showCloneSheet) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(onDismissRequest = { showCloneSheet = false }, sheetState = sheetState) {
            CloneSheet(
                signedIn = account != null,
                repos = vm.repos,
                busy = vm.busy,
                onSignIn = { context.startActivity(vm.auth.createAuthorizationIntent()) },
                onRefresh = { vm.loadRepos() },
                onClone = { repo ->
                    showCloneSheet = false
                    pendingCloneRepo = repo
                    pendingPick = "CLONE_PARENT"
                    treePicker.launch(null)
                },
            )
        }
    }
}

@Composable
private fun ProjectCard(
    project: ProjectEntity,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(project.name, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onDelete) {
                    Icon(Icons.Filled.Delete, contentDescription = "Remove project")
                }
            }
            Spacer(Modifier.height(4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AssistChip(onClick = {}, label = { Text(project.source.replace('_', ' ')) })
                if (project.branch != null) AssistChip(onClick = {}, label = { Text("🌿 ${project.branch}") })
                if (project.realPath == null) AssistChip(onClick = {}, label = { Text("SAF only") })
            }
            Spacer(Modifier.height(6.dp))
            MonoText(project.realPath ?: project.treeUri, maxLines = 2)
            if (project.repoFullName != null) {
                Spacer(Modifier.height(2.dp))
                MonoText("GitHub: ${project.repoFullName}", maxLines = 1)
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "Last sync: " + DateFormat.getDateTimeInstance().format(project.lastSyncAt),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun CloneSheet(
    signedIn: Boolean,
    repos: List<GitHubRepo>,
    busy: String?,
    onSignIn: () -> Unit,
    onRefresh: () -> Unit,
    onClone: (GitHubRepo) -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Text("Clone from GitHub", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        if (!signedIn) {
            Text("Sign in first to access your repositories.", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(12.dp))
            Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth().height(48.dp)) {
                Text("Sign in with GitHub OAuth")
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Repositories", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = onRefresh) { Text("Refresh") }
            }
            Spacer(Modifier.height(8.dp))
            busy?.let { InlineProgress(it) }
            if (repos.isEmpty() && busy == null) {
                Text("No repositories found.", style = MaterialTheme.typography.bodyMedium)
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(repos, key = { it.id }) { repo ->
                    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                        Row(Modifier.fillMaxWidth().padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(repo.fullName, style = MaterialTheme.typography.bodyMedium)
                                MonoText(
                                    "${if (repo.`private`) "private" else "public"} · ${repo.defaultBranch}",
                                    maxLines = 1,
                                )
                            }
                            Button(onClick = { onClone(repo) }, modifier = Modifier.height(40.dp)) {
                                Text("Clone")
                            }
                        }
                    }
                }
                item { Spacer(Modifier.height(30.dp)) }
            }
        }
        Spacer(Modifier.height(12.dp))
    }
}
