package org.percin.p2ps.direct

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.percin.p2ps.model.Peer
import org.percin.p2ps.secure.RpcHeader
import org.percin.p2ps.secure.SecureException
import org.percin.p2ps.secure.SecureLink
import org.percin.p2ps.secure.decodeJson
import org.percin.p2ps.secure.encodeJson
import org.percin.p2ps.generateUUID
import org.percin.p2ps.transfer.rootCauseMessage
import kotlin.time.TimeSource

/**
 * Yayını açan cihaz, katılanın adresini buradan öğrenir: katılan cihaz [DirectCredentials.token] ile
 * `/direct/arrived` adresine haber verir. Kod şifreli kanaldan gittiği için ağdaki başka biri bilemez.
 */
class DirectArrivals {
    private val waiting = MutableStateFlow<Pair<String, CompletableDeferred<String>>?>(null)

    fun expect(token: String): CompletableDeferred<String> =
        CompletableDeferred<String>().also { waiting.value = token to it }

    fun arrived(token: String, host: String): Boolean {
        val (expected, answer) = waiting.value ?: return false
        return token == expected && answer.complete(host.substringBefore('%').removePrefix("::ffff:"))
    }

    fun clear() { waiting.value = null }
}

/** Gönderici taraf: ağı kurdurur, hızını ölçer, gerekirse vazgeçer. Aktarımı durdurup sürdürmek TransferRoute'un işidir. */
class DirectSender(
    private val network: DirectNetwork,
    private val arrivals: DirectArrivals,
    private val port: Int,
    private val joinTimeoutMs: Long = 45_000,
    private val manualJoinTimeoutMs: Long = MANUAL_JOIN_MS + 5_000,
    /** Yeni ağ en az bu kadar hızlı değilse eskisine dönülür. */
    private val minGain: Double = 1.15
) {
    /**
     * Hızlı ağa geçer ve karşı cihazın yeni adresini döner. [grantId]: alıcının onayladığı aktarım.
     * Kazanç yoksa ya da kurulamazsa eski ağa dönüp [DirectException] fırlatır.
     */
    suspend fun connect(peer: Peer, link: SecureLink, grantId: String): Peer {
        val remote = try {
            decodeJson<DirectCaps>(link.call(RpcHeader(RpcHeader.DIRECT_CAPS, grantId), timeoutMs = 45_000))
        } catch (e: SecureException) {
            throw DirectException(if (e.message == "Desteklenmiyor") "Karşı cihazda P2PS'nin yeni sürümü olmalı" else e.message ?: "Karşı cihaz kabul etmedi")
        }
        val plan = chooseDirectPlan(network.capabilities(), remote)
            ?: throw DirectException("Bu iki cihaz doğrudan 5 GHz ya da 6 GHz ağ kuramıyor")
        val before = probe(link)
        try {
            val host = if (plan.localHosts) hostHere(link, grantId, plan) else joinRemote(link, grantId, plan)
            val fast = peer.copy(host = host)
            link.moveTo(fast)
            val after = withTimeout(if (plan.manual) MANUAL_READY_MS else ROUTE_READY_MS) { probeWhenReady(link) }
            if (!plan.localHosts) link.call(RpcHeader(RpcHeader.DIRECT_READY, grantId), timeoutMs = 5_000)
            if (after < before * minGain) throw DirectException("Doğrudan bağlantı daha hızlı çıkmadı")
            return fast
        } catch (e: Exception) {
            disconnect(peer, link, grantId)
            if (e is DirectException) throw e
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            throw DirectException("Doğrudan bağlantı kurulamadı: ${if (e is CancellationException) "süre doldu" else e.rootCauseMessage()}")
        } finally {
            arrivals.clear()
        }
    }

    private suspend fun hostHere(link: SecureLink, grantId: String, plan: DirectPlan): String {
        val token = generateUUID()
        val arrival = arrivals.expect(token)
        val credentials = withTimeout(plan.hostTimeoutMs) { network.host(plan.bands) }.copy(port = port, token = token)
        link.call(RpcHeader(RpcHeader.DIRECT_JOIN, grantId), encodeJson(credentials))
        val host = withTimeout(plan.joinTimeoutMs) {
            coroutineScope {
                val aborted = async { network.awaitAborted() }
                select<String> {
                    arrival.onAwait { it }
                    aborted.onAwait { throw DirectException("Erişim noktasını açmaktan vazgeçtiniz") }
                }.also { aborted.cancel() }
            }
        }
        network.peerConnected()
        return host
    }

    private val DirectPlan.hostTimeoutMs get() = if (manual) MANUAL_INPUT_MS else HOST_TIMEOUT_MS
    private val DirectPlan.joinTimeoutMs get() = if (manual) manualJoinTimeoutMs else this@DirectSender.joinTimeoutMs

    private suspend fun joinRemote(link: SecureLink, grantId: String, plan: DirectPlan): String {
        val credentials = decodeJson<DirectCredentials>(
            link.call(RpcHeader(RpcHeader.DIRECT_HOST, grantId), encodeJson(plan.bands), timeoutMs = plan.hostTimeoutMs + 5_000)
        )
        if (!credentials.isValid()) throw DirectException("Karşı cihazın ağ bilgisi geçersiz")
        withTimeout(plan.joinTimeoutMs) { network.join(credentials) }
        return credentials.host
    }

    /** İki cihazı da eski ağına döndürür. [original]: karşı cihazın eski adresi. */
    suspend fun disconnect(original: Peer, link: SecureLink, grantId: String) = withContext(NonCancellable) {
        // Haber gitmezse de alıcı, parça gelmeyince kendiliğinden döner.
        withTimeoutOrNull(3_000) {
            try { link.call(RpcHeader(RpcHeader.DIRECT_END, grantId), timeoutMs = 2_500) } catch (_: Exception) { }
        }
        try { network.leave() } catch (_: Exception) { }
        link.moveTo(original)
    }

    private suspend fun probeWhenReady(link: SecureLink): Double {
        while (true) {
            try { return probe(link) } catch (e: CancellationException) { throw e } catch (_: Exception) { delay(500) }
        }
    }

    /** Bayt/ms. İlk küçük istek bağlantıyı açar, ölçüme girmez. */
    private suspend fun probe(link: SecureLink): Double {
        link.call(RpcHeader(RpcHeader.PROBE), ByteArray(1024), timeoutMs = 4_000)
        val started = TimeSource.Monotonic.markNow()
        link.call(RpcHeader(RpcHeader.PROBE), ByteArray(PROBE_SIZE), timeoutMs = 15_000)
        return PROBE_SIZE / started.elapsedNow().inWholeMicroseconds.coerceAtLeast(1).toDouble() * 1000
    }

    private companion object {
        const val PROBE_SIZE = 4 * 1024 * 1024
        const val ROUTE_READY_MS = 25_000L
        /** Kullanıcı ayarlardan uygulamaya dönene kadar karşı cihaz yanıt vermeyebilir. */
        const val MANUAL_READY_MS = 60_000L
    }
}

/** Karşı cihaz bu süreden biraz uzun bekler. */
internal const val HOST_TIMEOUT_MS = 40_000L
