package org.percin.p2ps.transfer

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.TimeSource

/**
 * Aynı adresten art arda reddedilen / yanıtsız kalan istekleri ve yanlış eşleştirme kodu
 * denemelerini yavaşlatır. İlk [FREE] başarısızlık serbesttir; sonra bekleme her seferinde ikiye katlanır.
 */
internal class RequestLimiter(private val nowMs: () -> Long = monotonicMs()) {
    private class Entry(var failures: Int = 0, var blockedUntil: Long = 0L)

    private val mutex = Mutex()
    private val hosts = LinkedHashMap<String, Entry>()

    /** Adres şu an bekletiliyorsa kalan saniye, değilse null. */
    suspend fun waitSeconds(host: String): Long? = mutex.withLock {
        val left = (hosts[host]?.blockedUntil ?: 0L) - nowMs()
        if (left > 0) (left + 999) / 1000 else null
    }

    suspend fun failed(host: String) = mutex.withLock {
        if (host.isEmpty()) return@withLock
        val e = hosts.remove(host) ?: Entry()
        hosts[host] = e   // en son görülen sona geçer
        if (hosts.size > MAX_HOSTS) hosts.remove(hosts.keys.first())
        e.failures++
        val over = e.failures - FREE
        if (over > 0) e.blockedUntil = nowMs() + minOf(BASE_MS shl minOf(over - 1, 10), MAX_MS)
    }

    suspend fun succeeded(host: String) { mutex.withLock { hosts.remove(host) } }

    companion object {
        const val FREE = 2
        const val BASE_MS = 30_000L
        const val MAX_MS = 600_000L
        private const val MAX_HOSTS = 256

        private fun monotonicMs(): () -> Long {
            val start = TimeSource.Monotonic.markNow()
            return { start.elapsedNow().inWholeMilliseconds }
        }
    }
}
