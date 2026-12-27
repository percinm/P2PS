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
    val sentBytes: Long = 0L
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
        return runCatching { sharedJson.decodeFromString<List<PendingTransfer>>(raw) }
            .getOrDefault(emptyList())
    }

    fun find(fileId: String, peerId: String): PendingTransfer? = all().firstOrNull { it.isFor(fileId, peerId) }

    fun add(item: PendingTransfer) {
        val list = (listOf(item) + all().filterNot { it.isFor(item.fileId, item.peerId) })
            .take(MAX)
        save(list)
    }

    /** Kayıt hâlâ listedeyse giden baytı günceller. */
    fun updateSent(fileId: String, peerId: String, bytes: Long) {
        if (find(fileId, peerId) == null) return
        save(all().map { if (it.isFor(fileId, peerId)) it.copy(sentBytes = bytes) else it })
    }

    fun remove(fileId: String, peerId: String) {
        save(all().filterNot { it.isFor(fileId, peerId) })
    }

    private fun PendingTransfer.isFor(fileId: String, peerId: String) = this.fileId == fileId && this.peerId == peerId

    private fun save(list: List<PendingTransfer>) {
        settings.setPendingTransfersJson(sharedJson.encodeToString(list))
    }

    private companion object {
        const val MAX = 15
    }
}
