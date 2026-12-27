package org.percin.p2ps

actual object BackgroundTransferSupport {
    // Servis başlatma/güncelleme arka plandayken sistem tarafından reddedilebilir
    // (IllegalStateException / ForegroundServiceStartNotAllowedException). Transfer bundan etkilenmesin.
    private inline fun safely(block: () -> Unit) {
        try { block() } catch (_: Exception) { }
    }

    actual fun onTransferStart(fileName: String) =
        safely { TransferForegroundService.start(AppContext.instance, fileName) }

    actual fun onTransferProgress(fileName: String, progressPct: Int) =
        safely { TransferForegroundService.updateProgress(AppContext.instance, fileName, progressPct) }

    actual fun onTransferComplete(fileName: String, success: Boolean) =
        safely { TransferForegroundService.complete(AppContext.instance, fileName, success) }
}
