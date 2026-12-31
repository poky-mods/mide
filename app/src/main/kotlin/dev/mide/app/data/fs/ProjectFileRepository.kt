package dev.mide.app.data.fs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.net.Uri
import android.util.Base64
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

data class LineSlice(
    val lines: List<String>,
    val startLine: Int,
    val endLine: Int,
    val totalLines: Int,
)

data class MediaData(
    val mimeType: String,
    val base64: String,
    val width: Int,
    val height: Int,
    val encodedBytes: Int,
    val originalBytes: Long,
)

data class FileInfo(
    val name: String,
    val relPath: String,
    val isDirectory: Boolean,
    val size: Long,
    val mimeType: String,
    val lineCount: Int?,
)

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

    fun exists(project: ProjectEntity, relPath: String): Boolean =
        runCatching { findDocument(root(project), relPath)?.exists() == true }.getOrDefault(false)

    fun mimeType(project: ProjectEntity, relPath: String): String {
        val doc = findDocument(root(project), relPath)
            ?: throw ProjectAccessException("File not found: $relPath")
        return doc.type?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: mimeFor(doc.name.orEmpty())
    }

    /** Streams only the requested 1-based inclusive line range; never loads the whole file. */
    suspend fun readLines(
        project: ProjectEntity,
        relPath: String,
        startLine: Int = 1,
        endLine: Int = Int.MAX_VALUE,
    ): LineSlice = withContext(Dispatchers.IO) {
        val doc = findDocument(root(project), relPath)
            ?: throw ProjectAccessException("File not found: $relPath")
        val from = startLine.coerceAtLeast(1)
        val to = endLine.coerceAtLeast(from)
        val (picked, total) = context.contentResolver.openInputStream(doc.uri)?.use { input ->
            input.bufferedReader().useLines { seq ->
                val lines = mutableListOf<String>()
                var count = 0
                seq.forEachIndexed { idx, line ->
                    count = idx + 1
                    if (count in from..to) lines += line
                }
                lines to count
            }
        } ?: throw ProjectAccessException("Cannot read: $relPath")
        LineSlice(picked, from, minOf(to, total).coerceAtLeast(from), total)
    }

    suspend fun fileInfo(project: ProjectEntity, relPath: String): FileInfo = withContext(Dispatchers.IO) {
        val doc = findDocument(root(project), relPath)
            ?: throw ProjectAccessException("File not found: $relPath")
        val mime = doc.type?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: mimeFor(doc.name.orEmpty())
        val lines = if (doc.isDirectory || mime.startsWith("image/") || mime.startsWith("video/") ||
            mime.startsWith("audio/") || mime == "application/pdf"
        ) {
            null
        } else {
            runCatching {
                context.contentResolver.openInputStream(doc.uri)?.use { input ->
                    input.bufferedReader().useLines { seq -> seq.count() }
                }
            }.getOrNull()
        }
        FileInfo(doc.name.orEmpty(), relPath, doc.isDirectory, doc.length(), mime, lines)
    }

    /** Decodes an image, downscales it for mobile context limits, and returns JPEG base64. */
    suspend fun readMedia(
        project: ProjectEntity,
        relPath: String,
        maxEdge: Int = 1280,
    ): MediaData = withContext(Dispatchers.IO) {
        val doc = findDocument(root(project), relPath)
            ?: throw ProjectAccessException("File not found: $relPath")
        val mime = doc.type?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: mimeFor(doc.name.orEmpty())
        require(mime.startsWith("image/") && mime != "image/svg+xml") {
            "Not a supported image: $relPath (detected $mime)"
        }
        val bytes = context.contentResolver.openInputStream(doc.uri)?.use { readLimited(it, MAX_MEDIA_BYTES) }
            ?: throw ProjectAccessException("Cannot read: $relPath")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        val srcW = bounds.outWidth
        val srcH = bounds.outHeight
        require(srcW > 0 && srcH > 0) { "Cannot decode image: $relPath" }
        val limit = maxEdge.coerceIn(256, 1536)
        var sample = 1
        while (maxOf(srcW, srcH) / sample > limit * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }
        ) ?: throw ProjectAccessException("Cannot decode image: $relPath")
        val scale = minOf(1f, limit.toFloat() / maxOf(decoded.width, decoded.height))
        val targetW = maxOf(1, (decoded.width * scale).toInt())
        val targetH = maxOf(1, (decoded.height * scale).toInt())
        val scaled = if (targetW == decoded.width && targetH == decoded.height) {
            decoded
        } else {
            Bitmap.createScaledBitmap(decoded, targetW, targetH, true).also {
                if (it !== decoded) decoded.recycle()
            }
        }
        // Flatten onto white so transparent PNGs do not turn black as JPEG.
        val flat = Bitmap.createBitmap(scaled.width, scaled.height, Bitmap.Config.RGB_565)
        Canvas(flat).drawBitmap(scaled, 0f, 0f, null)
        if (flat !== scaled) scaled.recycle()
        val out = java.io.ByteArrayOutputStream()
        require(flat.compress(Bitmap.CompressFormat.JPEG, 82, out)) { "Cannot encode image: $relPath" }
        val encoded = out.toByteArray()
        val outW = flat.width
        val outH = flat.height
        flat.recycle()
        MediaData(
            mimeType = "image/jpeg",
            base64 = Base64.encodeToString(encoded, Base64.NO_WRAP),
            width = outW,
            height = outH,
            encodedBytes = encoded.size,
            originalBytes = doc.length(),
        )
    }

    private fun readLimited(input: java.io.InputStream, maxBytes: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            val allowed = minOf(n, maxBytes - total)
            if (allowed > 0) out.write(buffer, 0, allowed)
            total += n
            if (total >= maxBytes) break
        }
        return out.toByteArray()
    }

    suspend fun writeBytes(project: ProjectEntity, relPath: String, bytes: ByteArray) =
        withContext(Dispatchers.IO) {
            val (parent, name) = resolveParent(root(project), relPath)
            val doc = parent.findFile(name)
                ?: parent.createFile(mimeFor(name), name)
                ?: throw ProjectAccessException("Cannot create file: $relPath")
            context.contentResolver.openOutputStream(doc.uri)
                ?.use { it.write(bytes) }
                ?: throw ProjectAccessException("Cannot write: $relPath")
        }

    /** Writes large command output into the project's .mide/ directory. */
    suspend fun writeToolOutput(project: ProjectEntity, name: String, content: String): String {
        val rel = ".mide/$name"
        writeText(project, rel, content)
        return rel
    }

    companion object {
        private const val MAX_MEDIA_BYTES = 15 * 1024 * 1024
    }
}
