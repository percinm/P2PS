package org.percin.p2ps.picker

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.percin.p2ps.AppContext

@Composable
actual fun rememberFilePicker(onPicked: (List<PickedFile>) -> Unit): () -> Unit {
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        scope.launch {
            val files = withContext(Dispatchers.IO) { uris.map(::pickedFile) }
            onPicked(files)
        }
    }
    return { launcher.launch(arrayOf("*/*")) }
}

/** Uygulama kapanıp açılsa da "yarım kalanlar"dan devam edebilmek için okuma iznini kalıcı yapar. */
internal fun keepReadAccess(uri: Uri) {
    try {
        AppContext.instance.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
    } catch (_: Exception) { /* sağlayıcı kalıcı izni desteklemiyor olabilir */ }
}

private fun pickedFile(uri: Uri): PickedFile {
    keepReadAccess(uri)
    return queryFile(uri) ?: PickedFile("unknown", statSize(uri), "application/octet-stream", absolutePath = "", uri = uri.toString())
}

/** Sağlayıcıdan ad, boyut ve değişme zamanını okur; bilgi alınamazsa null. */
internal fun queryFile(uri: Uri): PickedFile? = try {
    val cr = AppContext.instance.contentResolver
    cr.query(uri, null, null, null, null)?.use {
        if (!it.moveToFirst()) return@use null
        fun long(column: String): Long = it.getColumnIndex(column).let { i -> if (i >= 0) it.getLong(i) else 0L }
        val nameIdx = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
        val size = long(OpenableColumns.SIZE)
        PickedFile(
            name = (if (nameIdx >= 0) it.getString(nameIdx) else null) ?: "unknown",
            size = if (size > 0L) size else statSize(uri),
            mimeType = cr.getType(uri) ?: "application/octet-stream",
            absolutePath = "", uri = uri.toString(),
            modifiedAt = long(DocumentsContract.Document.COLUMN_LAST_MODIFIED)
        )
    }
} catch (_: Exception) { null }

/** Sağlayıcı boyutu bildirmediyse dosyanın kendisinden öğrenir; yoksa dosya boş gönderilirdi. */
internal fun statSize(uri: Uri): Long = try {
    AppContext.instance.contentResolver.openFileDescriptor(uri, "r")?.use { it.statSize.coerceAtLeast(0L) } ?: 0L
} catch (_: Exception) { 0L }
