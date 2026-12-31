package org.percin.p2ps.network

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.direct.DirectCredentials
import org.percin.p2ps.model.*
import org.percin.p2ps.secure.RpcHeader
import org.percin.p2ps.secure.SecureLink
import org.percin.p2ps.secure.decodeJson
import org.percin.p2ps.secure.encodeJson

/** runCatching gibi, ama coroutine iptalini yutmaz. */
private inline fun <T> safeCall(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        Result.failure(e)
    }

/** Karşı taraf kullanıcıdan onay beklediği için zaman aşımı alıcının onay süresinden biraz uzundur. */
private const val APPROVAL_TIMEOUT_MS = P2PConfig.ACCEPT_TIMEOUT_MS + 15_000

private inline fun <reified T : Any> HttpRequestBuilder.userApprovalRequest(body: T) {
    timeout {
        requestTimeoutMillis = APPROVAL_TIMEOUT_MS
        socketTimeoutMillis = APPROVAL_TIMEOUT_MS
    }
    contentType(ContentType.Application.Json)
    setBody(body)
}

/** Aktarım isteklerinde [SecureLink] verilirse istek şifreli kanaldan, verilmezse düz HTTP ile gider. */
class PeerApi(private val client: HttpClient) {

    /** Dosya transferi oturumu başlat. */
    suspend fun startTransferSession(
        peer: Peer,
        request: TransferStartRequest,
        link: SecureLink? = null
    ): Result<TransferStartResponse> = safeCall {
        if (link != null) return@safeCall decodeJson(link.call(RpcHeader(RpcHeader.START), encodeJson(request), APPROVAL_TIMEOUT_MS))
        client.post("${peer.baseUrl}/transfer/start") {
            userApprovalRequest(request)
        }.body()
    }

    /** Dosya listesini tek onay için yollar. */
    suspend fun startBatch(peer: Peer, request: BatchStartRequest, link: SecureLink? = null): Result<BatchStartResponse> = safeCall {
        if (link != null) return@safeCall decodeJson(link.call(RpcHeader(RpcHeader.BATCH), encodeJson(request), APPROVAL_TIMEOUT_MS))
        val res = client.post("${peer.baseUrl}/batch/start") {
            userApprovalRequest(request)
        }
        when (res.status) {
            HttpStatusCode.OK -> res.body()
            HttpStatusCode.NotFound -> throw Exception("Karşı cihazdaki P2PS eski. Birden çok dosya göndermek için o cihazda da uygulamayı güncelleyin.")
            HttpStatusCode.ServiceUnavailable -> throw Exception("Karşı cihaz şu an meşgul. Biraz sonra yeniden deneyin.")
            HttpStatusCode.PayloadTooLarge -> throw Exception("Dosya listesi çok uzun. Dosyaları birkaç seferde gönderin.")
            else -> throw Exception("Karşı cihaz isteği kabul etmedi (${res.status.value})")
        }
    }

    /** Listenin bittiğini bildirir (atlanan dosyalar varsa alıcı beklemesin). */
    suspend fun finishBatch(peer: Peer, batchId: String, link: SecureLink? = null): Result<Unit> = safeCall {
        if (link != null) {
            link.call(RpcHeader(RpcHeader.FINISH, batchId), timeoutMs = 5_000)
            return@safeCall
        }
        client.post("${peer.baseUrl}/batch/$batchId/finish") {
            timeout { requestTimeoutMillis = 5_000 }
        }
    }

    /** Chunk verisini (SHA-256 özetiyle birlikte) uzak cihaza yolla */
    suspend fun sendChunk(
        peer: Peer,
        sessionId: String,
        chunkIndex: Int,
        data: ByteArray,
        sha256Hex: String,
        link: SecureLink? = null
    ): Result<ChunkAck> = safeCall {
        if (link != null) return@safeCall decodeJson(link.call(RpcHeader(RpcHeader.CHUNK, sessionId, chunkIndex, sha256Hex), data))
        client.post("${peer.baseUrl}/transfer/$sessionId/chunk/$chunkIndex") {
            header(P2PConfig.CHUNK_HASH_HEADER, sha256Hex)
            contentType(ContentType.Application.OctetStream)
            setBody(data)
        }.body()
    }

    /** Peer çevrimiçi mi? Adreste başka kimlikli bir cihaz yanıt veriyorsa false döner. */
    suspend fun ping(peer: Peer): Boolean = safeCall {
        client.get("${peer.baseUrl}/ping") {
            timeout { requestTimeoutMillis = 4_000 }
        }.body<PingResponse>().id == peer.id
    }.getOrDefault(false)

    /** IP adresinden cihaz bilgisini çek (elle cihaz ekleme için). */
    suspend fun fetchInfo(host: String, port: Int): Result<PingResponse> = safeCall {
        client.get("http://$host:$port/ping") {
            timeout { requestTimeoutMillis = 4_000; connectTimeoutMillis = 3_000 }
        }.body()
    }

    /** Geçici ağa katılan cihaz, yayını açana adresini bildirir. */
    suspend fun announceArrival(credentials: DirectCredentials): Boolean = safeCall {
        client.post("http://${credentials.host}:${credentials.port}/direct/arrived") {
            timeout { requestTimeoutMillis = 4_000; connectTimeoutMillis = 3_000 }
            contentType(ContentType.Application.Json)
            setBody(DirectArrival(credentials.token))
        }.status == HttpStatusCode.OK
    }.getOrDefault(false)

    /** Gönderici veya Alıcının transferi iptal etmesi halinde karşı tarafı uyarır */
    suspend fun cancelTransfer(peer: Peer, sessionId: String, link: SecureLink? = null): Result<Unit> = safeCall {
        if (link != null) {
            link.call(RpcHeader(RpcHeader.CANCEL, sessionId), timeoutMs = 3_000)
            return@safeCall
        }
        client.post("${peer.baseUrl}/transfer/$sessionId/cancel") {
            timeout { requestTimeoutMillis = 3_000 }
        }
    }
}
