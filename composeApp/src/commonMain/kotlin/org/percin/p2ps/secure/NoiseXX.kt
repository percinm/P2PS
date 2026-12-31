package org.percin.p2ps.secure

import okio.ByteString
import okio.ByteString.Companion.encodeUtf8
import okio.ByteString.Companion.toByteString

/**
 * Noise Protocol Framework'ün XX deseni (https://noiseprotocol.org/noise.html, rev. 34):
 *
 *     -> e
 *     <- e, ee, s, es
 *     -> s, se
 *
 * İki taraf da kalıcı anahtarını kanıtlar; geçici anahtarlar sayesinde kalıcı anahtar sonradan çalınsa bile
 * eski aktarımlar çözülemez. Buradaki adımlar tarifin birebir karşılığıdır, "iyileştirme" yapılmamalı.
 */
internal class NoiseXX(private val initiator: Boolean, private val static: KeyPair) {
    private var ck: ByteString = PROTOCOL.encodeUtf8().let { (it.toByteArray() + ByteArray(32 - it.size)).toByteString() }
    private var h: ByteString = ck
    private var key: GcmKey? = null
    private var counter = 0L

    private val ephemeral = P256.generate()
    private lateinit var remoteEphemeral: ByteArray

    /** Karşı tarafın kanıtlanmış kalıcı anahtarı. */
    lateinit var remoteStatic: ByteArray
        private set

    init { mixHash(PROLOGUE) }

    private fun mixHash(data: ByteArray) { h = (h.toByteArray() + data).toByteString().sha256() }

    private fun hkdf2(input: ByteArray): Pair<ByteString, ByteString> {
        val temp = input.toByteString().hmacSha256(ck)
        val one = byteArrayOf(1).toByteString().hmacSha256(temp)
        val two = (one.toByteArray() + 2).toByteString().hmacSha256(temp)
        return one to two
    }

    private fun mixKey(secret: ByteArray) {
        val (newCk, k) = hkdf2(secret)
        ck = newCk
        key = GcmKey(k.toByteArray())
        counter = 0
    }

    private fun encryptAndHash(plain: ByteArray): ByteArray {
        val out = key?.encrypt(counter++, plain, h.toByteArray()) ?: plain
        mixHash(out)
        return out
    }

    private fun decryptAndHash(data: ByteArray): ByteArray {
        val out = key?.decrypt(counter++, data, h.toByteArray()) ?: data
        mixHash(data)
        return out
    }

    fun write1(): ByteArray {
        mixHash(ephemeral.publicKey)
        return ephemeral.publicKey + encryptAndHash(ByteArray(0))
    }

    fun read1(message: ByteArray) {
        require(message.size == PUBLIC_KEY_SIZE) { "Geçersiz mesaj" }
        remoteEphemeral = message
        mixHash(message)
        decryptAndHash(ByteArray(0))
    }

    fun write2(payload: ByteArray): ByteArray {
        mixHash(ephemeral.publicKey)
        mixKey(ephemeral.dh(remoteEphemeral))                 // ee
        val s = encryptAndHash(static.publicKey)
        mixKey(static.dh(remoteEphemeral))                    // es
        return ephemeral.publicKey + s + encryptAndHash(payload)
    }

    fun read2(message: ByteArray): ByteArray {
        val sEnd = PUBLIC_KEY_SIZE * 2 + TAG_SIZE
        require(message.size >= sEnd + TAG_SIZE) { "Geçersiz mesaj" }
        remoteEphemeral = message.copyOfRange(0, PUBLIC_KEY_SIZE)
        mixHash(remoteEphemeral)
        mixKey(ephemeral.dh(remoteEphemeral))
        remoteStatic = decryptAndHash(message.copyOfRange(PUBLIC_KEY_SIZE, sEnd))
        mixKey(ephemeral.dh(remoteStatic))
        return decryptAndHash(message.copyOfRange(sEnd, message.size))
    }

    fun write3(payload: ByteArray): ByteArray {
        val s = encryptAndHash(static.publicKey)
        mixKey(static.dh(remoteEphemeral))                    // se
        return s + encryptAndHash(payload)
    }

    fun read3(message: ByteArray): ByteArray {
        val sEnd = PUBLIC_KEY_SIZE + TAG_SIZE
        require(message.size >= sEnd + TAG_SIZE) { "Geçersiz mesaj" }
        remoteStatic = decryptAndHash(message.copyOfRange(0, sEnd))
        mixKey(ephemeral.dh(remoteStatic))
        return decryptAndHash(message.copyOfRange(sEnd, message.size))
    }

    /** El sıkışma bitince iki yön için ayrı anahtar üretir. */
    fun split(): SecureSession {
        val (first, second) = hkdf2(ByteArray(0))
        val a = GcmKey(first.toByteArray())
        val b = GcmKey(second.toByteArray())
        return SecureSession(if (initiator) a else b, if (initiator) b else a, h.toByteArray())
    }

    private companion object {
        const val PROTOCOL = "Noise_XX_P256_AESGCM_SHA256"
        val PROLOGUE = "P2PS/1".encodeToByteArray()
    }
}
