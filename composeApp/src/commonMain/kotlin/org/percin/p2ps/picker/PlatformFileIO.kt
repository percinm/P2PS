package org.percin.p2ps.picker

import okio.FileSystem
import okio.Path.Companion.toPath
import okio.Source

expect fun openFileSource(file: PickedFile, offset: Long): Source

/** Boyutu ve değişme zamanını diskten yeniler ("Devam et"te dosya değişmiş olabilir). Okunamazsa aynısını döner. */
expect fun refreshPickedFile(file: PickedFile): PickedFile

/** [PickedFile.absolutePath] ile okunan dosyalar için ortak uygulama. */
internal fun openPathSource(file: PickedFile, offset: Long): Source {
    val handle = FileSystem.SYSTEM.openReadOnly(file.absolutePath.toPath())
    val source = handle.source(offset)
    return object : Source by source {
        override fun close() {   // tutamaç da kaynakla birlikte kapansın
            source.close()
            handle.close()
        }
    }
}

internal fun refreshFromPath(file: PickedFile): PickedFile {
    val meta = try { FileSystem.SYSTEM.metadataOrNull(file.absolutePath.toPath()) } catch (_: Exception) { null } ?: return file
    return file.copy(size = meta.size ?: file.size, modifiedAt = meta.lastModifiedAtMillis ?: 0L)
}
