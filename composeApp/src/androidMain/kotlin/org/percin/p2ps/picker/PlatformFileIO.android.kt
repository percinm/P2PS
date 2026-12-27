package org.percin.p2ps.picker

import android.net.Uri
import okio.Source
import okio.source
import org.percin.p2ps.AppContext
import java.io.FileInputStream

actual fun openFileSource(file: PickedFile, offset: Long): Source {
    val uri = file.uri ?: return openPathSource(file, offset)
    val pfd = AppContext.instance.contentResolver.openFileDescriptor(Uri.parse(uri), "r")
        ?: throw Exception("URI okunamadı: $uri")
    val fis = FileInputStream(pfd.fileDescriptor)
    fis.channel.position(offset)
    val source = fis.source()
    return object : Source by source {
        override fun close() {
            source.close()
            fis.close()
            pfd.close()
        }
    }
}

actual fun refreshPickedFile(file: PickedFile): PickedFile {
    val fresh = queryFile(Uri.parse(file.uri ?: return file)) ?: return file
    return file.copy(size = fresh.size, modifiedAt = fresh.modifiedAt)
}
