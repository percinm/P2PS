package org.percin.p2ps.transfer

import kotlinx.serialization.Serializable
import org.percin.p2ps.network.sharedJson
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.settings.SettingsManager

/**
 * Bitmemiş giden transfer. Aktarım başlarken yazılır, bitince silinir; uygulama nasıl kapanırsa kapansın kalır.
 * Kullanıcı "Devam et" dediğinde dosya ve cihaz geri seçilir; dosya parmak izi aynı
 * olduğundan alıcı kaldığı parçadan devam eder.
 */
@Serializable
data class PendingTransfer(
    val fileId: String,
    val peerId: String,
    val peerName: String,
    val name: String,
    val size: Long,
    val mimeType: String,
    val absolutePath: String = "",
    val uri: String? = null,
    val relativePath: String? = null,
    // Toplu aktarım: klasör adresi ya da dosyalar (gidenlerin günlüğü [SentLog] içinde)
    val folder: String? = null,
    val files: List<PickedFile>? = null,
    /** Yaklaşık giden bayt; yalnızca ekranda gösterilir. */
    val sentBytes: Long = 0L,
    /** Şifreli başlayan aktarım şifresiz sürdürülmez. */
    val encrypted: Boolean = false
) {
    val isBatch: Boolean get() = folder != null || files != null

    fun toPickedFile() = PickedFile(
        name = name,
        size = size,
        mimeType = mimeType,
        absolutePath = absolutePath,
        uri = uri,
        relativePath = relativePath
    )
}

/** [SettingsManager] üzerinde JSON olarak tutulan kısa bir liste (en fazla [MAX] kayıt). */
class PendingTransferStore(private val settings: SettingsManager) {

    fun all(): List<PendingTransfer> {
        val raw = settings.getPendingTransfersJson() ?: return emptyList()
        val sent = sentMap()
        return runCatching { sharedJson.decodeFromString<List<PendingTransfer>>(raw) }
            .getOrDefault(emptyList())
            .map { it.copy(sentBytes = sent[sentKey(it.fileId, it.peerId)] ?: it.sentBytes) }
    }

    private fun sentKey(fileId: String, peerId: String) = "$fileId|$peerId"

    private fun sentMap(): Map<String, Long> =
        runCatching { sharedJson.decodeFromString<Map<String, Long>>(settings.getPendingSentJson() ?: "{}") }
            .getOrDefault(emptyMap())

    fun find(fileId: String, peerId: String): PendingTransfer? = all().firstOrNull { it.isFor(fileId, peerId) }

    fun add(item: PendingTransfer) {
        val list = (listOf(item) + all().filterNot { it.isFor(item.fileId, item.peerId) })
            .take(MAX)
        save(list)
    }

    /**
     * Kayıt hâlâ listedeyse giden baytı günceller. Aktarım boyunca birkaç saniyede bir çağrılır; binlerce
     * dosyalık listeyi okuyup yeniden yazmaz.
     */
    fun updateSent(fileId: String, peerId: String, bytes: Long) {
        val key = sentKey(fileId, peerId)
        val sent = sentMap()
        if (key in sent) settings.setPendingSentJson(sharedJson.encodeToString(sent + (key to bytes)))
    }

    fun remove(fileId: String, peerId: String) {
        save(all().filterNot { it.isFor(fileId, peerId) })
    }

    private fun PendingTransfer.isFor(fileId: String, peerId: String) = this.fileId == fileId && this.peerId == peerId

    private fun save(list: List<PendingTransfer>) {
        settings.setPendingTransfersJson(sharedJson.encodeToString(list))
        settings.setPendingSentJson(sharedJson.encodeToString(list.associate { sentKey(it.fileId, it.peerId) to it.sentBytes }))
    }

    private companion object {
        const val MAX = 15
    }
}
