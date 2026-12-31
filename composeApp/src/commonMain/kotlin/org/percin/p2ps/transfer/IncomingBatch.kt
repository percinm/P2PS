package org.percin.p2ps.transfer

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import org.percin.p2ps.model.BatchEntry
import kotlin.time.TimeSource

/** Kullanıcıya sorulan istek. [files] diske yazılacak gerçek yolları taşır. */
class IncomingRequest(
    val requesterId: String,
    val files: List<BatchEntry>,
    /** Gönderen cihaz doğrulandı ve dosyalar şifreli gelecek. */
    val encrypted: Boolean = false,
    /** Gönderici geçici, hızlı bir Wi-Fi'a geçmek istiyor. */
    val direct: Boolean = false,
    val answer: CompletableDeferred<Boolean> = CompletableDeferred()
) {
    /** Kullanıcının ağ değişikliğine izni; [answer]'dan önce ayarlanır. */
    var allowDirect: Boolean = direct
    val title: String = titleFor(files.map { it.path })
    val totalSize: Long = files.sumOf { it.size }
}

/** Tek dosyada adı, ortak klasörde klasör adı, diğer durumda "N dosya". */
fun titleFor(paths: List<String>): String {
    if (paths.size == 1) return paths[0]
    val folder = paths.firstOrNull()?.substringBefore('/', "") ?: ""
    return if (folder.isNotEmpty() && paths.all { it.startsWith("$folder/") }) folder else "${paths.size} dosya"
}

/**
 * Kullanıcının tek seferde onayladığı dosya listesi. Yalnızca listedeki yol ve boyutlar, birer kez
 * kabul edilir. Sayaçlar motorun oturum kilidi altında değiştirilir.
 */
internal class IncomingBatch(
    val id: String,
    val requesterId: String,
    val downloadDir: String,
    files: List<BatchEntry>,
    val encrypted: Boolean = false
) {
    val fileCount = files.size
    private val totalBytes = files.sumOf { it.size }
    private val remaining = HashMap<BatchEntry, Int>().apply { for (f in files) this[f] = (this[f] ?: 0) + 1 }

    /** Şu an alınan dosya; gönderici dosyaları sırayla yollar. */
    var session: ReceiverSession? = null

    /** [session]'ın listedeki karşılığı. */
    var current: BatchEntry? = null
        private set
    var doneFiles = 0
        private set
    private var doneBytes = 0L

    private val clock = TimeSource.Monotonic.markNow()
    private val lastActivityMs = MutableStateFlow(0L)
    private var emitMs = 0L
    private var emitBytes = 0L
    private var speed = 0L

    private fun now() = clock.elapsedNow().inWholeMilliseconds
    fun touch() { lastActivityMs.value = now() }
    fun idleMs(): Long = now() - lastActivityMs.value

    fun take(entry: BatchEntry): Boolean {
        val n = remaining[entry] ?: return false
        current = entry
        if (n == 1) remaining.remove(entry) else remaining[entry] = n - 1
        return true
    }

    /** Dosya bitti; listedeki son dosyaysa true döner. */
    fun fileDone(size: Long): Boolean {
        session = null
        doneFiles++
        doneBytes += size
        return doneFiles == fileCount
    }

    /** Toplam ilerleme; en fazla 250 ms'de bir üretilir. 1'e ancak [finished] ulaşır. */
    fun progress(currentBytes: Long, name: String): TransferState? {
        val now = now()
        val dt = now - emitMs
        if (dt < 250) return null
        val bytes = doneBytes + currentBytes
        speed = ((bytes - emitBytes) * 1000L / dt).coerceAtLeast(0L)
        emitMs = now
        emitBytes = bytes
        val p = if (totalBytes <= 0L) doneFiles.toFloat() / fileCount else bytes.toFloat() / totalBytes
        return TransferState(p.coerceIn(0f, 0.999f), speed, now, null, minOf(doneFiles + 1, fileCount), fileCount, name)
    }

    fun finished() = TransferState(1f, 0L, now(), null, doneFiles, fileCount)
}
