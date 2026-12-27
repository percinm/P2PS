package org.percin.p2ps.picker

import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable

@Composable
actual fun rememberFolderPicker(onPicked: (String?) -> Unit): () -> Unit {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri: Uri? ->
        onPicked(uri?.let(::resolveTreeUriToAbsolutePath))
    }
    return { launcher.launch(null) }
}

/**
 * SAF (Storage Access Framework) URI'sini doğrudan mutlak (absolute) File yoluna çevirir.
 * Örn: content://com.android.externalstorage.documents/tree/primary%3ADownload%2FP2P
 * -> /tree/primary:Download/P2P -> /storage/emulated/0/Download/P2P
 */
private fun resolveTreeUriToAbsolutePath(uri: Uri): String? {
    val path = uri.path ?: return null
    val docId = path.removePrefix("/tree/")
    val parts = docId.split(":", limit = 2)
    if (parts.size != 2) return null

    val type = parts[0]
    val relativePath = parts[1]

    return if ("primary".equals(type, ignoreCase = true)) {
        Environment.getExternalStorageDirectory().absolutePath + "/" + relativePath
    } else {
        "/storage/$type/$relativePath"
    }
}
