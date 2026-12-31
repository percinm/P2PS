package org.percin.p2ps.secure

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.toByteString
import org.percin.p2ps.transfer.RequestLimiter
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** Alıcı taraf: el sıkışmaları yürütür, şifreyi çözer ve yalnızca doğrulanmış cihazların isteklerini iletir. */
class SecureServer(
    private val trust: TrustStore,
    private val selfId: String,
    private val selfName: String,
    private val prompts: PairingPrompts
) {
    private class Handshake(val noise: NoiseXX, val host: String) {
        val since = TimeSource.Monotonic.markNow()
    }

    private class Client(val session: SecureSession, val peer: PeerIdentity, val key: ByteArray, val host: String) {
        val step = Mutex()
        var lastUsed = TimeSource.Monotonic.markNow()
        var greeted = false
        @Volatile var verified = false
        var nonce: ByteArray? = null
        var prompt: PairingPrompt? = null
    }

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val mutex = Mutex()
    private val handshakes = LinkedHashMap<String, Handshake>()
    private val clients = LinkedHashMap<String, Client>()
    private val limiter = RequestLimiter()

    /** Doğrulanmış cihazın isteğini işler (bkz. P2PServer). */
    internal var dispatch: suspend (header: RpcHeader, body: ByteArray, senderId: String, host: String) -> ByteArray =
        { _, _, _, _ -> throw SecureException("Desteklenmiyor") }

    /** Geçersiz mesajda null. */
    internal suspend fun hello(message: ByteArray, host: String): ByteArray? = guarded {
        val noise = NoiseXX(initiator = false, trust.identity)
        noise.read1(message)
        val id = randomBytes(RpcFrame.ID_SIZE)
        val reply = noise.write2(PeerIdentity(selfId, selfName).toBytes())
        mutex.withLock {
            handshakes.values.removeAll { it.since.elapsedNow() > HANDSHAKE_TTL }
            handshakes.makeRoom(MAX_HANDSHAKES, host) { it.host }
            handshakes[id.hex()] = Handshake(noise, host)
        }
        id + reply
    }

    internal suspend fun auth(message: ByteArray): ByteArray? = guarded {
        require(message.size > RpcFrame.ID_SIZE)
        val id = message.copyOf(RpcFrame.ID_SIZE).hex()
        val pending = mutex.withLock { handshakes.remove(id) } ?: return@guarded null
        val peer = PeerIdentity.parse(pending.noise.read3(message.copyOfRange(RpcFrame.ID_SIZE, message.size)))
        val client = Client(pending.noise.split(), peer, pending.noise.remoteStatic, pending.host)
        mutex.withLock {
            clients.values.removeAll { it.lastUsed.elapsedNow() > CLIENT_TTL }
            clients.makeRoom(MAX_CLIENTS, client.host) { it.host }
            clients[id] = client
        }
        ByteArray(0)
    }

    /** Bilinmeyen oturumda ya da şifresi çözülemeyen mesajda null döner; ayrıntı verilmez. */
    internal suspend fun rpc(id: ByteArray, packet: ByteArray): ByteArray? = guarded {
        val client = mutex.withLock { clients[id.hex()] } ?: return@guarded null
        val (header, body) = RpcFrame.parseRequest(client.session.open(packet, id))
        mutex.withLock {   // en son kullanılan sona geçer; yer açılırken en eskisi gider
            client.lastUsed = TimeSource.Monotonic.markNow()
            if (clients.remove(id.hex()) != null) clients[id.hex()] = client
        }
        val reply = try {
            RpcFrame.ok(handle(client, header, body))
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecureException) {
            RpcFrame.error(e.message ?: "Hata")
        } catch (_: IllegalArgumentException) {   // bozuk JSON dahil
            RpcFrame.error("Geçersiz istek")
        }
        client.session.seal(reply, packet.copyOf(SecureSession.COUNTER_SIZE))
    }

    /**
     * Gövde okunmadan önce sorulur: kabul edilecek en büyük paket, oturum bilinmiyorsa null. Kodu henüz
     * karşılaştırılmamış cihazın mesajları birkaç yüz bayttır, büyük paket gönderemez.
     */
    internal suspend fun maxPacket(id: ByteArray): Long? {
        val client = mutex.withLock { clients[id.hex()] } ?: return null
        return if (client.verified) RpcFrame.MAX_PACKET else UNVERIFIED_PACKET
    }

    fun shutdown() = scope.cancel()

    private suspend fun handle(client: Client, header: RpcHeader, body: ByteArray): ByteArray = when (header.op) {
        RpcHeader.HELLO -> client.step.withLock { greet(client, decodeJson(body)) }
        RpcHeader.PAIR -> client.step.withLock { pair(client, body) }
        RpcHeader.CONFIRM -> confirm(client, body.contentEquals(byteArrayOf(1)))
        else -> {
            if (!client.verified) throw SecureException("Cihaz doğrulanmadı")
            // Kullanıcı bu arada cihazı listeden sildiyse yeni aktarım başlatılamaz.
            if ((header.op == RpcHeader.START || header.op == RpcHeader.BATCH) && !trust.isTrusted(client.peer.id, client.key))
                throw SecureException("Cihaz doğrulanmadı")
            dispatch(header, body, client.peer.id, client.host)
        }
    }

    private fun greet(client: Client, request: HelloRequest): ByteArray {
        if (client.greeted) throw SecureException("Geçersiz istek")
        client.greeted = true
        if (client.peer.id == selfId) throw SecureException("Geçersiz cihaz kimliği")
        if (trust.isChanged(client.peer.id, client.key)) throw SecureException(
            "Karşı cihaz bu cihazı eski anahtarıyla tanıyor. O cihazın ayarlarında \"Doğrulanmış cihazlar\"dan bu cihazı silip yeniden deneyin."
        )
        if (request.trusted && trust.isTrusted(client.peer.id, client.key)) {
            client.verified = true
            return encodeJson(HelloReply(paired = true))
        }
        val nonce = randomBytes(32).also { client.nonce = it }
        return encodeJson(HelloReply(false, PairingCode.commitment(client.session.handshakeHash, nonce).toByteString().base64()))
    }

    private suspend fun pair(client: Client, initiatorNonce: ByteArray): ByteArray {
        val nonce = client.nonce
        if (nonce == null || client.prompt != null || initiatorNonce.size != 32) throw SecureException("Geçersiz istek")
        limiter.waitSeconds(client.host)?.let { throw SecureException("Çok sık doğrulama istendi, $it saniye sonra yeniden deneyin") }
        client.nonce = null   // her bağlantıda tek deneme
        val prompt = prompts.open(PairingCode.code(client.session.handshakeHash, initiatorNonce, nonce), client.peer.name)
            ?: throw SecureException("Karşı cihaz şu an doğrulama yapamıyor. Uygulama açık olmalı.")
        client.prompt = prompt
        scope.launch {   // gönderici koparsa ekran kendiliğinden kapanır
            if (prompts.await(prompt)) limiter.succeeded(client.host) else limiter.failed(client.host)
        }
        return nonce
    }

    private suspend fun confirm(client: Client, agreed: Boolean): ByteArray {
        val prompt = client.prompt ?: throw SecureException("Geçersiz istek")
        if (!agreed) prompt.answer.complete(false)
        val accepted = prompt.answer.await() && agreed
        if (accepted) client.step.withLock {
            if (!client.verified) {
                trust.add(client.peer.id, client.peer.name, client.key)
                client.verified = true
            }
        }
        return byteArrayOf(if (accepted) 1 else 0)
    }

    /** Bozuk ya da sahte mesaj sunucuyu düşürmemeli; kripto kütüphanesinin hata türleri platforma göre değişir. */
    private suspend fun guarded(block: suspend () -> ByteArray?): ByteArray? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Tek adres bütün yerleri doldurup başkalarının bağlantısını düşüremesin. */
    private fun <V> LinkedHashMap<String, V>.makeRoom(max: Int, host: String, hostOf: (V) -> String) {
        val own = entries.filter { hostOf(it.value) == host }.map { it.key }
        if (own.size >= max / 4) remove(own.first())
        while (size >= max) remove(keys.first())
    }

    private fun ByteArray.hex() = toByteString().hex()

    internal companion object {
        const val UNVERIFIED_PACKET = 16L * 1024
        const val MAX_HANDSHAKES = 32
        const val MAX_CLIENTS = 64
        val HANDSHAKE_TTL = 30.seconds
        val CLIENT_TTL = 10.minutes
    }
}
