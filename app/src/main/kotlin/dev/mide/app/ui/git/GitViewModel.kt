package dev.mide.app.ui.git

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.mide.app.data.auth.GitHubAuthManager
import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.ProjectFileRepository
import dev.mide.app.data.git.CommitInfo
import dev.mide.app.data.git.FileDiff
import dev.mide.app.data.git.GitStatus
import dev.mide.app.data.git.JGitGateway
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.openid.appauth.AuthorizationException
import net.openid.appauth.AuthorizationResponse
import javax.inject.Inject

@HiltViewModel
class GitViewModel @Inject constructor(
    private val files: ProjectFileRepository,
    private val git: JGitGateway,
    val auth: GitHubAuthManager,
) : ViewModel() {
    val activeProject = files.activeProject.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val account = auth.account

    var status by mutableStateOf(GitStatus()); private set
    var diffs by mutableStateOf<List<FileDiff>>(emptyList()); private set
    var log by mutableStateOf<List<CommitInfo>>(emptyList()); private set
    var branches by mutableStateOf<List<String>>(emptyList()); private set
    var busy by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var notice by mutableStateOf<String?>(null); private set
    var deviceCode by mutableStateOf<dev.mide.app.data.auth.DeviceCode?>(null); private set

    init {
        viewModelScope.launch { activeProject.collect { refresh() } }
    }

    fun clearMessages() { error = null; notice = null }

    fun refresh() = viewModelScope.launch {
        val project = activeProject.value
        if (project == null || !git.isRepository(project)) {
            status = GitStatus()
            diffs = emptyList()
            log = emptyList()
            branches = emptyList()
            return@launch
        }
        runCatching {
            status = git.status(project)
            diffs = git.diffs(project, staged = false)
            log = git.log(project)
            branches = git.branches(project)
        }.onFailure { error = it.message }
    }

    private fun runGit(label: String, block: suspend (ProjectEntity) -> String) = viewModelScope.launch {
        val project = activeProject.value
        if (project == null) { error = "Select a project first."; return@launch }
        if (project.realPath == null) {
            error = "This folder has no direct filesystem path; git requires internal storage."
            return@launch
        }
        busy = label
        error = null
        notice = null
        try {
            notice = block(project)
            refresh()
        } catch (e: Exception) {
            error = e.message
        } finally {
            busy = null
        }
    }

    fun initRepo() = runGit("Initializing…") { project ->
        val res = git.init(project)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun stageAll() = runGit("Staging…") { project ->
        val res = git.stageAll(project)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun stage(path: String) = runGit("Staging $path…") { project ->
        val res = git.stage(project, listOf(path))
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun unstage(path: String) = runGit("Unstaging…") { project ->
        val res = git.unstage(project, path)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun discard(path: String) = runGit("Discarding…") { project ->
        val res = git.discardPath(project, path)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun commit(message: String) = runGit("Committing…") { project ->
        val res = git.commit(project, message)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun pull() = runGit("Pulling…") { project ->
        val res = git.pull(project)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun push() = runGit("Pushing…") { project ->
        val res = git.push(project)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun fetch() = runGit("Fetching…") { project ->
        val res = git.fetch(project)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun checkout(branch: String) = runGit("Switching branch…") { project ->
        val res = git.checkout(project, branch)
        if (!res.success) throw IllegalStateException(res.message)
        res.message
    }

    fun setCommitIdentity(name: String, email: String) = runGit("Saving identity…") { project ->
        git.setUserConfig(project, name.trim(), email.trim())
        "Git identity saved"
    }

    fun handleAuthRedirect(intent: Intent) = viewModelScope.launch {
        val response = AuthorizationResponse.fromIntent(intent)
        val exception = AuthorizationException.fromIntent(intent)
        if (response != null) {
            busy = "Completing GitHub sign-in…"
            try {
                val user = auth.handleAuthorizationResponse(response)
                notice = "Signed in as ${user.login}"
            } catch (e: Exception) {
                error = e.message
            } finally {
                busy = null
            }
        } else if (exception != null) {
            error = auth.handleAuthorizationError(exception)
        }
    }

    fun startDeviceFlow() = viewModelScope.launch {
        busy = "Requesting device code…"
        error = null
        try {
            deviceCode = auth.startDeviceFlow()
        } catch (e: Exception) {
            error = e.message
        } finally {
            busy = null
        }
    }

    fun pollDeviceFlow() = viewModelScope.launch {
        val code = deviceCode ?: return@launch
        busy = "Waiting for authorization…"
        error = null
        try {
            val user = auth.pollDeviceFlow(code)
            deviceCode = null
            notice = "Signed in as ${user.login}"
        } catch (e: Exception) {
            error = e.message
        } finally {
            busy = null
        }
    }

    fun signInWithPat(pat: String) = viewModelScope.launch {
        busy = "Verifying token…"
        error = null
        try {
            val user = auth.signInWithPat(pat)
            notice = "Signed in as ${user.login}"
        } catch (e: Exception) {
            error = e.message
        } finally {
            busy = null
        }
    }

    fun signOut() {
        auth.signOut()
        notice = "Signed out of GitHub"
    }
}
