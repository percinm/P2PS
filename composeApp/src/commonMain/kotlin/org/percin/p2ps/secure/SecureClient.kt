package org.percin.p2ps.secure

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.readRawBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import okio.ByteString.Companion.decodeBase64
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.model.Peer
import kotlin.concurrent.Volatile

/** Bir cihaza açılmış şifreli kanal. Her aktarımda yenisi kurulur. */
class SecureLink internal constructor(
    private val http: HttpClient,
    @Volatile private var baseUrl: String,
    private val id: ByteArray,
    private val session: SecureSession
) {
    /** Aynı oturum başka bir ağdaki adresten sürer; karşı tarafın kimliğini anahtarlar kanıtlamaya devam eder. */
    internal fun moveTo(peer: Peer) { baseUrl = peer.baseUrl }

    internal suspend fun call(header: RpcHeader, body: ByteArray = ByteArray(0), timeoutMs: Long = 30_000): ByteArray =
        RpcFrame.parseReply(exchange(baseUrl, header, body, timeoutMs))

    /** [peer] adresindeki cihaz gerçekten bu oturumun karşı ucu mu? Yanıtı ancak anahtarları bilen üretebilir. */
    internal suspend fun answersAt(peer: Peer): Boolean = try {
        exchange(peer.baseUrl, RpcHeader(RpcHeader.PROBE), ByteArray(0), 4_000)
        true
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        false
    }

    private suspend fun exchange(url: String, header: RpcHeader, body: ByteArray, timeoutMs: Long): ByteArray {
        val packet = session.seal(RpcFrame.request(header, body), id)
        val response = http.post("$url/secure/rpc") {
            timeout { requestTimeoutMillis = timeoutMs; socketTimeoutMillis = timeoutMs }
            contentType(ContentType.Application.OctetStream)
            setBody(id + packet)
        }
        if (response.status != HttpStatusCode.OK) throw SecureException("Şifreli bağlantı kapandı. Yeniden göndermeyi deneyin.")
        // Yanıt, isteğin sayacına bağlıdır; ağdaki biri iki yanıtın yerini değiştiremez.
        val sealed = response.readRawBytes()
        return try {
            session.open(sealed, packet.copyOf(SecureSession.COUNTER_SIZE))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw SecureException("Yanıt yolda değiştirilmiş, güvenlik için kullanılmadı")
        }
    }
}

/** Gönderici taraf: el sıkışır, gerekiyorsa kod karşılaştırmasını yürütür. */
class SecureClient(
    private val http: HttpClient,
    private val trust: TrustStore,
    private val selfId: String,
    private val selfName: String,
    private val prompts: PairingPrompts
) {
    /**
     * Şifreli kanal açar. Karşı cihaz desteklemiyorsa ya da kimliği tutmuyorsa hata fırlatır;
     * hiçbir durumda sessizce şifresiz gönderime dönülmez.
     */
    suspend fun connect(peer: Peer): SecureLink {
        val noise = NoiseXX(initiator = true, trust.identity)
        val hello = post(peer, "hello", noise.write1())
        val link: SecureLink
        val remote: PeerIdentity
        val hash: ByteArray
        try {
            require(hello.size > RpcFrame.ID_SIZE)
            val id = hello.copyOf(RpcFrame.ID_SIZE)
            remote = PeerIdentity.parse(noise.read2(hello.copyOfRange(RpcFrame.ID_SIZE, hello.size)))
            if (remote.id != peer.id) throw SecureException("Bu adreste başka bir cihaz yanıt verdi. Cihaz listesini yenileyin.")
            if (trust.isChanged(remote.id, noise.remoteStatic)) throw SecureException(changedMessage(peer.name))
            post(peer, "auth", id + noise.write3(PeerIdentity(selfId, selfName).toBytes()))
            val session = noise.split()
            hash = session.handshakeHash
            link = SecureLink(http, peer.baseUrl, id, session)
        } catch (e: Exception) {
            // Kripto kütüphanesinin hata türleri platforma göre değişir; ağ hataları ve iptal olduğu gibi iletilir.
            if (e is SecureException || e is CancellationException || e is IOException) throw e
            throw SecureException("Şifreli bağlantı kurulamadı: karşı cihaz doğrulanamadı")
        }

        val trusted = trust.isTrusted(remote.id, noise.remoteStatic)
        val reply = decodeJson<HelloReply>(link.call(RpcHeader(RpcHeader.HELLO), encodeJson(HelloRequest(trusted))))
        if (trusted && reply.paired) return link
        pair(link, hash, reply, remote)
        trust.add(remote.id, remote.name, noise.remoteStatic)
        return link
    }

    private suspend fun pair(link: SecureLink, hash: ByteArray, reply: HelloReply, remote: PeerIdentity) {
        val mine = randomBytes(32)
        val theirs = link.call(RpcHeader(RpcHeader.PAIR), mine)
        if (!PairingCode.commitment(hash, theirs).contentEquals(reply.commitment.decodeBase64()?.toByteArray()))
            throw SecureException("Karşı cihaz doğrulanamadı")
        var confirmed = false
        try {
            val prompt = prompts.open(PairingCode.code(hash, mine, theirs), remote.name)
                ?: throw SecureException("Başka bir cihaz doğrulaması sürüyor")
            if (!prompts.await(prompt)) throw SecureException("Cihaz doğrulanmadı, dosya gönderilmedi")
            confirmed = true
        } finally {
            // Karşı ekranda kod açık kalmasın (iptalde de çalışır).
            if (!confirmed) withContext(NonCancellable) {
                withTimeoutOrNull(3_000) { runCatching { link.call(RpcHeader(RpcHeader.CONFIRM), byteArrayOf(0)) } }
            }
        }
        val accepted = link.call(RpcHeader(RpcHeader.CONFIRM), byteArrayOf(1), P2PConfig.ACCEPT_TIMEOUT_MS + 15_000)
        if (!accepted.contentEquals(byteArrayOf(1))) throw SecureException("Karşı cihazda kod onaylanmadı, dosya gönderilmedi")
    }

    private suspend fun post(peer: Peer, step: String, body: ByteArray): ByteArray {
        val response = http.post("${peer.baseUrl}/secure/$step") {
            timeout { requestTimeoutMillis = 10_000 }
            contentType(ContentType.Application.OctetStream)
            setBody(body)
        }
        return when (response.status) {
            HttpStatusCode.OK -> response.readRawBytes()
            HttpStatusCode.NotFound -> throw SecureException("${peer.name} cihazındaki P2PS şifreli gönderimi desteklemiyor. O cihazda da uygulamayı güncelleyin.")
            else -> throw SecureException("Şifreli bağlantı kurulamadı (${response.status.value})")
        }
    }
}

internal fun changedMessage(name: String) =
    "$name cihazının güvenlik anahtarı değişmiş. Uygulama o cihazda yeniden kurulduysa Ayarlar'da \"Doğrulanmış cihazlar\"dan silip " +
        "yeniden doğrulayın. Kurulmadıysa biri o cihazı taklit ediyor olabilir."
