package org.percin.p2ps.direct

import androidx.compose.runtime.Composable
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import org.percin.p2ps.generateUUID

/** Cihazın doğrudan bağlantıda yapabildikleri. Bantlar GHz olarak: 5, 6. */
@Serializable
data class DirectCaps(
    val hostBands: List<Int> = emptyList(),
    val joinBands: List<Int> = emptyList(),
    /** Yayın açarken kendi interneti kesilmez. */
    val hostKeepsInternet: Boolean = false,
    /** Kabloyla bağlı: başka bir Wi-Fi'a katılsa da interneti kesilmez. */
    val wired: Boolean = false,
    /** Uygulama yayın açamıyor ama kullanıcı açabilir (bkz. [ManualHotspot]); büyük olan yeğlenir, 0: açılamaz. */
    val manualHost: Int = 0
)

/** Geçici ağın bilgileri. Yalnızca şifreli kanaldan gönderilir. */
@Serializable
data class DirectCredentials(
    val ssid: String,
    val passphrase: String,
    /** Yayını açan cihazın bu ağdaki adresi ve sunucu portu. */
    val host: String,
    val port: Int = 0,
    val band: Int = 5,
    /** Katılan cihaz, adresini bildirirken kendini bununla tanıtır. */
    val token: String = "",
    /** Yayını kullanıcı elle açıyor: ağın görünmesi uzun sürebilir. */
    val manual: Boolean = false
) {
    /** Ağın görünmesi ve bağlanma için tanınan süre. */
    val joinTimeoutMs: Long get() = if (manual) MANUAL_JOIN_MS else 40_000L

    fun isValid(): Boolean = isSsid(ssid) && isPassphrase(passphrase) && host.matches(IPV4) && port in 1..65535

    companion object {
        /**
         * Kullanıcının ağ adında boşluk, kesme işareti ve Türkçe harf olabilir. Betikler değerleri ortam
         * değişkeninden, tırnak içinde okur; baştaki "-" ise komut seçeneği sanılırdı.
         */
        fun isSsid(s: String): Boolean = s.encodeToByteArray().size in 1..32 && s.none { it.isISOControl() } && !s.startsWith("-")
        fun isPassphrase(s: String): Boolean = s.length in 8..63 && s.all { it in ' '..'~' } && !s.startsWith("-")

        private val IPV4 = Regex("(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])(\\.(25[0-5]|2[0-4][0-9]|1?[0-9]?[0-9])){3}")

        /** "DIRECT-xx" başlangıcını Android'in Wi-Fi Direct'i şart koşar. */
        fun newSsid(): String = "DIRECT-p2-P2PS-" + generateUUID().filter { it != '-' }.take(6)
        fun newPassphrase(): String = generateUUID().filter { it != '-' }.take(20)
    }
}

class DirectException(message: String) : Exception(message)

/**
 * Geçici Wi-Fi'ın platforma bağlı kısmı. Karar, anlaşma ve geri dönüş ortak koddadır
 * ([DirectSender], [DirectReceiver]). Başarısızlıkta hata fırlatır.
 */
interface DirectNetwork {
    suspend fun capabilities(): DirectCaps

    /** [bands] içindeki ilk çalışan bantta yayın açar (en hızlısı başta). */
    suspend fun host(bands: List<Int>): DirectCredentials

    /** Ağa bağlanıp adres alınca döner. */
    suspend fun join(credentials: DirectCredentials)

    /** Yayını kapatır ya da ağdan ayrılıp eski Wi-Fi'a döner. Açık ağ yoksa bir şey yapmaz. */
    suspend fun leave()

    /** Kullanıcı yayını açmaktan vazgeçerse döner. */
    suspend fun awaitAborted(): Unit = awaitCancellation()

    /** Karşı cihaz açılan yayına bağlandı. */
    fun peerConnected() {}
}

/** Kullanıcının bilgileri girmesi ve erişim noktasını açması için tanınan süreler. */
internal const val MANUAL_INPUT_MS = 120_000L
internal const val MANUAL_JOIN_MS = 150_000L

/** Cihazda tek Wi-Fi kartı var: gönderici ve alıcı taraf aynı anda ağ değiştiremez, birbirinin ağını da kapatamaz. */
class SharedNetwork(private val real: DirectNetwork) {
    private val owner = MutableStateFlow<DirectNetwork?>(null)

    fun user(): DirectNetwork = object : DirectNetwork {
        private val me: DirectNetwork get() = this

        override suspend fun capabilities(): DirectCaps =
            if (owner.value.let { it == null || it === this }) real.capabilities() else DirectCaps()

        override suspend fun host(bands: List<Int>): DirectCredentials { claim(); return real.host(bands) }
        override suspend fun join(credentials: DirectCredentials) { claim(); real.join(credentials) }

        override suspend fun leave() = withContext(NonCancellable) {
            if (owner.value === me) {
                try { real.leave() } finally { owner.value = null }
            }
        }

        override suspend fun awaitAborted() = real.awaitAborted()
        override fun peerConnected() = real.peerConnected()

        private fun claim() {
            if (!owner.compareAndSet(null, this) && owner.value !== this)
                throw DirectException("Bu cihaz başka bir doğrudan bağlantı kullanıyor")
        }
    }
}

/** Desteklenmeyen sistemde yetenekleri boş döner. */
expect fun createDirectNetwork(): DirectNetwork

/** Yayın açmak için gereken sistem iznini ister; izin gerekmiyorsa hemen [onDone] çağrılır. */
@Composable
expect fun rememberDirectPermission(onDone: () -> Unit): () -> Unit

/** Ağı kimin açacağı. [bands]: denenecek ortak bantlar, en hızlısı başta. */
internal data class DirectPlan(val localHosts: Boolean, val bands: List<Int>, val manual: Boolean = false)

/** İki cihazın da yapabildiği en hızlı bağlantıyı seçer; yoksa null. */
internal fun chooseDirectPlan(local: DirectCaps, remote: DirectCaps): DirectPlan? {
    if (local.wired && remote.wired) return null   // iki uç da kabloda: Wi-Fi yavaşlatır
    fun plan(localHosts: Boolean, host: DirectCaps, joiner: DirectCaps): Pair<DirectPlan, Int>? {
        val bands = host.hostBands.intersect(joiner.joinBands.toSet()).filter { it > 2 }.sortedDescending()
        if (bands.isEmpty()) return null
        // Önce bant, eşitse kimsenin interneti kesilmesin.
        val score = bands[0] * 10 + (if (joiner.wired) 2 else 0) + (if (host.hostKeepsInternet) 1 else 0)
        return DirectPlan(localHosts, bands) to score
    }
    listOfNotNull(plan(true, local, remote), plan(false, remote, local)).maxByOrNull { it.second }?.let { return it.first }
    // Kendiliğinden kurulamıyorsa yayını kullanıcı açar.
    val localCan = local.manualHost > 0 && 5 in remote.joinBands
    val remoteCan = remote.manualHost > 0 && 5 in local.joinBands
    if (!localCan && !remoteCan) return null
    return DirectPlan(localCan && (!remoteCan || local.manualHost >= remote.manualHost), listOf(5), manual = true)
}
