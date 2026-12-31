package org.percin.p2ps.direct

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/** Uygulamaların yayın açamadığı sistemde kullanıcıya gösterilecek adımlar. */
class HotspotGuide(
    /** Ad ve şifrenin nerede yazdığı. */
    val whereToFind: String,
    val openSteps: List<String>,
    val closeHint: String,
    /** Bu cihazın kendi erişim noktasındaki adresi. */
    val address: String,
    /** İki cihaz da elle açabiliyorsa büyük olan açar. */
    val priority: Int,
    /** Paylaşım yalnızca kablolu internetle açılabiliyor. */
    val needsWire: Boolean = false
)

/** Uygulama yayını kendisi açabiliyorsa null. */
expect fun hotspotGuide(): HotspotGuide?

data class HotspotLogin(val name: String, val passphrase: String) {
    fun isValid(): Boolean = DirectCredentials.isSsid(name) && DirectCredentials.isPassphrase(passphrase)
}

sealed interface HotspotStep {
    class Enter(val saved: HotspotLogin, val answer: CompletableDeferred<HotspotLogin?> = CompletableDeferred()) : HotspotStep
    class Open(val login: HotspotLogin, val aborted: CompletableDeferred<Unit> = CompletableDeferred()) : HotspotStep
    data object Close : HotspotStep
}

/**
 * Yayını kullanıcıya açtıran ağ. Bilgiler erişim noktası açılmadan önce alınır: açılınca cihaz eski Wi-Fi'dan
 * çıkar ve karşı cihaza artık haber verilemez. Katılma ve yetenekler [real]'den gelir.
 */
class ManualHotspot(
    private val real: DirectNetwork,
    val guide: HotspotGuide,
    private val load: () -> HotspotLogin,
    private val save: (HotspotLogin) -> Unit
) : DirectNetwork {
    private val _step = MutableStateFlow<HotspotStep?>(null)
    /** Ekranda gösterilecek adım. */
    val step: StateFlow<HotspotStep?> = _step.asStateFlow()
    private val opened = MutableStateFlow<HotspotStep.Open?>(null)

    override suspend fun capabilities(): DirectCaps {
        val caps = real.capabilities()
        return if (guide.needsWire && !caps.wired) caps else caps.copy(manualHost = guide.priority)
    }

    override suspend fun host(bands: List<Int>): DirectCredentials {
        if (_step.subscriptionCount.value == 0) throw DirectException("Erişim noktasını açmak için P2PS ekranda olmalı")
        val enter = HotspotStep.Enter(load())
        _step.value = enter
        val login = try { enter.answer.await() } finally { _step.compareAndSet(enter, null) }
        if (login == null || !login.isValid()) throw DirectException("Erişim noktası açılmadı")
        save(login)
        val open = HotspotStep.Open(login)
        opened.value = open
        _step.value = open
        return DirectCredentials(login.name, login.passphrase, guide.address, manual = true)
    }

    override suspend fun awaitAborted() {
        opened.value?.aborted?.await() ?: real.awaitAborted()
    }

    override fun peerConnected() {
        opened.value?.let { _step.compareAndSet(it, null) }
    }

    override suspend fun join(credentials: DirectCredentials) = real.join(credentials)

    override suspend fun leave() = withContext(NonCancellable) {
        val open = opened.value
        opened.value = null
        // Erişim noktasını uygulama kapatamaz; kullanıcıya hatırlatılır.
        // complete: vazgeçilmediyse true döner ve bekleyenleri bırakır.
        if (open != null) _step.value = if (open.aborted.complete(Unit)) HotspotStep.Close else null
        real.leave()
    }

    fun dismissClose() { _step.compareAndSet(HotspotStep.Close, null) }
}
