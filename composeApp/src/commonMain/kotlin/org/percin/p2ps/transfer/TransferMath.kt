package org.percin.p2ps.transfer

import okio.ByteString.Companion.encodeUtf8
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.model.BatchEntry
import org.percin.p2ps.model.FileMetadata
import org.percin.p2ps.model.TransferStartRequest

fun chunkCountFor(totalSize: Long, chunkSize: Long): Int =
    if (totalSize <= 0L || chunkSize <= 0L) 0 else ((totalSize + chunkSize - 1) / chunkSize).toInt()

/** [index] numaralı parçanın bayt uzunluğu (son parça kısa olabilir). */
fun chunkLengthFor(index: Int, totalSize: Long, chunkSize: Long): Int {
    val offset = index.toLong() * chunkSize
    return minOf(chunkSize, totalSize - offset).toInt()
}

/** Alıcı tarafında gelen metadata'yı doğrular. Sorun yoksa null, varsa açıklama döner. */
fun validateMetadata(m: FileMetadata): String? = when {
    m.id.isBlank() || m.id.length > 128 || !m.id.all { it.isLetterOrDigit() } -> "Geçersiz dosya kimliği"
    m.chunkSize !in P2PConfig.MIN_CHUNK_SIZE..P2PConfig.MAX_CHUNK_SIZE -> "Geçersiz parça boyutu"
    m.totalSize < 0L || m.totalSize > P2PConfig.MAX_FILE_SIZE -> "Geçersiz dosya boyutu"
    m.totalChunks != chunkCountFor(m.totalSize, m.chunkSize) -> "Parça sayısı dosya boyutuyla uyuşmuyor"
    else -> null
}

/** Eşleştirme kodundan gönderici/alıcı arasında doğrulanan jeton üretir. */
fun pairingAuthToken(code: String, requesterId: String, fileId: String): String =
    "$code|$requesterId|$fileId".encodeUtf8().sha256().hex()

/** Dosya listesinin özeti: jetonu listeye bağlar, yarım kalan listenin değişip değişmediğini gösterir. */
fun manifestHash(files: List<BatchEntry>): String =
    files.joinToString("\n") { "${it.size}|${it.path}" }.encodeUtf8().sha256().hex()

/**
 * Dosyanın indirme klasörüne göre kaydedileceği yol; güvensizse null. Onay diyaloğu da bunu
 * göstermeli: kullanıcı, diske yazılacak addan farklı bir adı onaylamamalı.
 */
fun TransferStartRequest.savedPath(): String? =
    PathSanitizer.safeRelativePath(fileMetadata.name, relativePath)

/** Karşı taraftan gelen dosya adı / göreli yolu güvenli hale getirir. */
object PathSanitizer {
    private val forbidden = setOf('<', '>', ':', '"', '|', '?', '*')

    /** Yazı yönünü değiştiren / görünmez karakterler: uzantıyı farklı gösterebilir ("gpj.exe" hilesi). */
    private fun isDeceptive(ch: Char): Boolean =
        ch.code in 0x7F..0x9F || ch.code == 0x061C || ch.code in 0x200B..0x200F ||
            ch.code in 0x2028..0x202E || ch.code in 0x2060..0x206F || ch.code == 0xFEFF ||
            ch.code == 0x00AD || ch.code == 0x034F || ch.code in 0x115F..0x1160 || ch.code in 0x17B4..0x17B5 ||
            ch.code in 0x180B..0x180F || ch.code == 0x3164 || ch.code == 0xFFA0 || ch.code in 0xFFF0..0xFFFB

    /**
     * Uygulamanın kendi yardımcı dosyalarının uzantıları. Karşı taraf bu adla dosya bırakabilseydi sahte bir
     * "yarım kaldı" kaydıyla var olan bir dosyanın üzerine yazdırabilirdi.
     */
    private val reservedSuffixes = listOf(META_SUFFIX, PART_SUFFIX)

    /**
     * Windows'un aygıt saydığı adlar (uzantılısı da: `nul.txt`) ve klasörün görünümünü ya da sürücünün açılışını
     * değiştiren sistem dosyaları. Dosya sonradan Windows'a taşınabileceği için her platformda geçerlidir.
     */
    private val deviceNames = Regex("(con|prn|aux|nul|conin\\$|conout\\$|(com|lpt)[0-9¹²³]) *(\\..*)?", RegexOption.IGNORE_CASE)
    private val systemFiles = setOf("desktop.ini", "autorun.inf")
    private fun isReserved(name: String) = deviceNames.matches(name) || name.lowercase() in systemFiles

    /** Karşı cihazın bildirdiği adı ekranda gösterilebilir hale getirir. */
    fun displayName(raw: String): String =
        raw.filterNot { it.code < 32 || isDeceptive(it) }.trim().take(64).ifEmpty { "Adsız cihaz" }

    private fun cleanSegment(raw: String): String? {
        val s = raw.trim()
        if (s.isEmpty() || s.all { it == '.' }) return null
        val replaced = buildString {
            for (ch in s) append(if (ch.code < 32 || ch in forbidden || isDeceptive(ch)) '_' else ch)
        }
        val name = replaced.trimEnd('.', ' ').ifEmpty { return null }
        val safe = if (isReserved(name)) "_$name" else name
        return if (reservedSuffixes.any { safe.endsWith(it, ignoreCase = true) }) safe + "_" else safe
    }

    /**
     * Mutlak yolları, `..` parçalarını ve geçersiz karakterleri reddeder / temizler.
     * Sonuç her zaman '/' ayracıyla, indirme klasörüne göre göreli bir yoldur; güvensizse null.
     */
    fun safeRelativePath(name: String, relativePath: String?): String? {
        val raw = (relativePath?.takeIf { it.isNotBlank() } ?: name).replace('\\', '/')
        if (raw.startsWith("/")) return null
        val parts = raw.split('/').filter { it.isNotEmpty() }
        if (parts.isEmpty()) return null
        val cleaned = ArrayList<String>(parts.size)
        for (p in parts) cleaned.add(cleanSegment(p) ?: return null)
        return cleaned.joinToString("/")
    }
}
