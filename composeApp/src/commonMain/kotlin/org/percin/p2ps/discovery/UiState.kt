package org.percin.p2ps.discovery

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Job
import org.percin.p2ps.model.Peer
import org.percin.p2ps.transfer.IncomingRequest
import org.percin.p2ps.transfer.Selection

internal const val CANCELLED_BY_USER = "Transferi siz iptal ettiniz."

/** Hata metninde "iptal" geçiyorsa transfer iptal edilmiştir. */
private fun failureStatus(error: String) =
    if (error.contains("iptal", ignoreCase = true)) "❌ İptal Edildi" else "❌ Hata"

@Stable
class SendUiState {
    var selectedPeer     by mutableStateOf<Peer?>(null)
    var transferStatus   by mutableStateOf("")
    var transferProgress by mutableStateOf(-1f)
    var transferSpeed    by mutableStateOf(0L)
    var isTransferring   by mutableStateOf(false)
    var selection        by mutableStateOf<Selection?>(null)
    var isScanning       by mutableStateOf(false)
    /** Kullanıcının bu gönderim için seçimi; [alwaysEncrypt] açıksa önemsizdir. */
    var encrypt          by mutableStateOf(false)
    var alwaysEncrypt    by mutableStateOf(false)
    /** Hızlı doğrudan bağlantı anahtarı; ayarlarda saklanır. */
    var direct           by mutableStateOf(false)
    /** Bu cihazda 5 ya da 6 GHz Wi-Fi bulunamadıysa false. */
    var directSupported  by mutableStateOf(true)
    /** Aktarım sürerken ağla ilgili bilgi. */
    var networkNotice    by mutableStateOf<String?>(null)
    // Toplu aktarımda: kaçıncı dosya, adı ve okunamadığı için atlananlar
    var fileIndex        by mutableStateOf(0)
    var currentFile      by mutableStateOf<String?>(null)
    var skippedFiles     by mutableStateOf<List<String>>(emptyList())
    var unreadableFolders by mutableStateOf(0)
    var errorDetail      by mutableStateOf<String?>(null)
    var showErrorDetail  by mutableStateOf(false)
    var sendJob: Job? = null
    var scanJob: Job? = null

    fun fail(error: String) {
        isTransferring = false
        transferSpeed = 0L
        transferProgress = -1f
        transferStatus = failureStatus(error)
        errorDetail = error
        showErrorDetail = true
    }
}

@Stable
class ReceiveUiState {
    var pendingRequest  by mutableStateOf<IncomingRequest?>(null)
    var activeFileName  by mutableStateOf<String?>(null)
    // Toplu aktarımda: kaçıncı dosya / toplam, o anki dosyanın adı
    var fileIndex       by mutableStateOf(0)
    var fileCount       by mutableStateOf(0)
    var currentFile     by mutableStateOf<String?>(null)
    var receiveProgress by mutableStateOf(-1f)
    var isReceiving     by mutableStateOf(false)
    var receiveStatus   by mutableStateOf("")
    var receiveSpeed    by mutableStateOf(0L)
    var activeSessionId by mutableStateOf<String?>(null)
    /** Aktarım geçici, hızlı ağdan geliyor. */
    var direct          by mutableStateOf(false)
    var errorDetail     by mutableStateOf<String?>(null)
    var showErrorDetail by mutableStateOf(false)

    fun fail(error: String) {
        isReceiving = false
        receiveSpeed = 0L
        receiveProgress = -1f
        receiveStatus = failureStatus(error)
        errorDetail = error
        showErrorDetail = true
    }

    fun reject() {
        isReceiving = false
        receiveProgress = -1f
        receiveStatus = "Reddedildi"
    }
}

/** Bu cihazın ekranda gösterilen bilgisi. [error]: sunucu başlatılamadıysa nedeni. */
data class SelfInfo(val name: String = "", val ip: String = "", val error: String? = null)
