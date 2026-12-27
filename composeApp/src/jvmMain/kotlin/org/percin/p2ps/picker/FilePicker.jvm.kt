package org.percin.p2ps.picker

import androidx.compose.runtime.Composable
import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities

@Composable
actual fun rememberFilePicker(onPicked: (List<PickedFile>) -> Unit): () -> Unit = {
    // JFileChooser yalnızca Swing iş parçacığında açılabilir
    SwingUtilities.invokeLater {
        val chooser = JFileChooser().apply {
            dialogTitle = "Dosya Seç"
            isMultiSelectionEnabled = true
        }
        val ok = chooser.showOpenDialog(null) == JFileChooser.APPROVE_OPTION
        onPicked(if (ok) chooser.selectedFiles.filter { it.isFile }.map(::pickedFile) else emptyList())
    }
}

private fun pickedFile(file: File) = PickedFile(
    name = file.name,
    size = file.length(),
    mimeType = try {
        java.nio.file.Files.probeContentType(file.toPath())
    } catch (_: Exception) { null } ?: "application/octet-stream",
    absolutePath = file.absolutePath, modifiedAt = file.lastModified()
)
