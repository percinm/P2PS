package org.percin.p2ps.transfer

import okio.ByteString.Companion.encodeUtf8
import org.percin.p2ps.picker.PickedFile

/** Gönderilecek dosyalar: tek dosya, birkaç dosya ya da ([folder] doluysa) bir klasör. */
class Selection(
    val files: List<PickedFile>,
    val folder: String? = null,
    folderName: String? = null,
    /** "Devam et" ile geldiyse kaydın kimliği korunur. */
    private val savedKey: String? = null
) {
    /** Tek dosya eski protokolle gider; klasörde ise tek dosya bile yolunu korumalı. */
    val single: PickedFile? = files.singleOrNull()?.takeIf { folder == null }
    val title: String = folderName ?: single?.name ?: "${files.size} dosya"
    val totalSize: Long = files.sumOf { it.size }

    /** "Yarım kalanlar"daki kimlik. Tek dosyada kimlik dosya içeriğinden üretilir, burada null'dır. */
    val batchKey: String? by lazy {
        if (single != null) null
        else savedKey ?: (folder ?: files.joinToString("\n") { it.uri ?: it.absolutePath }).encodeUtf8().sha256().hex().take(32)
    }

    fun matches(item: PendingTransfer): Boolean =
        if (item.isBatch) item.fileId == batchKey else single != null && item.uri == single.uri && item.absolutePath == single.absolutePath
}
