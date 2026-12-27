package org.percin.p2ps.picker

import androidx.compose.runtime.Composable

/** Klasör taraması. [unreadable]: açılamadığı için atlanan alt klasör sayısı. */
class FolderScan(val name: String, val files: List<PickedFile>, val unreadable: Int = 0)

/**
 * Gönderilecek klasörü seçtirir; sonuç [scanFolder]'a verilecek adrestir (yol ya da Android tree URI).
 * Platform desteklemiyorsa null döner.
 */
@Composable
expect fun rememberSendFolderPicker(onPicked: (String) -> Unit): (() -> Unit)?

/** Klasördeki bütün dosyaları kararlı bir sırayla listeler. Klasör açılamazsa hata fırlatır. */
expect fun scanFolder(ref: String): FolderScan
