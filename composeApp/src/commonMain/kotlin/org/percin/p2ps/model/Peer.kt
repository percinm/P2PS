package org.percin.p2ps.model

import kotlinx.serialization.Serializable

@Serializable
data class Peer(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val platform: String,
    val isOnline: Boolean = true
) {
    val baseUrl: String get() = "http://$host:$port"
}

@Serializable
data class PeerAnnounce(
    val id: String,
    val name: String,
    val platform: String,
    val port: Int
)

/** `/ping` yanıtı — hem canlılık kontrolü hem de IP ile elle cihaz eklemek için kullanılır. */
@Serializable
data class PingResponse(
    val status: String = "ok",
    val id: String,
    val name: String = "",
    val platform: String = "",
    val port: Int = 0
)

@Serializable
data class FileMetadata(
    /** İçerikten türetilen parmak izi (ad + boyut + 3 örnek blok). Devam etme bununla eşleşir. */
    val id: String,
    val name: String,
    val totalSize: Long,
    val chunkSize: Long,
    val totalChunks: Int,
    val mimeType: String
)

@Serializable
data class TransferStartRequest(
    val requesterId: String,
    val fileMetadata: FileMetadata,
    /** Alıcının `/batch/start` yanıtında verdiği kimlik; tek dosyada null. */
    val batchId: String? = null,
    val relativePath: String? = null,
    /** Eşleştirme kodu ayarlıysa SHA-256(kod|requesterId|fileId); yalnızca şifreli kanalda gönderilir. */
    val auth: String? = null,
    /** Gönderici hızlı doğrudan bağlantı isteyecek; onay ekranı bunu da sorar. */
    val direct: Boolean = false
)

@Serializable
data class TransferStartResponse(
    val sessionId: String,
    val accepted: Boolean,
    val reason: String? = null,
    val receivedChunks: List<Int> = emptyList()
)

/** Toplu aktarımdaki bir dosya: indirme klasörüne göre yolu ve boyutu. */
@Serializable
data class BatchEntry(val path: String, val size: Long)

/** Birden çok dosya / klasör için tek onay isteği. */
@Serializable
data class BatchStartRequest(
    val requesterId: String,
    val files: List<BatchEntry>,
    /** Eşleştirme kodu ayarlıysa SHA-256(kod|requesterId|liste özeti); yalnızca şifreli kanalda gönderilir. */
    val auth: String? = null,
    val direct: Boolean = false
)

@Serializable
data class BatchStartResponse(
    val batchId: String,
    val accepted: Boolean,
    val reason: String? = null
)

@Serializable
data class ChunkAck(
    val chunkIndex: Int,
    val success: Boolean,
    val errorMessage: String? = null,
    /** true ise yeniden denemenin anlamı yok (oturum kapandı / iptal edildi / disk hatası). */
    val fatal: Boolean = false
)

/** Geçici ağa katılan cihazın `/direct/arrived` bildirimi. */
@Serializable
data class DirectArrival(val token: String)
