package org.percin.p2ps.picker

import androidx.compose.runtime.Composable

/** iOS'ta klasör seçimi güvenlik kapsamlı URL gerektirir; henüz desteklenmiyor (düğme gizlenir). */
@Composable
actual fun rememberSendFolderPicker(onPicked: (String) -> Unit): (() -> Unit)? = null

actual fun scanFolder(ref: String): FolderScan = DirectoryScanner.scan(ref)
