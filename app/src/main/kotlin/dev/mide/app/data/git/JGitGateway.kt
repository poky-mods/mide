package dev.mide.app.data.git

import dev.mide.app.data.auth.SecureTokenStore
import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.fs.ProjectAccessException
import dev.mide.app.data.fs.ProjectFileRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.eclipse.jgit.api.Git
import org.eclipse.jgit.api.errors.GitAPIException
import org.eclipse.jgit.diff.DiffEntry
import org.eclipse.jgit.diff.DiffFormatter
import org.eclipse.jgit.lib.Constants
import org.eclipse.jgit.lib.ObjectId
import org.eclipse.jgit.lib.ObjectReader
import org.eclipse.jgit.lib.ProgressMonitor
import org.eclipse.jgit.lib.Repository
import org.eclipse.jgit.revwalk.RevWalk
import org.eclipse.jgit.lib.BranchTrackingStatus
import org.eclipse.jgit.transport.UsernamePasswordCredentialsProvider
import org.eclipse.jgit.treewalk.CanonicalTreeParser
import java.io.ByteArrayOutputStream
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Pure-Java JGit engine — works directly on the project's real filesystem path. */
@Singleton
class JGitGateway @Inject constructor(
    private val files: ProjectFileRepository,
    private val tokens: SecureTokenStore,
) {
    private fun credentials(): UsernamePasswordCredentialsProvider {
        val token = tokens.get(SecureTokenStore.GITHUB_TOKEN).orEmpty()
        return UsernamePasswordCredentialsProvider("x-access-token", token)
    }

    private fun open(project: ProjectEntity): Git =
        Git.open(File(files.requireRealPath(project)))

    fun isRepository(project: ProjectEntity): Boolean =
        runCatching { File(files.requireRealPath(project), ".git").exists() }.getOrDefault(false)

    suspend fun init(project: ProjectEntity): GitOperationResult = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(files.requireRealPath(project))
            Git.init().setDirectory(dir).call().use { /* created */ }
            GitOperationResult(true, "Git repository initialized")
        }.getOrElse { GitOperationResult(false, it.message ?: "Init failed") }
    }

    suspend fun clone(
        url: String,
        destination: File,
        onProgress: (String) -> Unit = {},
    ): File = withContext(Dispatchers.IO) {
        val monitor = object : ProgressMonitor {
            override fun start(totalTasks: Int) {}
            override fun beginTask(title: String, total: Int) = onProgress(title)
            override fun update(completed: Int) {}
            override fun endTask() {}
            override fun isCancelled() = false
            override fun showDuration(show: Boolean) {}
        }
        Git.cloneRepository()
            .setURI(url)
            .setDirectory(destination)
            .setCredentialsProvider(credentials())
            .setProgressMonitor(monitor)
            .call()
            .use { destination }
    }

    suspend fun status(project: ProjectEntity): GitStatus = withContext(Dispatchers.IO) {
        open(project).use { git ->
            val s = git.status().call()
            val branch = git.repository.branch ?: Constants.MASTER
            val tracking = BranchTrackingStatus.of(git.repository, branch)
            val staged = mutableListOf<GitChange>()
            val unstaged = mutableListOf<GitChange>()
            val untracked = s.untracked.map { GitChange(it, 'A', false) }
            val conflicting = s.conflicting.map { GitChange(it, 'U', true) }
            // JGit Status: added/changed/removed = staged; modified/missing = unstaged.
            s.added.forEach { staged += GitChange(it, 'A', true) }
            s.changed.forEach { staged += GitChange(it, 'M', true) }
            s.removed.forEach { staged += GitChange(it, 'D', true) }
            s.modified.forEach { unstaged += GitChange(it, 'M', false) }
            s.missing.forEach { unstaged += GitChange(it, 'D', false) }
            GitStatus(
                branch = branch,
                staged = staged.distinctBy { it.path },
                unstaged = unstaged.distinctBy { it.path },
                untracked = untracked,
                conflicting = conflicting,
                ahead = tracking?.aheadCount ?: 0,
                behind = tracking?.behindCount ?: 0,
                hasRemote = tracking != null,
            )
        }
    }

    suspend fun stage(project: ProjectEntity, paths: List<String>): GitOperationResult =
        withContext(Dispatchers.IO) {
            runCatching {
                open(project).use { git ->
                    val add = git.add()
                    paths.forEach { add.addFilepattern(it) }
                    add.call()
                }
                GitOperationResult(true, "Staged ${paths.size} file(s)")
            }.getOrElse { GitOperationResult(false, it.message ?: "Stage failed") }
        }

    suspend fun stageAll(project: ProjectEntity): GitOperationResult =
        withContext(Dispatchers.IO) {
            runCatching {
                open(project).use { it.add().addFilepattern(".").call() }
                GitOperationResult(true, "Staged all changes")
            }.getOrElse { GitOperationResult(false, it.message ?: "Stage all failed") }
        }

    suspend fun unstage(project: ProjectEntity, path: String): GitOperationResult =
        withContext(Dispatchers.IO) {
            runCatching {
                open(project).use { it.reset().addPath(path).call() }
                GitOperationResult(true, "Unstaged $path")
            }.getOrElse { GitOperationResult(false, it.message ?: "Unstage failed") }
        }

    suspend fun commit(project: ProjectEntity, message: String): GitOperationResult =
        withContext(Dispatchers.IO) {
            if (message.isBlank()) return@withContext GitOperationResult(false, "Commit message required")
            runCatching {
                val commit = open(project).use { git ->
                    val config = git.repository.config
                    val name = config.getString("user", null, "name") ?: "MIde User"
                    val email = config.getString("user", null, "email") ?: "mide@android.local"
                    git.commit().setMessage(message).setAuthor(name, email).call()
                }
                GitOperationResult(true, "Committed ${commit.name.take(7)}")
            }.getOrElse { GitOperationResult(false, it.message ?: "Commit failed") }
        }

    suspend fun diffs(project: ProjectEntity, staged: Boolean): List<FileDiff> =
        withContext(Dispatchers.IO) {
            open(project).use { git ->
                val entries = try {
                    git.diff().setCached(staged).call()
                } catch (_: GitAPIException) {
                    emptyList()
                }
                val result = entries.mapNotNull { entry -> formatEntry(git.repository, entry) }.toMutableList()
                if (!staged) {
                    val status = git.status().call()
                    val listed = result.map { it.path }.toSet()
                    for (path in status.untracked) {
                        if (path in listed) continue
                        val content = runCatching { files.readText(project, path) }.getOrNull() ?: continue
                        val lines = content.lineSequence().map { DiffLine(DiffLineKind.ADD, "+ $it") }.toList()
                        result += FileDiff(path, lines, lines.size, 0)
                    }
                }
                result
            }
        }

    private fun formatEntry(repo: Repository, entry: DiffEntry): FileDiff? {
        val path = entry.newPath.takeIf { it != "/dev/null" } ?: entry.oldPath
        if (entry.oldId == entry.newId) return null
        val out = ByteArrayOutputStream()
        val formatter = DiffFormatter(out)
        formatter.setRepository(repo)
        runCatching { formatter.format(entry) }
        formatter.close()
        val raw = out.toString("UTF-8")
        if (raw.contains("Binary files") || raw.contains("GIT binary patch")) {
            return FileDiff(path, emptyList(), 0, 0, isBinary = true)
        }
        var additions = 0
        var deletions = 0
        val lines = raw.lineSequence().mapNotNull { line ->
            when {
                line.startsWith("diff --git ") || line.startsWith("index ") ||
                    line.startsWith("--- ") || line.startsWith("+++ ") ||
                    line.startsWith("new file ") || line.startsWith("deleted file ") ->
                    DiffLine(DiffLineKind.HEADER, line)
                line.startsWith("@@") -> DiffLine(DiffLineKind.HUNK, line)
                line.startsWith("+") -> {
                    additions++
                    DiffLine(DiffLineKind.ADD, line)
                }
                line.startsWith("-") -> {
                    deletions++
                    DiffLine(DiffLineKind.DEL, line)
                }
                line.startsWith("\\") -> null
                else -> DiffLine(DiffLineKind.CONTEXT, line)
            }
        }.toList()
        return FileDiff(path, lines, additions, deletions)
    }

    suspend fun branches(project: ProjectEntity): List<String> = withContext(Dispatchers.IO) {
        open(project).use { git ->
            git.branchList().call().map { it.name.removePrefix("refs/heads/") }.sorted()
        }
    }

    suspend fun checkout(project: ProjectEntity, branch: String): GitOperationResult =
        withContext(Dispatchers.IO) {
            runCatching {
                open(project).use { it.checkout().setName(branch).call() }
                GitOperationResult(true, "Switched to $branch")
            }.getOrElse { GitOperationResult(false, it.message ?: "Checkout failed") }
        }

    suspend fun pull(project: ProjectEntity): GitOperationResult = withContext(Dispatchers.IO) {
        runCatching {
            open(project).use { git ->
                val result = git.pull().setCredentialsProvider(credentials()).call()
                when {
                    result.mergeResult?.mergeStatus?.isSuccessful == false ->
                        GitOperationResult(false, "Merge conflict: ${result.mergeResult.conflicts}", conflict = true)
                    result.rebaseResult?.status?.isSuccessful == false ->
                        GitOperationResult(false, "Rebase conflict", conflict = true)
                    else -> GitOperationResult(true, result.mergeResult?.let { "Pulled ${it.newHead.name.take(7)}" } ?: "Already up to date")
                }
            }
        }.getOrElse { GitOperationResult(false, it.message ?: "Pull failed") }
    }

    suspend fun fetch(project: ProjectEntity): GitOperationResult = withContext(Dispatchers.IO) {
        runCatching {
            open(project).use { git ->
                git.fetch().setCredentialsProvider(credentials()).call()
            }
            GitOperationResult(true, "Fetched from remote")
        }.getOrElse { GitOperationResult(false, it.message ?: "Fetch failed") }
    }

    suspend fun push(project: ProjectEntity): GitOperationResult = withContext(Dispatchers.IO) {
        runCatching {
            open(project).use { git ->
                val results = git.push().setCredentialsProvider(credentials()).call()
                val rejected = results.flatMap { it.remoteUpdates }.filter {
                    it.status.name.startsWith("REJECTED")
                }
                if (rejected.isNotEmpty()) {
                    GitOperationResult(
                        false,
                        "Push rejected: " + rejected.joinToString { update ->
                            update.message ?: update.status.name
                        }
                    )
                } else {
                    GitOperationResult(true, "Pushed to remote")
                }
            }
        }.getOrElse { GitOperationResult(false, it.message ?: "Push failed") }
    }

    suspend fun log(project: ProjectEntity, max: Int = 50): List<CommitInfo> =
        withContext(Dispatchers.IO) {
            open(project).use { git ->
                RevWalk(git.repository).use { walk ->
                    val head = git.repository.resolve(Constants.HEAD) ?: return@use emptyList()
                    walk.markStart(walk.parseCommit(head))
                    walk.asSequence().take(max).map { c ->
                        CommitInfo(
                            hash = c.name,
                            shortHash = c.name.take(7),
                            message = c.shortMessage,
                            author = c.authorIdent.name,
                            date = c.commitTime.toLong() * 1000L,
                        )
                    }.toList()
                }
            }
        }

    /** Creates a git stash checkpoint so an agent's edits can be undone in one tap. */
    suspend fun checkpoint(project: ProjectEntity, label: String): GitOperationResult =
        withContext(Dispatchers.IO) {
            runCatching {
                open(project).use { it.stashCreate().setWorkingDirectoryMessage(label).call() }
                GitOperationResult(true, "Checkpoint saved")
            }.getOrElse { GitOperationResult(false, it.message ?: "Checkpoint failed") }
        }

    suspend fun restoreCheckpoint(project: ProjectEntity): GitOperationResult =
        withContext(Dispatchers.IO) {
            runCatching {
                open(project).use { it.stashApply().call() }
                GitOperationResult(true, "Checkpoint restored")
            }.getOrElse { GitOperationResult(false, it.message ?: "No checkpoint to restore") }
        }

    suspend fun discardPath(project: ProjectEntity, path: String): GitOperationResult =
        withContext(Dispatchers.IO) {
            runCatching {
                open(project).use { git ->
                    git.checkout().addPath(path).call()
                    git.clean().setCleanDirectories(true).setPaths(setOf(path)).call()
                }
                Unit
                GitOperationResult(true, "Discarded $path")
            }.getOrElse { GitOperationResult(false, it.message ?: "Discard failed") }
        }

    suspend fun setUserConfig(project: ProjectEntity, name: String, email: String) =
        withContext(Dispatchers.IO) {
            open(project).use { git ->
                git.repository.config.apply {
                    setString("user", null, "name", name)
                    setString("user", null, "email", email)
                    save()
                }
            }
        }

    /** Used to compute tree parser for custom comparisons if needed. */
    internal fun treeParser(repo: Repository, reader: ObjectReader, id: ObjectId): CanonicalTreeParser {
        val parser = CanonicalTreeParser()
        parser.reset(reader, id)
        return parser
    }
}
