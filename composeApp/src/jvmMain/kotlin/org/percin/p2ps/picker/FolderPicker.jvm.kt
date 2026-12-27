package org.percin.p2ps.picker

import androidx.compose.runtime.Composable
import javax.swing.JFileChooser

internal fun directoryChooser(title: String) = JFileChooser().apply {
    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
    dialogTitle = title
    isAcceptAllFileFilterUsed = false
}

@Composable
actual fun rememberFolderPicker(onPicked: (String?) -> Unit): () -> Unit = {
    val chooser = directoryChooser("Varsayılan İndirme Klasörü Seç")
    val ok = chooser.showSaveDialog(null) == JFileChooser.APPROVE_OPTION
    onPicked(if (ok) chooser.selectedFile?.absolutePath else null)
}
