package dev.mide.app.data.fs

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.DocumentsContract
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SAF tree URIs are content:// URIs, but JGit and Termux need a real java.io.File path.
 * This resolves local external-storage volumes only; cloud/virtual providers return null,
 * in which case the app stays in SAF-only mode (editor + agent file tools) and clearly
 * disables git/Termux instead of constructing a broken path.
 */
@Singleton
class PathResolver @Inject constructor(private val context: Context) {

    fun resolveTreePath(treeUri: Uri): String? = try {
        resolveDocumentId(DocumentsContract.getTreeDocumentId(treeUri))
    } catch (_: IllegalArgumentException) {
        null
    }

    /** Builds a SAF tree URI for a child directory created inside a picked parent tree. */
    fun childTreeUri(parentTreeUri: Uri, childName: String): Uri? = runCatching {
        val parentDocId = DocumentsContract.getTreeDocumentId(parentTreeUri)
        DocumentsContract.buildTreeDocumentUri(
            parentTreeUri.authority ?: "com.android.externalstorage.documents",
            "$parentDocId/$childName",
        )
    }.getOrNull()

    fun resolveDocumentId(docId: String?): String? {
        if (docId == null) return null
        if (docId.startsWith("raw:")) {
            return docId.removePrefix("raw:").takeIf { File(it).isDirectory }
        }
        val colon = docId.indexOf(':')
        if (colon < 0) return null
        val volume = docId.substring(0, colon)
        val relative = docId.substring(colon + 1)
        val root = volumeRoot(volume) ?: return null
        val candidate = File(root, relative)
        return if (candidate.isDirectory) candidate.absolutePath else null
    }

    private fun volumeRoot(volume: String): String? {
        if (volume.equals("primary", ignoreCase = true)) {
            return Environment.getExternalStorageDirectory().absolutePath
        }
        val sm = context.getSystemService(StorageManager::class.java)
        if (Build.VERSION.SDK_INT >= 31 && sm != null) {
            for (v in sm.storageVolumes) {
                val dir = v.directory?.absolutePath ?: continue
                if (!v.uuid.equals(volume, ignoreCase = true)) continue
                if (File(dir).isDirectory) return dir
            }
        } else if (Build.VERSION.SDK_INT == 30 && sm != null) {
            for (v in sm.storageVolumes) {
                val dir = runCatching {
                    val method = v.javaClass.getDeclaredMethod("getPath")
                    method.invoke(v) as? String
                }.getOrNull() ?: continue
                if (!v.uuid.equals(volume, ignoreCase = true)) continue
                if (File(dir).isDirectory) return dir
            }
        }
        return listOf("/storage/$volume", "/mnt/media_rw/$volume")
            .firstOrNull { File(it).isDirectory }
    }
}
