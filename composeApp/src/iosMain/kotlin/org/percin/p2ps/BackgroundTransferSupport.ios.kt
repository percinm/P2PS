package org.percin.p2ps

// iOS: Background task support requires UIKit + BackgroundTasks framework
// which needs macOS build environment. Stub for now.
actual object BackgroundTransferSupport {
    actual fun onTransferStart(fileName: String) = Unit
    actual fun onTransferProgress(fileName: String, progressPct: Int) = Unit
    actual fun onTransferComplete(fileName: String, success: Boolean) = Unit
}
