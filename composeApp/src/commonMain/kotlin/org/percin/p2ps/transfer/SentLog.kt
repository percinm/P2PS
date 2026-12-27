package org.percin.p2ps.transfer

import okio.ByteString.Companion.encodeUtf8
import okio.FileSystem
import okio.Path
import okio.buffer
import org.percin.p2ps.picker.PickedFile

/** Dosyanın yeri, boyutu ve değişme zamanı: biri farklıysa dosya yeniden gönderilir. */
internal fun PickedFile.fingerprint(): String =
    "${uri ?: absolutePath}|$relativePath|$size|$modifiedAt".encodeUtf8().sha256().hex().take(24)

/**
 * Yarım kalan toplu aktarımlarda giden dosyaların günlüğü. Her dosya bitince bir satır eklenir; böylece
 * uygulama aniden kapansa da hangi dosyaların gittiği bilinir. Yazılamazsa transfer etkilenmez.
 */
class SentLog(private val dir: Path, private val fs: FileSystem = FileSystem.SYSTEM) {
    private fun pathOf(key: String, peerId: String) =
        dir / "sent-${"$key|$peerId".encodeUtf8().sha256().hex().take(32)}.log"

    fun read(key: String, peerId: String): Set<String> = try {
        val path = pathOf(key, peerId)
        if (fs.exists(path)) fs.read(path) { readUtf8() }.lineSequence().filter { it.length == 24 }.toSet() else emptySet()
    } catch (_: Exception) { emptySet() }

    fun add(key: String, peerId: String, files: List<PickedFile>) {
        if (files.isEmpty()) return
        try {
            fs.createDirectories(dir)
            val sink = fs.appendingSink(pathOf(key, peerId)).buffer()
            try { for (f in files) sink.writeUtf8(f.fingerprint() + "\n") } finally { sink.close() }
        } catch (_: Exception) { }
    }

    fun delete(key: String, peerId: String) {
        try { fs.delete(pathOf(key, peerId)) } catch (_: Exception) { }
    }

    /** Listeden düşmüş aktarımların günlüklerini siler. */
    fun keepOnly(items: List<PendingTransfer>) {
        val used = items.map { pathOf(it.fileId, it.peerId) }.toSet()
        for (p in fs.listOrNull(dir).orEmpty()) {
            if (p.name.startsWith("sent-") && p.name.endsWith(".log") && p !in used) try { fs.delete(p) } catch (_: Exception) { }
        }
    }
}
