package org.percin.p2ps.transfer

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.toByteString
import okio.FileHandle
import okio.FileSystem
import okio.Path
import okio.buffer
import org.percin.p2ps.model.FileMetadata
import kotlin.time.TimeSource

/** Bir parça yazıldıktan sonra motorun UI'a neyi bildireceğini söyler. */
internal class WriteResult(
    val complete: Boolean,
    val receivedBytes: Long,
    val emitProgress: Boolean,
    val speedBytesPerSec: Long,
    val elapsedMs: Long
)

/** Parça doğrulaması başarısız (boyut / hash / numara). Gönderici yeniden deneyebilir. */
internal class ChunkRejectedException(message: String) : Exception(message)

/**
 * Tek bir dosyanın alıcı tarafı. Dosya tek bir [FileHandle] ile açık tutulur. Parçalar
 * [SYNC_BYTES] birikince (ya da kapanışta) toplu flush edilir ve ancak bundan SONRA `.p2p.meta`
 * dosyasına "indeks sha256" satırları eklenir; çökmede yalnızca son grup yeniden gönderilir.
 * Böylece uygulama çökse bile meta dosyasında yazılmamış parça bulunmaz; kalan şüpheyi
 * (son birkaç parça) açılışta hash ile yeniden doğrulayarak gideririz.
 *
 * Dosya bitene kadar [partPath] adıyla durur, [finish] ile [targetPath] adını alır.
 *
 * Meta biçimi:
 *   P2PMETA3 / fileId / totalSize / chunkSize / ardından "index hash" satırları
 */
internal class ReceiverSession(
    val sessionId: String,
    val metadata: FileMetadata,
    val targetPath: Path,
    private val fileSystem: FileSystem,
    /** Toplu aktarımın parçasıysa bağlı olduğu liste. */
    val batch: IncomingBatch? = null
) {
    val metaPath: Path = metaPathFor(targetPath)
    private val partPath: Path = partPathFor(targetPath)

    private val mutex = Mutex()
    private val order = ArrayList<Int>()
    private val hashes = HashMap<Int, String>()
    private var handle: FileHandle? = null

    /** Dosyaya yazılmış ama henüz flush edilip meta'ya eklenmemiş parçalar. */
    private val unsynced = ArrayList<Int>()
    private var unsyncedBytes = 0L

    private val clock = TimeSource.Monotonic.markNow()
    private var lastEmitMs = 0L
    private var lastEmitBytes = 0L

    private val lastActivityMs = MutableStateFlow(0L)

    /** Göndericiden istek geldi; boşta kalma sayacını sıfırlar. */
    fun touch() { lastActivityMs.value = clock.elapsedNow().inWholeMilliseconds }

    fun idleMs(): Long = clock.elapsedNow().inWholeMilliseconds - lastActivityMs.value

    var receivedBytes: Long = 0L
        private set

    suspend fun open() = mutex.withLock {
        val parent = targetPath.parent ?: throw IllegalStateException("Geçersiz hedef yol")
        fileSystem.createDirectories(parent)
        val legacy = loadMeta()
        // Önceki sürüm yarım dosyayı gerçek adıyla tutuyordu; geçici ada taşı.
        if (legacy && !fileSystem.exists(partPath) && fileSystem.exists(targetPath)) {
            fileSystem.atomicMove(targetPath, partPath)
            rewriteMeta()
        }
        val h = fileSystem.openReadWrite(partPath)
        handle = h
        try {
            if (hashes.isEmpty()) {
                h.resize(0)            // yeni transfer: eski artıkları at
                writeFreshMeta()
            } else {
                verifyTail(h)
            }
        } catch (e: Exception) {
            closeInternal()       // oturum kayıt edilmeyecek; tutamacı sızdırma
            throw e
        }
        receivedBytes = order.sumOf { chunkLengthFor(it, metadata.totalSize, metadata.chunkSize).toLong() }
        lastEmitBytes = receivedBytes
    }

    suspend fun snapshot(): List<Int> = mutex.withLock { hashes.keys.sorted() }

    suspend fun isComplete(): Boolean = mutex.withLock { hashes.size == metadata.totalChunks }

    suspend fun write(index: Int, data: ByteArray, sha256: String?): WriteResult {
        // Doğrulama kilidin dışında: paralel gelen parçaların hash'i aynı anda hesaplanabilsin.
        if (index < 0 || index >= metadata.totalChunks) {
            throw ChunkRejectedException("Geçersiz parça numarası: $index")
        }
        val expected = chunkLengthFor(index, metadata.totalSize, metadata.chunkSize)
        if (data.size != expected) {
            throw ChunkRejectedException("Parça $index boyutu hatalı (${data.size} != $expected)")
        }
        val actual = data.toByteString().sha256().hex()
        if (sha256 == null || !sha256.equals(actual, ignoreCase = true)) {
            throw ChunkRejectedException("Parça $index bozuk geldi (hash uyuşmuyor)")
        }
        return mutex.withLock { store(index, data, actual) }
    }

    private fun store(index: Int, data: ByteArray, actual: String): WriteResult {
        val h = handle ?: throw IllegalStateException("Oturum kapalı")
        if (!hashes.containsKey(index)) {
            h.write(index.toLong() * metadata.chunkSize, data, 0, data.size)
            hashes[index] = actual
            order.add(index)
            receivedBytes += data.size
            unsynced.add(index)
            unsyncedBytes += data.size
        }

        val complete = hashes.size == metadata.totalChunks
        if (complete || unsyncedBytes >= SYNC_BYTES) sync(h)
        val now = clock.elapsedNow().inWholeMilliseconds
        var emit = complete
        var speed = 0L
        if (!complete && now - lastEmitMs >= 250) {
            val dt = now - lastEmitMs
            speed = if (dt > 0) (receivedBytes - lastEmitBytes) * 1000L / dt else 0L
            lastEmitMs = now
            lastEmitBytes = receivedBytes
            emit = true
        }
        return WriteResult(complete, receivedBytes, emit, speed, now)
    }

    suspend fun close() = mutex.withLock { closeInternal() }

    /** Bütün parçalar geldi: dosyaya gerçek adını verir. Hata olursa meta kalır, yeniden denenebilir. */
    suspend fun finish(): Path = mutex.withLock {
        handle?.let { sync(it) }
        closeInternal()
        val name = freeName(targetPath) { !fileSystem.exists(it) }   // bu arada aynı adda dosya oluşmuş olabilir
        fileSystem.atomicMove(partPath, name)
        try { fileSystem.delete(metaPath) } catch (_: Exception) { }
        name
    }

    /** Uygulama kapanırken kilit beklemeden kapatır. */
    fun closeNow() = closeInternal()

    /** Sıra önemli: önce veri diske, sonra meta. */
    private fun sync(h: FileHandle) {
        if (unsynced.isEmpty()) return
        h.flush()
        appendMeta(unsynced)
        unsynced.clear()
        unsyncedBytes = 0L
    }

    private fun closeInternal() {
        try { handle?.let { sync(it) } } catch (_: Exception) { }
        try { handle?.close() } catch (_: Exception) { }
        handle = null
    }

    // ── meta dosyası ─────────────────────────────────────────────────────────
    private fun header() = PartialMeta(metadata.id, metadata.totalSize, metadata.chunkSize).header()

    private fun writeFreshMeta() {
        fileSystem.write(metaPath) { writeUtf8(header()) }
    }

    private fun rewriteMeta() {
        fileSystem.write(metaPath) {
            writeUtf8(header())
            for (i in order) writeUtf8("$i ${hashes[i]}\n")
        }
    }

    private fun appendMeta(indices: List<Int>) {
        val buffered = fileSystem.appendingSink(metaPath).buffer()
        try {
            for (i in indices) buffered.writeUtf8("$i ${hashes[i]}\n")
        } finally {
            buffered.close()
        }
    }

    /** Aynı dosyanın kaydı varsa yükler. Kayıt önceki sürümdense true döner. */
    private fun loadMeta(): Boolean {
        val meta = PartialMeta.read(fileSystem, metaPath)?.takeIf { it.matches(metadata) } ?: return false
        hashes.putAll(meta.chunks)
        order.addAll(meta.chunks.keys)
        return meta.legacy
    }

    /** Son birkaç parçayı diskten okuyup hash'ini meta ile karşılaştırır; bozukları listeden düşer. */
    private fun verifyTail(h: FileHandle) {
        val size = h.size()
        var changed = false
        // Dosya silinmiş / kısalmışsa: sonu dosyanın dışında kalan kayıtlar kesinlikle eksiktir.
        val missing = order.filter { idx ->
            idx.toLong() * metadata.chunkSize + chunkLengthFor(idx, metadata.totalSize, metadata.chunkSize) > size
        }
        for (idx in missing) {
            hashes.remove(idx)
            order.remove(idx)
            changed = true
        }
        for (idx in order.takeLast(VERIFY_TAIL)) {
            val len = chunkLengthFor(idx, metadata.totalSize, metadata.chunkSize)
            val offset = idx.toLong() * metadata.chunkSize
            var ok = offset + len <= size
            if (ok) {
                val buf = ByteArray(len)
                ok = readFully(h, offset, buf) && buf.toByteString().sha256().hex() == hashes[idx]
            }
            if (!ok) {
                hashes.remove(idx)
                order.remove(idx)
                changed = true
            }
        }
        if (changed) rewriteMeta()
    }

    private fun readFully(h: FileHandle, offset: Long, buf: ByteArray): Boolean {
        var read = 0
        while (read < buf.size) {
            val n = h.read(offset + read, buf, read, buf.size - read)
            if (n <= 0) return false
            read += n
        }
        return true
    }

    companion object {
        private const val VERIFY_TAIL = 4

        /** Bundan küçük dosyaların, ani kapanmada geri kazanılacak kaydı zaten olmaz. */
        const val SYNC_BYTES = 4L * 1024 * 1024
    }
}

/** [base] uygunsa onu, değilse "ad (1).uzantı", "ad (2).uzantı"… içinden ilk uygunu döner. */
internal fun freeName(base: Path, isFree: (Path) -> Boolean): Path {
    if (isFree(base)) return base
    val dir = base.parent ?: return base
    val dot = base.name.lastIndexOf('.')
    val stem = if (dot > 0) base.name.substring(0, dot) else base.name
    val ext = if (dot > 0) base.name.substring(dot) else ""
    for (i in 1..999) {
        val candidate = dir / "$stem ($i)$ext"
        if (isFree(candidate)) return candidate
    }
    throw IllegalStateException("Uygun dosya adı bulunamadı")
}
