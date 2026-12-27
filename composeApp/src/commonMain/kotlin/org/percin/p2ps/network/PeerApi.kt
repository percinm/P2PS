package org.percin.p2ps.network

import io.ktor.client.*
import io.ktor.client.call.*
import io.ktor.client.plugins.timeout
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.CancellationException
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.model.*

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
private inline fun <reified T : Any> HttpRequestBuilder.userApprovalRequest(body: T) {
    timeout {
        requestTimeoutMillis = P2PConfig.ACCEPT_TIMEOUT_MS + 15_000
        socketTimeoutMillis = P2PConfig.ACCEPT_TIMEOUT_MS + 15_000
    }
    contentType(ContentType.Application.Json)
    setBody(body)
}

class PeerApi(private val client: HttpClient) {

    /** Dosya transferi oturumu başlat. */
    suspend fun startTransferSession(
        peer: Peer,
        request: TransferStartRequest
    ): Result<TransferStartResponse> = safeCall {
        client.post("${peer.baseUrl}/transfer/start") {
            userApprovalRequest(request)
        }.body()
    }

    /** Dosya listesini tek onay için yollar. */
    suspend fun startBatch(peer: Peer, request: BatchStartRequest): Result<BatchStartResponse> = safeCall {
        val res = client.post("${peer.baseUrl}/batch/start") {
            userApprovalRequest(request)
        }
        when (res.status) {
            HttpStatusCode.OK -> res.body()
            HttpStatusCode.NotFound -> throw Exception("Karşı cihazdaki P2PS eski. Birden çok dosya göndermek için o cihazda da uygulamayı güncelleyin.")
            HttpStatusCode.PayloadTooLarge -> throw Exception("Dosya listesi çok uzun. Dosyaları birkaç seferde gönderin.")
            else -> throw Exception("Karşı cihaz isteği kabul etmedi (${res.status.value})")
        }
    }

    /** Listenin bittiğini bildirir (atlanan dosyalar varsa alıcı beklemesin). */
    suspend fun finishBatch(peer: Peer, batchId: String): Result<Unit> = safeCall {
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
        sha256Hex: String
    ): Result<ChunkAck> = safeCall {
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

    /** Gönderici veya Alıcının transferi iptal etmesi halinde karşı tarafı uyarır */
    suspend fun cancelTransfer(peer: Peer, sessionId: String): Result<Unit> = safeCall {
        client.post("${peer.baseUrl}/transfer/$sessionId/cancel") {
            timeout { requestTimeoutMillis = 3_000 }
        }
    }
}
