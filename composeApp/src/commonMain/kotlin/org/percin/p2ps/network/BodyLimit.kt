package org.percin.p2ps.network

import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.io.Buffer
import kotlinx.io.readByteArray

/**
 * İstek gövdelerini belleğe alır ve aynı anda tutulanların toplamını sınırlar: tek gövdenin sınırı yetmez, çok
 * sayıda yarım istek birlikte belleği doldurabilir. [perHost] tek adresin bütün payı almasını önler; [timeoutMs]
 * içinde tamamlanmayan gövde bırakılır.
 */
internal class BodyBudget(private val total: Long, private val perHost: Long, private val timeoutMs: Long) {
    private val mutex = Mutex()
    private val byHost = HashMap<String, Long>()
    private var used = 0L

    /**
     * Gövdeyi okuyup [use] ile işler; payı [use] bitince geri verilir. Olmazsa nedenini [refused] alır:
     * 413 çok büyük, 408 çok yavaş, 503 pay dolu. Content-Length başlığına güvenmez.
     */
    suspend fun <T> read(
        channel: ByteReadChannel, host: String, max: Long,
        refused: suspend (HttpStatusCode) -> T, use: suspend (ByteArray) -> T
    ): T {
        var held = 0L
        try {
            val buffer = Buffer()
            val status = withTimeoutOrNull(timeoutMs) {
                while (true) {
                    val part = channel.readBuffer(STEP)
                    val size = part.size
                    if (size == 0L) break
                    if (held + size > max) return@withTimeoutOrNull HttpStatusCode.PayloadTooLarge
                    if (!take(host, size)) return@withTimeoutOrNull HttpStatusCode.ServiceUnavailable
                    held += size
                    buffer.write(part, size)
                }
                HttpStatusCode.OK
            } ?: HttpStatusCode.RequestTimeout
            if (status == HttpStatusCode.OK) return use(buffer.readByteArray())
            buffer.clear()
            return refused(status)
        } finally {
            if (held > 0) withContext(NonCancellable) { give(host, held) }
        }
    }

    private suspend fun take(host: String, bytes: Long): Boolean = mutex.withLock {
        val own = byHost[host] ?: 0L
        if (used + bytes > total || own + bytes > perHost) return@withLock false
        used += bytes
        byHost[host] = own + bytes
        true
    }

    private suspend fun give(host: String, bytes: Long) = mutex.withLock {
        used -= bytes
        val left = (byHost[host] ?: 0L) - bytes
        if (left > 0) byHost[host] = left else byHost.remove(host)
        Unit
    }

    private companion object {
        const val STEP = 64 * 1024
    }
}
