package org.percin.p2ps.picker

import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import org.percin.p2ps.AppContext
import org.percin.p2ps.P2PConfig
import java.io.IOException

@Composable
actual fun rememberSendFolderPicker(onPicked: (String) -> Unit): (() -> Unit)? {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        if (uri != null) {
            keepReadAccess(uri)
            onPicked(uri.toString())
        }
    }
    return { launcher.launch(null) }
}

private class Child(val id: String, val name: String, val mime: String, val size: Long, val modified: Long)

private val COLUMNS = arrayOf(
    Document.COLUMN_DOCUMENT_ID, Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE,
    Document.COLUMN_LAST_MODIFIED
)

private fun query(uri: Uri): List<Child> {
    val cursor = AppContext.instance.contentResolver.query(uri, COLUMNS, null, null, null)
        ?: throw IOException("Klasör okunamadı")
    return cursor.use {
        buildList {
            while (it.moveToNext()) {
                val id = it.getString(0) ?: continue
                val name = (it.getString(1) ?: "adsız").replace('/', '_')
                add(Child(id, name, it.getString(2) ?: "application/octet-stream", if (it.isNull(3)) -1L else it.getLong(3), if (it.isNull(4)) 0L else it.getLong(4)))
            }
        }
    }
}

/** Sistem klasör erişimiyle (SAF) tarar; "tüm dosyalara erişim" izni gerekmez. */
actual fun scanFolder(ref: String): FolderScan {
    val tree = Uri.parse(ref)
    val rootId = DocumentsContract.getTreeDocumentId(tree)
    val rootName = query(DocumentsContract.buildDocumentUriUsingTree(tree, rootId)).firstOrNull()?.name?.ifBlank { null } ?: "Klasör"
    val files = mutableListOf<PickedFile>()
    var unreadable = 0

    fun walk(docId: String, relative: String, depth: Int) {
        val children = try {
            query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)).sortedBy { it.name }
        } catch (e: Exception) {
            if (depth == 0) throw e
            unreadable++
            return
        }
        for (c in children) {
            if (files.size > P2PConfig.MAX_BATCH_FILES) return
            val path = "$relative/${c.name}"
            if (c.mime == Document.MIME_TYPE_DIR) {
                if (depth < 64) walk(c.id, path, depth + 1) else unreadable++
            } else {
                val uri = DocumentsContract.buildDocumentUriUsingTree(tree, c.id)
                files.add(PickedFile(c.name, if (c.size > 0) c.size else statSize(uri), c.mime, "", uri.toString(), path, c.modified))
            }
        }
    }

    walk(rootId, rootName, 0)
    return FolderScan(rootName, files, unreadable)
}
