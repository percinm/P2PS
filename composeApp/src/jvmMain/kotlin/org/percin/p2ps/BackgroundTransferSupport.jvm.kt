package org.percin.p2ps

// Desktop: transfers run on the JVM which stays alive regardless of screen state.
// No special handling needed.
actual object BackgroundTransferSupport {
    actual fun onTransferStart(fileName: String) = Unit
    actual fun onTransferProgress(fileName: String, progressPct: Int) = Unit
    actual fun onTransferComplete(fileName: String, success: Boolean) = Unit
}
