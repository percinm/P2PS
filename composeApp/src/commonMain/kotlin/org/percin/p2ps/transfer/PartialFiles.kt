package org.percin.p2ps.transfer

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import org.percin.p2ps.model.FileMetadata
import org.percin.p2ps.network.sharedJson

internal const val META_SUFFIX = ".p2p.meta"
internal const val PART_SUFFIX = ".p2ppart"

internal fun metaPathFor(target: Path): Path = target.parent!! / (target.name + META_SUFFIX)

/** Dosya tamamlanana kadar bu adla durur; gerçek adını ancak bitince alır. */
internal fun partPathFor(target: Path): Path = target.parent!! / (target.name + PART_SUFFIX)

/** `.p2p.meta` içeriği: hangi dosyanın hangi parçaları diskte. */
internal class PartialMeta(
    val fileId: String, val totalSize: Long, val chunkSize: Long,
    val chunks: LinkedHashMap<Int, String> = LinkedHashMap(),
    /** Yarım dosyayı gerçek adıyla tutan önceki sürümden kalma (P2PMETA2). */
    val legacy: Boolean = false
) {
    val receivedBytes: Long get() = chunks.keys.sumOf { chunkLengthFor(it, totalSize, chunkSize).toLong() }
    val isComplete: Boolean get() = chunks.size == chunkCountFor(totalSize, chunkSize)

    fun matches(m: FileMetadata) = fileId == m.id && totalSize == m.totalSize && chunkSize == m.chunkSize

    fun header() = "P2PMETA3\n$fileId\n$totalSize\n$chunkSize\n"

    companion object {
        fun read(fs: FileSystem, path: Path): PartialMeta? = try {
            if (!fs.exists(path)) null else parse(fs.read(path) { readUtf8() })
        } catch (_: Exception) {
            null
        }

        private fun parse(text: String): PartialMeta? {
            val lines = text.split('\n')
            if (lines.size < 4 || (lines[0] != "P2PMETA3" && lines[0] != "P2PMETA2")) return null
            val total = lines[2].trim().toLongOrNull()?.takeIf { it >= 0 } ?: return null
            val chunk = lines[3].trim().toLongOrNull()?.takeIf { it > 0 } ?: return null
            val count = chunkCountFor(total, chunk)
            val chunks = LinkedHashMap<Int, String>()
            for (line in lines.drop(4)) {
                val parts = line.trim().split(' ')
                if (parts.size != 2) continue
                val idx = parts[0].toIntOrNull() ?: continue
                if (idx in 0 until count && idx !in chunks) chunks[idx] = parts[1]
            }
            return PartialMeta(lines[1], total, chunk, chunks, legacy = lines[0] == "P2PMETA2")
        }
    }
}

/** Alıcının ekranda gördüğü yarım dosya. */
data class PartialFile(val path: String, val name: String, val totalSize: Long, val receivedBytes: Long, val diskBytes: Long)

/**
 * Yarım alınan dosyaların yerlerini [file] içinde tutar (null ise yalnızca bellekte); böylece indirme
 * klasörünün tamamını taramak gerekmez. Kayıt yazılamazsa transfer etkilenmez.
 */
class PartialStore(private val file: Path?, private val fs: FileSystem = FileSystem.SYSTEM) {
    private val mutex = Mutex()
    private val paths: LinkedHashSet<String> by lazy {
        val saved = try {
            if (file == null || !fs.exists(file)) emptyList()
            else sharedJson.decodeFromString<List<String>>(fs.read(file) { readUtf8() })
        } catch (_: Exception) { emptyList() }
        LinkedHashSet(saved)
    }

    internal suspend fun add(target: Path) = mutex.withLock { if (paths.add(target.toString())) save() }

    internal suspend fun remove(target: Path) = mutex.withLock { if (paths.remove(target.toString())) save() }

    /**
     * Kayıtlı yarım dosyalar; ayrıca [downloadDir] içinde doğrudan duranlar (önceki sürümden ya da ani
     * kapanmadan kalmış olabilir). Artık var olmayanların kaydı silinir.
     */
    internal suspend fun list(downloadDir: Path?, isActive: (Path) -> Boolean): List<PartialFile> = mutex.withLock {
        val found = if (downloadDir == null) emptyList() else fs.listOrNull(downloadDir).orEmpty()
            .filter { it.name.endsWith(META_SUFFIX) }
            .map { (it.parent!! / it.name.removeSuffix(META_SUFFIX)).toString() }
        val before = paths.size
        val result = LinkedHashSet(paths + found).mapNotNull { p ->
            val target = p.toPath()
            if (isActive(target)) return@mapNotNull null
            describe(target).also { if (it == null) paths.remove(p) }
        }
        if (paths.size != before) save()
        result
    }

    private fun describe(target: Path): PartialFile? {
        val metaPath = metaPathFor(target)
        val meta = PartialMeta.read(fs, metaPath) ?: return null
        val part = partPathFor(target)
        val partial = when {
            fs.exists(part) -> part
            meta.legacy && !meta.isComplete && fs.exists(target) -> target
            else -> {   // dosya tamamlanmış ya da elle silinmiş, geriye yalnızca meta kalmış
                try { fs.delete(metaPath) } catch (_: Exception) { }
                return null
            }
        }
        return PartialFile(target.toString(), target.name, meta.totalSize, meta.receivedBytes, fs.metadataOrNull(partial)?.size ?: 0L)
    }

    /** Yarım dosyayı diskten siler. Yalnızca yanında geçerli meta kaydı olan, bitmemiş dosyaya dokunur. */
    internal suspend fun delete(target: Path) = mutex.withLock {
        if (describe(target) != null) {
            val part = partPathFor(target)
            fs.delete(if (fs.exists(part)) part else target)
            fs.delete(metaPathFor(target))
        }
        if (paths.remove(target.toString())) save()
    }

    private fun save() {
        if (file == null) return
        try {
            file.parent?.let { fs.createDirectories(it) }
            val tmp = file.parent!! / "${file.name}.tmp"
            fs.write(tmp) { writeUtf8(sharedJson.encodeToString(paths.toList())) }
            fs.atomicMove(tmp, file)
        } catch (_: Exception) { }
    }
}
