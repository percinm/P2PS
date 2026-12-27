package org.percin.p2ps.picker

import androidx.compose.runtime.Composable
import kotlinx.serialization.Serializable
import org.percin.p2ps.model.BatchEntry

/** Kullanıcının seçtiği dosya; platformun dosya türlerinden bağımsızdır. */
@Serializable
data class PickedFile(
    val name: String,
    val size: Long,
    val mimeType: String,
    val absolutePath: String,   // masaüstü / iOS: Okio doğrudan okur
    val uri: String? = null,    // Android: ContentResolver okur
    val relativePath: String? = null, // klasör gönderiminde "Klasör/alt/dosya"
    val modifiedAt: Long = 0L   // bilinmiyorsa 0
)

/** Alıcıya bildirilen yol ve boyut. */
fun PickedFile.toBatchEntry() = BatchEntry(relativePath ?: name, size)

/** Sistem dosya seçicisini açan işlev; birden çok dosya seçilebilir. Vazgeçilirse boş liste gelir. */
@Composable
expect fun rememberFilePicker(onPicked: (List<PickedFile>) -> Unit): () -> Unit
