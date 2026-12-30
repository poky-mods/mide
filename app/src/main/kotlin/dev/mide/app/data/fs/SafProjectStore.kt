package dev.mide.app.data.fs

import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SafProjectStore @Inject constructor(
    private val context: Context,
) {
    private val resolver: ContentResolver = context.contentResolver

    fun takePermission(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        val granted = resolver.persistedUriPermissions.any {
            it.uri == uri && it.isReadPermission && it.isWritePermission
        }
        if (!granted) resolver.takePersistableUriPermission(uri, flags)
    }

    fun releasePermission(uri: Uri) {
        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        runCatching { resolver.releasePersistableUriPermission(uri, flags) }
    }

    fun persistedTreeUris(): List<Uri> = resolver.persistedUriPermissions
        .filter { it.isReadPermission && it.isWritePermission }
        .map { it.uri }

    fun hasAccess(uri: Uri): Boolean =
        persistedTreeUris().contains(uri) &&
            (DocumentFile.fromTreeUri(context, uri)?.exists() ?: false)

    fun displayName(uri: Uri): String =
        DocumentFile.fromTreeUri(context, uri)?.name ?: uri.lastPathSegment ?: "Project"

    fun treeRoot(uri: Uri): DocumentFile? = DocumentFile.fromTreeUri(context, uri)
}
