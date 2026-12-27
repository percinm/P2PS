package org.percin.p2ps.picker

import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import org.percin.p2ps.P2PConfig

object DirectoryScanner {
    private const val MAX_DEPTH = 64

    /** Sınır aşılınca tarama durur; liste sınırdan uzun olduğu için gönderme reddedilir. */
    fun scan(folderPath: String, fileSystem: FileSystem = FileSystem.SYSTEM): FolderScan {
        val root = folderPath.toPath()
        val name = root.name.ifEmpty { "Klasör" }
        val files = mutableListOf<PickedFile>()
        var unreadable = 0

        fun walk(dir: Path, relative: String, depth: Int) {
            val children = try {
                fileSystem.list(dir)   // ada göre sıralı gelir
            } catch (e: IOException) {
                if (depth == 0) throw e
                unreadable++
                return
            }
            for (child in children) {
                if (files.size > P2PConfig.MAX_BATCH_FILES) return
                val meta = fileSystem.metadataOrNull(child) ?: continue
                if (meta.symlinkTarget != null) continue   // klasör dışına çıkma, döngüye girme
                val path = "$relative/${child.name}"
                if (meta.isDirectory) {
                    if (depth < MAX_DEPTH) walk(child, path, depth + 1) else unreadable++
                } else if (meta.isRegularFile) {
                    files.add(PickedFile(child.name, meta.size ?: 0L, "application/octet-stream", child.toString(), relativePath = path, modifiedAt = meta.lastModifiedAtMillis ?: 0L))
                }
            }
        }

        walk(root, name, 0)
        return FolderScan(name, files, unreadable)
    }
}
