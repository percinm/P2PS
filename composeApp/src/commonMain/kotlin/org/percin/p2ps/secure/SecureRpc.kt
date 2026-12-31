package org.percin.p2ps.secure

import kotlinx.serialization.Serializable
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.network.sharedJson

/** Kullanıcıya gösterilebilecek açıklaması olan şifreli bağlantı hatası. */
class SecureException(message: String) : Exception(message)

/**
 * Şifreli kanaldaki istek. Şifresiz protokolde adreste ve başlıklarda duran her şey (işlem, oturum, parça
 * numarası) burada taşınır; ağı dinleyen biri yalnızca mesaj boyutlarını görür.
 */
@Serializable
internal data class RpcHeader(val op: String, val id: String = "", val index: Int = 0, val sha: String? = null) {
    companion object {
        const val HELLO = "hello"
        const val PAIR = "pair"
        const val CONFIRM = "confirm"
        const val START = "start"
        const val BATCH = "batch"
        const val FINISH = "finish"
        const val CHUNK = "chunk"
        const val CANCEL = "cancel"

        /** Hız ölçümü: gövde atılır. */
        const val PROBE = "probe"
        const val DIRECT_CAPS = "direct-caps"
        const val DIRECT_HOST = "direct-host"
        const val DIRECT_JOIN = "direct-join"
        /** Gönderici, alıcının açtığı ağa ulaştı. */
        const val DIRECT_READY = "direct-ready"
        const val DIRECT_END = "direct-end"
    }
}

/** El sıkışmadan sonraki ilk mesaj. [trusted]: gönderici bu cihazı daha önce doğruladı mı? */
@Serializable
internal data class HelloRequest(val trusted: Boolean)

@Serializable
internal data class HelloReply(val paired: Boolean, val commitment: String = "")

internal object RpcFrame {
    const val ID_SIZE = 16
    private const val MAX_HEADER = 4096

    /** Şifreli gövdenin sınırı: en büyük parça + başlıklar. */
    const val MAX_PACKET = P2PConfig.MAX_CHUNK_SIZE + 8192

    fun request(header: RpcHeader, body: ByteArray): ByteArray {
        val h = sharedJson.encodeToString(header).encodeToByteArray()
        return byteArrayOf((h.size shr 8).toByte(), h.size.toByte()) + h + body
    }

    fun parseRequest(frame: ByteArray): Pair<RpcHeader, ByteArray> {
        require(frame.size >= 2) { "Geçersiz istek" }
        val size = ((frame[0].toInt() and 0xFF) shl 8) or (frame[1].toInt() and 0xFF)
        require(size <= MAX_HEADER && frame.size >= 2 + size) { "Geçersiz istek" }
        val header = sharedJson.decodeFromString<RpcHeader>(frame.decodeToString(2, 2 + size))
        return header to frame.copyOfRange(2 + size, frame.size)
    }

    fun ok(body: ByteArray) = byteArrayOf(1) + body
    fun error(message: String) = byteArrayOf(0) + message.encodeToByteArray()

    fun parseReply(frame: ByteArray): ByteArray {
        require(frame.isNotEmpty()) { "Boş yanıt" }
        val body = frame.copyOfRange(1, frame.size)
        return if (frame[0] == 1.toByte()) body else throw SecureException(body.decodeToString().take(300))
    }
}

internal inline fun <reified T> encodeJson(value: T): ByteArray = sharedJson.encodeToString(value).encodeToByteArray()
internal inline fun <reified T> decodeJson(bytes: ByteArray): T = sharedJson.decodeFromString(bytes.decodeToString())
