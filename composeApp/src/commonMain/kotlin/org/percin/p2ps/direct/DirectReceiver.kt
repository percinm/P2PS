package org.percin.p2ps.direct

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.secure.RpcHeader
import org.percin.p2ps.secure.SecureException
import org.percin.p2ps.secure.decodeJson
import org.percin.p2ps.secure.encodeJson
import kotlin.concurrent.Volatile

/** Alıcının, süren aktarımla ilgili bildikleri (bkz. FileTransferEngine). */
interface DirectGrants {
    /** Kullanıcı bu gönderenin bu aktarımı için ağ değiştirmeye izin verdi mi? Aktarım yoksa null. */
    suspend fun isGranted(id: String, senderId: String): Boolean?
    suspend fun grant(id: String)
    /** Son parçadan bu yana geçen süre; aktarım bittiyse null. */
    suspend fun idleMs(id: String): Long?
    suspend fun touch(id: String)
}

class DirectConsent(val senderId: String, val answer: CompletableDeferred<Boolean> = CompletableDeferred())

/** Alıcı taraf: izinliyse ağı kurar ya da katılır; aktarım bitince ya da sessiz kalınca kendiliğinden geri döner. */
class DirectReceiver(
    private val network: DirectNetwork,
    private val grants: DirectGrants,
    private val port: Int,
    /** Katılınca yayını açan cihaza haber verir. */
    private val announce: suspend (DirectCredentials) -> Boolean,
    private val maxSilenceMs: Long = 30_000,
    /** Eski ağa dönüldü; adres değişmiş olabilir. */
    private val onRestored: () -> Unit = {}
) {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val mutex = Mutex()
    @Volatile private var active: String? = null
    /** Kullanıcının açacağı yayın bekleniyor; sessizlik normaldir. */
    @Volatile private var opening = false

    /** Aktarım sürerken gelen istek için sorulacak izin; ekran izler. */
    val consent = MutableStateFlow<DirectConsent?>(null)
    val isActive = MutableStateFlow(false)

    internal suspend fun handle(header: RpcHeader, body: ByteArray, senderId: String): ByteArray {
        val id = header.id
        val granted = grants.isGranted(id, senderId) ?: throw SecureException("Aktarım bulunamadı")
        grants.touch(id)
        if (header.op == RpcHeader.DIRECT_CAPS) {
            if (!granted) {
                if (!ask(senderId)) throw SecureException("Alıcı doğrudan bağlantıya izin vermedi")
                grants.grant(id)
                grants.touch(id)
            }
            return encodeJson(network.capabilities())
        }
        if (!granted) throw SecureException("Alıcı doğrudan bağlantıya izin vermedi")
        return when (header.op) {
            RpcHeader.DIRECT_HOST -> {
                begin(id)
                try {
                    val bands = decodeJson<List<Int>>(body)
                    val manual = network.capabilities().manualHost > 0
                    val credentials = keepAlive(id) {
                        withTimeout(if (manual) MANUAL_INPUT_MS else HOST_TIMEOUT_MS) { network.host(bands) }
                    }.copy(port = port)
                    opening = credentials.manual
                    if (opening) scope.launch { network.awaitAborted(); end(id) }
                    encodeJson(credentials).also { watch(id) }
                } catch (_: TimeoutCancellationException) {
                    end(id)
                    throw SecureException("Yayın zamanında açılamadı")
                } catch (e: Exception) {
                    end(id)
                    if (e is CancellationException) throw e
                    throw SecureException(e.message ?: "Yayın açılamadı")
                }
            }
            RpcHeader.DIRECT_JOIN -> {
                val credentials = decodeJson<DirectCredentials>(body)
                if (!credentials.isValid()) throw SecureException("Ağ bilgisi geçersiz")
                begin(id)
                scope.launch {
                    delay(300)   // yanıt eski ağdan gitsin
                    join(id, credentials)
                }
                ByteArray(0)
            }
            RpcHeader.DIRECT_READY -> {
                if (active == id) {
                    opening = false
                    network.peerConnected()
                }
                ByteArray(0)
            }
            RpcHeader.DIRECT_END -> {
                scope.launch { delay(300); end(id) }
                ByteArray(0)
            }
            else -> throw SecureException("Desteklenmiyor")
        }
    }

    private suspend fun join(id: String, credentials: DirectCredentials) {
        try {
            keepAlive(id) {
                withTimeout(credentials.joinTimeoutMs) {
                    network.join(credentials)
                    while (!announce(credentials)) delay(500)
                }
            }
            watch(id)
        } catch (_: Exception) {   // gönderici süresi dolunca eski ağdan devam eder
            end(id)
        }
    }

    /** Ağ kurulurken parça gelmez; aktarım oturumu bu yüzden kapanmasın. */
    private suspend fun <T> keepAlive(id: String, block: suspend () -> T): T = coroutineScope {
        val ticker = launch { while (true) { grants.touch(id); delay(5_000) } }
        try { block() } finally { ticker.cancel() }
    }

    private suspend fun ask(senderId: String): Boolean {
        val request = DirectConsent(senderId)
        if (consent.subscriptionCount.value == 0 || !consent.compareAndSet(null, request)) return false
        return try {
            withTimeoutOrNull(CONSENT_MS) { request.answer.await() } == true
        } finally {
            request.answer.complete(false)
            consent.compareAndSet(request, null)
        }
    }

    private suspend fun begin(id: String) = mutex.withLock {
        if (active != null) throw SecureException("Bu cihaz başka bir doğrudan bağlantı kullanıyor")
        active = id
        isActive.value = true
    }

    private suspend fun end(id: String) = withContext(NonCancellable) {
        mutex.withLock {
            if (active != id) return@withLock
            try { network.leave() } catch (_: Exception) { }
            active = null
            opening = false
            isActive.value = false
            onRestored()
        }
    }

    /** Aktarım bitince ya da gönderici sessizce kaybolunca eski ağa dönülür; cihaz internetsiz kalmaz. */
    private fun watch(id: String) {
        scope.launch {
            while (active == id) {
                val idle = grants.idleMs(id)
                if (idle == null || idle > (if (opening) MANUAL_JOIN_MS + 10_000 else maxSilenceMs)) {
                    delay(500)   // son yanıt yola çıksın
                    end(id)
                    break
                }
                delay(minOf(1_000, maxSilenceMs / 2))
            }
        }
    }

    fun shutdown() = scope.cancel()

    private companion object {
        val CONSENT_MS = P2PConfig.ACCEPT_TIMEOUT_MS / 2
    }
}
