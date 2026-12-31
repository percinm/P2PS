package org.percin.p2ps.secure

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.percin.p2ps.P2PConfig

/** Kullanıcıdan iki ekrandaki kodu karşılaştırmasını ister. */
class PairingPrompt(
    val code: String,
    val peerName: String,
    val answer: CompletableDeferred<Boolean> = CompletableDeferred()
)

/** Aynı anda tek kod gösterilir. Ekran [current]'ı izler. */
class PairingPrompts(private val timeoutMs: Long = P2PConfig.ACCEPT_TIMEOUT_MS) {
    val current = MutableStateFlow<PairingPrompt?>(null)

    /** Ekran hazır değilse ya da başka bir kod gösteriliyorsa null. */
    internal fun open(code: String, peerName: String): PairingPrompt? {
        if (current.subscriptionCount.value == 0) return null
        val prompt = PairingPrompt(code, peerName)
        return prompt.takeIf { current.compareAndSet(null, it) }
    }

    /** Yanıtı bekler; süre dolarsa ya da iptal edilirse hayır sayılır ve ekran kapanır. */
    internal suspend fun await(prompt: PairingPrompt): Boolean = try {
        withTimeoutOrNull(timeoutMs) { prompt.answer.await() } == true
    } finally {
        prompt.answer.complete(false)
        current.compareAndSet(prompt, null)
    }
}
