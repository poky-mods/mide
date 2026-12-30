package dev.mide.app.data.fs

import android.content.Context
import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import dev.mide.app.data.db.MIdeDao
import dev.mide.app.data.db.ProjectEntity
import dev.mide.app.data.settings.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

data class FileEntry(
    val name: String,
    val relPath: String,
    val isDirectory: Boolean,
    val size: Long,
    val lastModified: Long,
)

class ProjectAccessException(message: String) : Exception(message)

@Singleton
class ProjectFileRepository @Inject constructor(
    private val context: Context,
    private val dao: MIdeDao,
    private val prefs: AppPreferences,
    private val saf: SafProjectStore,
    private val pathResolver: PathResolver,
) {
    companion object {
        val IGNORED_DIRS = setOf(".git", ".mide", "node_modules", "build", ".gradle", "dist", "__pycache__")
    }

    val projects: Flow<List<ProjectEntity>> = dao.projects()

    val activeProject: Flow<ProjectEntity?> = combine(dao.projects(), prefs.activeProjectId) { list, id ->
        list.firstOrNull { it.id == id } ?: list.firstOrNull()
    }

    suspend fun getProject(id: String): ProjectEntity? = dao.project(id)

    suspend fun registerFolder(
        treeUri: Uri,
        source: String = "SAF_FOLDER",
        repoFullName: String? = null,
        branch: String? = null,
    ): ProjectEntity = withContext(Dispatchers.IO) {
        saf.takePermission(treeUri)
        val realPath = pathResolver.resolveTreePath(treeUri)
        val now = System.currentTimeMillis()
        val name = saf.displayName(treeUri)
        val project = ProjectEntity(
            id = "p_${now.toString(36)}",
            name = name,
            treeUri = treeUri.toString(),
            realPath = realPath,
            source = source,
            repoFullName = repoFullName,
            branch = branch,
            lastSyncAt = now,
        )
        dao.upsertProject(project)
        prefs.setActiveProject(project.id)
        project
    }

    suspend fun updateProject(project: ProjectEntity) = dao.upsertProject(project)

    suspend fun selectProject(id: String) = prefs.setActiveProject(id)

    suspend fun removeProject(project: ProjectEntity) = withContext(Dispatchers.IO) {
        val uri = Uri.parse(project.treeUri)
        val others = dao.allProjects()
        if (others.none { it.id != project.id && it.treeUri == project.treeUri }) {
            saf.releasePermission(uri)
        }
        dao.deleteProject(project)
    }

    fun requireRealPath(project: ProjectEntity): String =
        project.realPath ?: throw ProjectAccessException(
            "This folder is on a virtual/removable volume that has no direct filesystem path. " +
                "Git and Termux need a folder on internal storage (e.g. /storage/emulated/0/Projects)."
        )

    fun root(project: ProjectEntity): DocumentFile =
        saf.treeRoot(Uri.parse(project.treeUri))
            ?: throw ProjectAccessException("Folder access expired. Please re-select this project folder.")

    private fun findDocument(root: DocumentFile, relPath: String): DocumentFile? {
        if (relPath.isBlank()) return root
        var current = root
        for (segment in relPath.split('/').filter { it.isNotBlank() && it != "." }) {
            if (segment == "..") return null
            current = current.findFile(segment) ?: return null
        }
        return current
    }

    private fun resolveParent(root: DocumentFile, relPath: String): Pair<DocumentFile, String> {
        val parts = relPath.split('/').filter { it.isNotBlank() }
        require(parts.isNotEmpty()) { "Path is empty" }
        var current = root
        for (segment in parts.dropLast(1)) {
            require(segment != "..") { "Invalid path" }
            current = current.findFile(segment)
                ?: current.createDirectory(segment)
                ?: throw ProjectAccessException("Cannot create folder $segment")
        }
        return current to parts.last()
    }

    private fun mimeFor(name: String): String =
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', ""))
            ?: "text/plain"

    suspend fun listFiles(project: ProjectEntity, relDir: String = ""): List<FileEntry> =
        withContext(Dispatchers.IO) {
            val dir = findDocument(root(project), relDir)
                ?: throw ProjectAccessException("Folder not found: $relDir")
            dir.listFiles()
                .filterNot { it.name in IGNORED_DIRS }
                .map {
                    FileEntry(
                        name = it.name ?: "",
                        relPath = if (relDir.isBlank()) it.name.orEmpty() else "$relDir/${it.name}",
                        isDirectory = it.isDirectory,
                        size = it.length(),
                        lastModified = it.lastModified(),
                    )
                }
                .sortedWith(compareBy<FileEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }

    suspend fun readText(project: ProjectEntity, relPath: String): String = withContext(Dispatchers.IO) {
        val doc = findDocument(root(project), relPath)
            ?: throw ProjectAccessException("File not found: $relPath")
        context.contentResolver.openInputStream(doc.uri)?.use { it.bufferedReader().readText() }
            ?: throw ProjectAccessException("Cannot read: $relPath")
    }

    suspend fun writeText(project: ProjectEntity, relPath: String, content: String) =
        withContext(Dispatchers.IO) {
            val (parent, name) = resolveParent(root(project), relPath)
            val doc = parent.findFile(name)
                ?: parent.createFile(mimeFor(name), name)
                ?: throw ProjectAccessException("Cannot create file: $relPath")
            context.contentResolver.openOutputStream(doc.uri)
                ?.use { it.write(content.toByteArray(Charsets.UTF_8)) }
                ?: throw ProjectAccessException("Cannot write: $relPath")
        }

    suspend fun createFile(project: ProjectEntity, relPath: String, content: String = "") =
        withContext(Dispatchers.IO) {
            val (parent, name) = resolveParent(root(project), relPath)
            if (parent.findFile(name) != null) throw ProjectAccessException("Already exists: $relPath")
            val doc = parent.createFile(mimeFor(name), name)
                ?: throw ProjectAccessException("Cannot create file: $relPath")
            if (content.isNotEmpty()) {
                context.contentResolver.openOutputStream(doc.uri)?.use {
                    it.write(content.toByteArray(Charsets.UTF_8))
                }
            }
        }

    suspend fun createDirectory(project: ProjectEntity, relPath: String) = withContext(Dispatchers.IO) {
        val (parent, name) = resolveParent(root(project), relPath)
        if (parent.findFile(name) != null) throw ProjectAccessException("Already exists: $relPath")
        parent.createDirectory(name) ?: throw ProjectAccessException("Cannot create folder: $relPath")
    }

    suspend fun delete(project: ProjectEntity, relPath: String) = withContext(Dispatchers.IO) {
        val doc = findDocument(root(project), relPath)
            ?: throw ProjectAccessException("Not found: $relPath")
        if (!doc.delete()) throw ProjectAccessException("Cannot delete: $relPath")
    }

    suspend fun rename(project: ProjectEntity, from: String, to: String) = withContext(Dispatchers.IO) {
        val doc = findDocument(root(project), from)
            ?: throw ProjectAccessException("Not found: $from")
        if (!doc.renameTo(to.substringAfterLast('/'))) {
            throw ProjectAccessException("Cannot rename: $from")
        }
    }

    /** Writes large command output into the project's .mide/ directory. */
    suspend fun writeToolOutput(project: ProjectEntity, name: String, content: String): String {
        val rel = ".mide/$name"
        writeText(project, rel, content)
        return rel
    }
}
