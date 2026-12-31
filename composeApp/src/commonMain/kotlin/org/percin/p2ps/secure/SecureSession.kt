package org.percin.p2ps.secure

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okio.ByteString.Companion.toByteString

internal class ReplayException : Exception("Mesaj daha önce alınmış")

/**
 * El sıkışmadan sonraki şifreli mesajlar. Parçalar paralel gittiği için sırayla gelmez: sayaç mesajın başında
 * taşınır, alıcı kayan pencereyle tekrarları reddeder. Paket: 8 bayt sayaç + şifreli veri.
 */
internal class SecureSession(
    private val sendKey: GcmKey,
    private val receiveKey: GcmKey,
    /** Bu el sıkışmaya özgü özet; araya giren biri varsa iki uçta farklı olur. */
    val handshakeHash: ByteArray
) {
    private val mutex = Mutex()
    private var nextSend = 0L
    private var highest = -1L
    private val seen = LongArray(WINDOW / 64)

    suspend fun seal(plain: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        val n = mutex.withLock { nextSend++ }
        return n.toBytes() + sendKey.encrypt(n, plain, aad)
    }

    suspend fun open(packet: ByteArray, aad: ByteArray = ByteArray(0)): ByteArray {
        require(packet.size >= COUNTER_SIZE + TAG_SIZE) { "Mesaj çok kısa" }
        val n = packet.toLong()
        mutex.withLock { if (!isFresh(n)) throw ReplayException() }
        val plain = receiveKey.decrypt(n, packet.copyOfRange(COUNTER_SIZE, packet.size), aad)
        // Sayaç ancak mesaj doğrulandıktan sonra işaretlenir; sahte paket gerçek olanı engelleyemez.
        mutex.withLock {
            if (!isFresh(n)) throw ReplayException()
            mark(n)
        }
        return plain
    }

    private fun isFresh(n: Long): Boolean = when {
        n < 0 || n <= highest - WINDOW -> false
        n > highest -> true
        else -> seen[slot(n)] and bit(n) == 0L
    }

    private fun mark(n: Long) {
        if (n > highest) {
            if (n - highest >= WINDOW) seen.fill(0)
            else for (i in highest + 1..n) seen[slot(i)] = seen[slot(i)] and bit(i).inv()
            highest = n
        }
        seen[slot(n)] = seen[slot(n)] or bit(n)
    }

    private fun slot(n: Long) = ((n % WINDOW) / 64).toInt()
    private fun bit(n: Long) = 1L shl (n % 64).toInt()

    internal companion object {
        const val COUNTER_SIZE = 8
        const val WINDOW = 1024
    }
}

/**
 * İki ekranda karşılaştırılan 6 haneli kod. Kod kısa olduğu için saldırgan uygun anahtarı deneyerek bulabilirdi;
 * bunu önlemek için alıcı kendi rastgele sayısını önce [commitment] ile bağlar, göndericininkini görünce açıklar.
 * Böylece saldırganın tek denemesi olur (milyonda bir).
 */
internal object PairingCode {
    fun commitment(handshakeHash: ByteArray, responderNonce: ByteArray): ByteArray =
        hash("P2PS taahhüt", handshakeHash, responderNonce)

    fun code(handshakeHash: ByteArray, initiatorNonce: ByteArray, responderNonce: ByteArray): String {
        val n = hash("P2PS kod", handshakeHash, initiatorNonce, responderNonce).toLong().ushr(1) % 1_000_000
        return n.toString().padStart(6, '0')
    }

    private fun hash(label: String, vararg parts: ByteArray): ByteArray =
        parts.fold(label.encodeToByteArray().toByteString().sha256().toByteArray()) { acc, p -> acc + p }
            .toByteString().sha256().toByteArray()
}
