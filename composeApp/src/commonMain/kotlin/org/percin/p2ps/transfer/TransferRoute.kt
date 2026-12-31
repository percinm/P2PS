package org.percin.p2ps.transfer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.IOException
import org.percin.p2ps.direct.DirectSender
import org.percin.p2ps.model.Peer
import org.percin.p2ps.secure.SecureLink

internal fun Throwable.isNetworkError(): Boolean =
    generateSequence(this) { it.cause }.take(8).any { it is IOException || it::class.simpleName == "UnresolvedAddressException" }

class PeerMovedException : Exception(
    "Karşı cihaz başka bir adreste göründü. Şifresiz gönderimde aynı cihaz olduğu doğrulanamadığı için aktarım durduruldu. " +
        "Cihazdan eminseniz yeniden gönderin, kaldığı yerden sürer."
)

/**
 * Bir aktarımın karşı cihaza giden yolu. Ağ değişirken parçalar bekletilir, sonra aynı oturumla yeni adresten
 * sürer; alıcıya yeniden sorulmaz. Kopan bağlantı da cihaz yeniden görününce buradan devam eder.
 */
internal class TransferRoute(
    private val original: Peer,
    /** null ise dosyalar şifresiz gider. */
    val link: SecureLink?,
    private val direct: DirectSender?,
    /** Doğrudan bağlantının pazarlığı şifresiz aktarımda da şifreli yapılır; kanal gerekince açılır. */
    private val openControl: suspend (Peer) -> SecureLink,
    /** Cihaz başka adrese taşındıysa keşfin bildiği son hali. */
    private val resolve: (String) -> Peer?,
    private val ping: suspend (Peer) -> Boolean,
    private val reconnectMs: Long,
    /** Kaybolan cihazı ağda yeniden aratır. */
    private val search: () -> Unit,
    private val onNotice: (String?) -> Unit
) {
    /** [version]: her ağ değişiminde artar. */
    data class At(val peer: Peer, val version: Int, val paused: Boolean = false)

    private val state = MutableStateFlow(At(original, 0))
    private val mutex = Mutex()
    private var home = original
    private var control: SecureLink? = link
    private var isDirect = false
    private var sawUnprovenMove = false

    /** Aktarım sürerken kullanıcının başlattığı ağ değişikliği; aktarım biterse beklenmez. */
    var switching: Job? = null

    /** Alıcının onayladığı oturum ya da toplu aktarım. */
    var grantId: String = ""

    val peer: Peer get() = state.value.peer
    suspend fun ready(): At = state.first { !it.paused }
    fun changedSince(at: At): Boolean = state.value != at

    /** İsteği yapar; bu sırada başka ağa geçilirse eski ağda asılı kalmasın diye bırakır ve null döner. */
    suspend fun <T : Any> untilMoved(at: At, request: suspend () -> T): T? = coroutineScope {
        val work = async { request() }
        val watch = launch { state.first { it.version != at.version }; work.cancel() }
        try {
            work.await()
        } catch (e: CancellationException) {
            ensureActive()
            null
        } finally {
            watch.cancel()
        }
    }

    fun notice(text: String) = onNotice(text)

    private fun pause() { state.value = state.value.copy(paused = true) }
    private fun resume(peer: Peer) { state.value = At(peer, state.value.version + 1) }

    /** Hızlı ağa geçer; olmazsa nedenini bildirip mevcut ağda sürdürür. */
    suspend fun goDirect() {
        val sender = direct ?: return
        mutex.withLock {
            if (isDirect) return
            pause()
            onNotice("Hızlı doğrudan bağlantı kuruluyor. Aktarım kısa süre duraklatıldı.")
            var next = state.value.peer
            try {
                val channel = control ?: openControl(home).also { control = it }
                next = sender.connect(home, channel, grantId)
                isDirect = true
                onNotice("Hızlı doğrudan bağlantı açık. Bitince eski Wi-Fi'a dönülecek.")
            } catch (e: CancellationException) {
                onNotice(null)
                throw e
            } catch (e: Exception) {
                onNotice("${e.message ?: "Doğrudan bağlantı kurulamadı"}. Mevcut ağdan sürüyor.")
                next = waitReachable() ?: next
            } finally {
                resume(next)
            }
        }
    }

    /** Eski ağa döner ve aktarımı oradan sürdürür. */
    suspend fun goHome() = mutex.withLock {
        if (!isDirect) return@withLock
        pause()
        var next = home
        try {
            leaveLocked()
            next = waitReachable() ?: home
            onNotice(null)
        } finally {
            resume(next)
        }
    }

    /**
     * Bağlantı hatasından sonra çağrılır. Cihaza yeniden ulaşılınca true; [at] zaten eskimişse beklemez.
     * Şifresiz aktarımda cihaz yalnızca başka adreste göründüyse [PeerMovedException] fırlatır.
     */
    suspend fun recover(at: At): Boolean = mutex.withLock {
        if (state.value.version != at.version) return@withLock true
        pause()
        var found: Peer? = null
        try {
            if (isDirect) {
                onNotice("Doğrudan bağlantı koptu. Eski ağa dönülüyor, aktarım kendiliğinden sürecek.")
                leaveLocked()
            } else {
                onNotice("Bağlantı koptu. Cihaz yeniden görününce aktarım kendiliğinden sürecek.")
            }
            found = waitReachable()
            if (found != null) onNotice(null)
        } finally {
            resume(found ?: home)
        }
        if (found == null && sawUnprovenMove) throw PeerMovedException()
        found != null
    }

    /** Aktarım bitti ya da durdu: cihazlar eski ağına döner. */
    suspend fun close() = withContext(NonCancellable) {
        switching?.cancelAndJoin()
        mutex.withLock { if (isDirect) leaveLocked() }
        onNotice(null)
    }

    private suspend fun leaveLocked() {
        isDirect = false
        direct?.disconnect(home, control ?: return, grantId)
    }

    /**
     * Keşif duyuruları ve `/ping` taklit edilebilir. Bu yüzden yeni adrese yalnızca cihaz orada şifreli oturumun
     * anahtarlarıyla yanıt verirse geçilir; şifresiz aktarım kendiliğinden başka adrese taşınmaz.
     */
    private suspend fun waitReachable(): Peer? {
        sawUnprovenMove = false
        return withTimeoutOrNull(reconnectMs) {
            var found: Peer? = if (ping(home)) home else null
            if (found == null) search()
            while (found == null) {
                val moved = resolve(original.id)?.takeIf { it.host != home.host || it.port != home.port }
                found = when {
                    ping(home) -> home
                    moved == null -> null
                    link != null -> moved.takeIf { link.answersAt(it) }
                    else -> {
                        if (!sawUnprovenMove && ping(moved)) {
                            sawUnprovenMove = true
                            onNotice("Cihaz başka bir adreste göründü ama doğrulanamıyor. Eski adresine dönmesi bekleniyor.")
                        }
                        null
                    }
                }
                if (found == null) delay(500)
            }
            found
        }?.also {
            home = it
            link?.moveTo(it)
            control?.moveTo(it)
        }
    }
}
