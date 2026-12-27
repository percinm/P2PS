package org.percin.p2ps.picker

import androidx.compose.runtime.Composable
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

@Composable
actual fun rememberSendFolderPicker(onPicked: (String) -> Unit): (() -> Unit)? = {
    SwingUtilities.invokeLater {
        val chooser = directoryChooser("Gönderilecek Klasörü Seç")
        if (chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION) onPicked(chooser.selectedFile.absolutePath)
    }
}

actual fun scanFolder(ref: String): FolderScan = DirectoryScanner.scan(ref)
