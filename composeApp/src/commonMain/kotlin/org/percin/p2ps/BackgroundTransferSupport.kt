package org.percin.p2ps

/**
 * Platform-specific support for keeping transfers alive in the background.
 * On Android: starts a Foreground Service + WAKE_LOCK.
 * On other platforms: no-op (desktop / iOS handle this differently).
 */
expect object BackgroundTransferSupport {
    /** Call when a transfer is about to start. */
    fun onTransferStart(fileName: String)

    /** Call periodically with progress 0..100. */
    fun onTransferProgress(fileName: String, progressPct: Int)

    /** Call when the transfer finishes (success or failure). */
    fun onTransferComplete(fileName: String, success: Boolean)
}
