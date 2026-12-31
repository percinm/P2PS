package org.percin.p2ps.secure

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.DelicateCryptographyApi
import dev.whyoleg.cryptography.algorithms.AES
import dev.whyoleg.cryptography.random.CryptographyRandom

/** Açık anahtarın sıkıştırılmamış biçimdeki uzunluğu. */
internal const val PUBLIC_KEY_SIZE = 65
internal const val TAG_SIZE = 16

internal fun randomBytes(size: Int): ByteArray = CryptographyRandom.nextBytes(size)

/**
 * P-256 anahtar değişimi. X25519 yerine bu eğri seçildi: Android 7'ye kadar her platformda hazır bulunur.
 * Açık anahtar sıkıştırılmamış noktadır (04 || x || y), özel anahtar PKCS#8 DER.
 */
internal expect object P256 {
    fun generate(): KeyPair

    /** [remotePublic] eğri üzerinde değilse hata fırlatır. */
    fun sharedSecret(privateDer: ByteArray, remotePublic: ByteArray): ByteArray
}

internal class KeyPair(val publicKey: ByteArray, val privateDer: ByteArray) {
    fun dh(remotePublic: ByteArray): ByteArray {
        require(remotePublic.size == PUBLIC_KEY_SIZE && remotePublic[0] == 4.toByte()) { "Geçersiz anahtar" }
        return P256.sharedSecret(privateDer, remotePublic)
    }
}

/** Noise'un AESGCM'i: 12 baytlık nonce, 4 sıfır bayt ve büyük uçlu 64 bit sayaçtan oluşur. */
internal class GcmKey(key: ByteArray) {
    private val cipher = CryptographyProvider.Default.get(AES.GCM).keyDecoder()
        .decodeFromByteArrayBlocking(AES.Key.Format.RAW, key).cipher()

    private fun iv(counter: Long) = ByteArray(4) + counter.toBytes()

    // Sayaç her anahtarda yalnızca bir kez kullanılır; bunu NoiseXX ve SecureSession sağlar.
    @OptIn(DelicateCryptographyApi::class)
    fun encrypt(counter: Long, plain: ByteArray, aad: ByteArray): ByteArray =
        cipher.encryptWithIvBlocking(iv(counter), plain, aad)

    /** Veri değiştirilmişse hata fırlatır. */
    @OptIn(DelicateCryptographyApi::class)
    fun decrypt(counter: Long, sealed: ByteArray, aad: ByteArray): ByteArray =
        cipher.decryptWithIvBlocking(iv(counter), sealed, aad)
}

internal fun Long.toBytes() = ByteArray(8) { (this ushr (56 - 8 * it)).toByte() }

internal fun ByteArray.toLong(offset: Int = 0): Long {
    var v = 0L
    for (i in 0 until 8) v = (v shl 8) or (this[offset + i].toLong() and 0xFF)
    return v
}
