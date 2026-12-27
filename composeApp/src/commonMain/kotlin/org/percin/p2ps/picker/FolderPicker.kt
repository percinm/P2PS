package org.percin.p2ps.picker

import androidx.compose.runtime.Composable

/** Kayıt klasörü seçicisini açan işlev; vazgeçilirse null gelir. */
@Composable
expect fun rememberFolderPicker(onPicked: (String?) -> Unit): () -> Unit
