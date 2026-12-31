package org.percin.p2ps.server

import io.ktor.http.*
import io.ktor.serialization.kotlinx.json.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.contentnegotiation.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.discard
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.readByteArray
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.getPlatform
import org.percin.p2ps.model.*
import org.percin.p2ps.network.BodyBudget
import org.percin.p2ps.network.sharedJson
import org.percin.p2ps.secure.RpcFrame
import org.percin.p2ps.secure.RpcHeader
import org.percin.p2ps.secure.SecureException
import org.percin.p2ps.secure.SecureServer
import org.percin.p2ps.secure.decodeJson
import org.percin.p2ps.secure.encodeJson

class P2PServer(
    private val selfId: String,
    private val selfName: String,
    private val port: Int,
    /** null ise cihaz yalnızca şifresiz protokolü konuşur. */
    private val secure: SecureServer? = null
) {
    init { secure?.dispatch = ::dispatchSecure }

    /** Onaysız herkesin gönderebildiği gövdeler, süren aktarımların parçalarına yer bırakmayacak kadar büyüyemez. */
    private val intake = BodyBudget(P2PConfig.INTAKE_TOTAL, P2PConfig.INTAKE_PER_HOST, P2PConfig.INTAKE_TIMEOUT_MS)
    private val chunkBodies = BodyBudget(P2PConfig.CHUNKS_TOTAL, P2PConfig.CHUNKS_PER_HOST, P2PConfig.CHUNK_TIMEOUT_MS)

    private var engine: EmbeddedServer<CIOApplicationEngine, CIOApplicationEngine.Configuration>? = null

    /** [host]: isteğin geldiği IP adresi. [encrypted]: istek doğrulanmış bir cihazdan şifreli kanalla geldi. */
    var onTransferRequest: (suspend (req: TransferStartRequest, host: String, encrypted: Boolean) -> TransferStartResponse)? = null
    var onBatchRequest: (suspend (req: BatchStartRequest, host: String, encrypted: Boolean) -> BatchStartResponse)? = null
    var onBatchFinish: (suspend (batchId: String) -> Unit)? = null
    var onChunkReceived: (suspend (sessionId: String, chunkIndex: Int, data: ByteArray, sha256: String?) -> ChunkAck)? = null
    /** Parça gövdesi okunmadan önce sorulur; bilinmeyen oturumun gövdesi belleğe alınmaz. */
    var onSessionCheck: (suspend (sessionId: String) -> Boolean)? = null
    var onTransferStatusRequest: (suspend (sessionId: String) -> List<Int>)? = null
    /** Hızlı doğrudan bağlantı istekleri; yalnızca şifreli kanaldan ve doğrulanmış cihazdan gelir. */
    internal var onDirect: (suspend (header: RpcHeader, body: ByteArray, senderId: String) -> ByteArray)? = null

    /** Geçici ağa katılan cihaz haber verdi; kod tanınmıyorsa false. */
    var onDirectArrived: ((token: String, host: String) -> Boolean)? = null
    var onTransferCancel: (suspend (sessionId: String) -> Unit)? = null

    fun start() {
        engine = embeddedServer(CIO, port = port) {
            install(ContentNegotiation) { json(sharedJson) }
            configureRoutes()
        }.start(wait = false)
    }

    fun stop() {
        engine?.stop(1000, 2000)
        engine = null
        secure?.shutdown()
    }

    /** Şifresi çözülmüş isteği, düz HTTP'dekiyle aynı işleyicilere iletir. */
    private suspend fun dispatchSecure(header: RpcHeader, body: ByteArray, senderId: String, host: String): ByteArray {
        fun <T : Any> T?.orUnsupported(): T = this ?: throw SecureException("Desteklenmiyor")
        // Kimlik el sıkışmada kanıtlandı; isteğin içindeki kimlik ondan farklı olamaz.
        fun checkSender(id: String) { if (id != senderId) throw SecureException("Cihaz kimliği uyuşmuyor") }
        return when (header.op) {
            RpcHeader.START -> {
                val req = decodeJson<TransferStartRequest>(body)
                checkSender(req.requesterId)
                encodeJson(onTransferRequest.orUnsupported()(req, host, true))
            }
            RpcHeader.BATCH -> {
                if (body.size > P2PConfig.MAX_BATCH_BODY) throw SecureException("Dosya listesi çok uzun. Dosyaları birkaç seferde gönderin.")
                val req = decodeJson<BatchStartRequest>(body)
                checkSender(req.requesterId)
                encodeJson(onBatchRequest.orUnsupported()(req, host, true))
            }
            RpcHeader.CHUNK -> encodeJson(onChunkReceived.orUnsupported()(header.id, header.index, body, header.sha))
            RpcHeader.FINISH -> { onBatchFinish?.invoke(header.id); ByteArray(0) }
            RpcHeader.CANCEL -> { onTransferCancel?.invoke(header.id); ByteArray(0) }
            RpcHeader.PROBE -> ByteArray(0)
            RpcHeader.DIRECT_CAPS, RpcHeader.DIRECT_HOST, RpcHeader.DIRECT_JOIN, RpcHeader.DIRECT_READY, RpcHeader.DIRECT_END ->
                onDirect.orUnsupported()(header, body, senderId)
            else -> throw SecureException("Desteklenmiyor")
        }
    }

    private fun Route.secureRoutes(secure: SecureServer) {
        fun step(path: String, handle: suspend (ByteReadChannel, String) -> ByteArray?) = post("/secure/$path") {
            // Content-Type denetimi, web sayfalarının tarayıcı üzerinden istek göndermesini engeller.
            if (!call.request.contentType().match(ContentType.Application.OctetStream)) {
                return@post call.respond(HttpStatusCode.UnsupportedMediaType, "")
            }
            val reply = handle(call.receiveChannel(), call.request.local.remoteAddress)
            if (reply == null) call.respond(HttpStatusCode.Forbidden, "")
            else call.respondBytes(reply, ContentType.Application.OctetStream)
        }
        step("hello") { body, host -> intake.read(body, host, 1024, { null }) { secure.hello(it, host) } }
        step("auth") { body, host -> intake.read(body, host, 4096, { null }) { secure.auth(it) } }
        step("rpc") { body, host ->
            val id = withTimeoutOrNull(P2PConfig.INTAKE_TIMEOUT_MS) { body.readBuffer(RpcFrame.ID_SIZE).readByteArray() }
            val max = id?.let { secure.maxPacket(it) }
            if (id == null || max == null) return@step null
            val budget = if (max == RpcFrame.MAX_PACKET) chunkBodies else intake
            budget.read(body, host, max, { null }) { secure.rpc(id, it) }
        }
    }

    private fun Application.configureRoutes() {
        intercept(ApplicationCallPipeline.Plugins) {
            if (isFromWebPage(call.request.headers[HttpHeaders.Host], call.request.headers[HttpHeaders.Origin])) {
                call.respond(HttpStatusCode.Forbidden, "")
                finish()
            }
        }
        routing {
            if (secure != null) secureRoutes(secure)
            get("/ping") {
                call.respond(HttpStatusCode.OK, PingResponse(id = selfId, name = selfName, platform = getPlatform().name, port = port))
            }
            post("/direct/arrived") {
                val token = call.receiveLimitedJson<DirectArrival>()?.token ?: return@post
                val known = onDirectArrived?.invoke(token, call.request.local.remoteAddress) == true
                call.respond(if (known) HttpStatusCode.OK else HttpStatusCode.NotFound, "")
            }
            post("/transfer/start") {
                val req = call.receiveLimitedJson<TransferStartRequest>() ?: return@post
                val handler = onTransferRequest
                if (handler == null) {
                    call.respond(TransferStartResponse("", accepted = false, reason = "Desteklenmiyor"))
                    return@post
                }
                call.respond(handler(req, call.request.local.remoteAddress, false))
            }
            post("/batch/start") {
                val req = call.receiveLimitedJson<BatchStartRequest>(P2PConfig.MAX_BATCH_BODY) ?: return@post
                val handler = onBatchRequest
                if (handler == null) {
                    call.respond(BatchStartResponse("", accepted = false, reason = "Desteklenmiyor"))
                    return@post
                }
                call.respond(handler(req, call.request.local.remoteAddress, false))
            }
            post("/batch/{batchId}/finish") {
                val batchId = call.parameters["batchId"] ?: return@post call.respond(HttpStatusCode.BadRequest, "batchId gerekli")
                onBatchFinish?.invoke(batchId)
                call.respond(HttpStatusCode.OK, "Bitti")
            }
            post("/transfer/{sessionId}/chunk/{index}") {
                val sessionId = call.parameters["sessionId"] ?: return@post call.respond(HttpStatusCode.BadRequest, "sessionId gerekli")
                val indexStr = call.parameters["index"] ?: return@post call.respond(HttpStatusCode.BadRequest, "index gerekli")
                val index = indexStr.toIntOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest, "Geçersiz index")
                val handler = onChunkReceived
                if (handler == null) {
                    call.respond(ChunkAck(index, success = false, errorMessage = "Desteklenmiyor", fatal = true))
                    return@post
                }
                // Gövdeyi belleğe almadan önce boyut sınırını uygula.
                val declared = call.request.headers[HttpHeaders.ContentLength]?.toLongOrNull()
                if (declared != null && declared > P2PConfig.MAX_CHUNK_SIZE) {
                    call.respond(HttpStatusCode.PayloadTooLarge, ChunkAck(index, false, "Parça çok büyük"))
                    return@post
                }
                val sha = call.request.headers[P2PConfig.CHUNK_HASH_HEADER]
                // Bilinmeyen oturum: gövdeyi biriktirmeden at; işleyici "oturum bulunamadı" yanıtını üretir.
                if (onSessionCheck?.invoke(sessionId) == false) {
                    call.receiveChannel().discard(P2PConfig.MAX_CHUNK_SIZE)
                    call.respond(handler(sessionId, index, ByteArray(0), sha))
                    return@post
                }
                // Content-Length bildirmeyen (chunked) gövdelerde de sınırı uygula.
                chunkBodies.read(
                    call.receiveChannel(), call.request.local.remoteAddress, P2PConfig.MAX_CHUNK_SIZE,
                    refused = { status ->
                        val reason = if (status == HttpStatusCode.PayloadTooLarge) "Parça çok büyük" else "Alıcı cihaz meşgul"
                        call.respond(status, ChunkAck(index, false, reason))
                    }
                ) { data -> call.respond(handler(sessionId, index, data, sha)) }
            }
            get("/transfer/{sessionId}/status") {
                val sessionId = call.parameters["sessionId"] ?: return@get call.respond(HttpStatusCode.BadRequest, "sessionId gerekli")
                val handler = onTransferStatusRequest
                if (handler == null) {
                    call.respond(emptyList<Int>())
                    return@get
                }
                call.respond(handler(sessionId))
            }
            post("/transfer/{sessionId}/cancel") {
                val sessionId = call.parameters["sessionId"] ?: return@post call.respond(HttpStatusCode.BadRequest, "sessionId gerekli")
                onTransferCancel?.invoke(sessionId)
                call.respond(HttpStatusCode.OK, "İptal edildi")
            }
        }
    }

    /**
     * JSON gövdesini boyut sınırıyla okur; geçersizse hata yanıtını kendisi verip null döner.
     * Content-Type denetimi şart: web sayfalarının tarayıcı üzerinden istek göndermesini engeller.
     */
    private suspend inline fun <reified T : Any> ApplicationCall.receiveLimitedJson(max: Long = P2PConfig.MAX_JSON_BODY): T? {
        if (!request.contentType().match(ContentType.Application.Json)) {
            respond(HttpStatusCode.UnsupportedMediaType, "JSON bekleniyor")
            return null
        }
        var problem = HttpStatusCode.BadRequest
        val value = intake.read<T?>(receiveChannel(), request.local.remoteAddress, max, { problem = it; null }) { bytes ->
            try {
                sharedJson.decodeFromString<T>(bytes.decodeToString())
            } catch (_: IllegalArgumentException) {   // SerializationException dahil
                null
            }
        }
        if (value == null) respond(problem, when (problem) {
            HttpStatusCode.BadRequest -> "Geçersiz JSON"
            HttpStatusCode.PayloadTooLarge -> "İstek çok büyük"
            else -> "Cihaz meşgul"
        })
        return value
    }
}
