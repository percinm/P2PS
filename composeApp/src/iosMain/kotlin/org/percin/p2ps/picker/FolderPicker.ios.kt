package org.percin.p2ps.picker

import androidx.compose.runtime.Composable

/** iOS'ta henüz desteklenmiyor. */
@Composable
actual fun rememberFolderPicker(onPicked: (String?) -> Unit): () -> Unit = { onPicked(null) }
