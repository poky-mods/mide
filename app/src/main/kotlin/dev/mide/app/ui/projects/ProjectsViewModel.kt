package dev.mide.app.ui.projects

import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mide.app.data.auth.GitHubAuthManager
import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.PathResolver
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.git.GitHubApi
import dev.mide.app.data.git.GitHubRepo
import dev.mide.app.data.git.JGitGateway
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import java.io.File
import javax.inject.Inject

@HiltViewModel
class ProjectsViewModel @Inject constructor(
    private val files: ProjectFileRepository,
    private val pathResolver: PathResolver,
    private val git: JGitGateway,
    private val api: GitHubApi,
    val auth: GitHubAuthManager,
) : ViewModel() {
    val projects = files.projects.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val account = auth.account

    var busy by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var repos by mutableStateOf<List<GitHubRepo>>(emptyList()); private set

    fun clearError() { error = null }

    fun selectProject(id: String) = viewModelScope.launch { files.selectProject(id) }

    fun addFolder(uri: Uri) = viewModelScope.launch {
        busy = "Opening folder…"
        error = null
        try {
            files.registerFolder(uri)
        } catch (e: Exception) {
            error = e.message
        } finally {
            busy = null
        }
    }

    fun removeProject(project: ProjectEntity) = viewModelScope.launch {
        files.removeProject(project)
    }

    fun loadRepos() = viewModelScope.launch {
        busy = "Loading your repositories…"
        error = null
        try {
            repos = api.listRepos()
        } catch (e: Exception) {
            error = e.message
        } finally {
            busy = null
        }
    }

    /** Clones into <parentFolder>/<repoName> and registers the new folder as a project. */
    fun cloneRepo(repo: GitHubRepo, parentTreeUri: Uri) = viewModelScope.launch {
        busy = "Cloning ${repo.fullName}…"
        error = null
        try {
            val parentPath = pathResolver.resolveTreePath(parentTreeUri)
                ?: throw IllegalStateException("Pick a folder on internal storage for cloning.")
            val dest = File(parentPath, repo.name)
            if (dest.exists()) throw IllegalStateException("Folder ${dest.absolutePath} already exists.")
            git.clone(repo.cloneUrl, dest)
            val childUri = pathResolver.childTreeUri(parentTreeUri, repo.name)
                ?: throw IllegalStateException("Cannot resolve SAF URI for cloned folder.")
            files.registerFolder(
                treeUri = childUri,
                source = "GITHUB_CLONE",
                repoFullName = repo.fullName,
                branch = repo.defaultBranch,
            )
        } catch (e: Exception) {
            error = e.message
        } finally {
            busy = null
        }
    }

    fun handleAuthRedirect(intent: Intent) = viewModelScope.launch {
        val response = AuthorizationResponse.fromIntent(intent)
        val exception = AuthorizationException.fromIntent(intent)
        if (response != null) {
            busy = "Completing GitHub sign-in…"
            try {
                auth.handleAuthorizationResponse(response)
            } catch (e: Exception) {
                error = e.message
            } finally {
                busy = null
            }
        } else if (exception != null) {
            error = auth.handleAuthorizationError(exception)
        }
    }
}
