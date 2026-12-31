package org.percin.p2ps.secure

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.KeyAgreement

/**
 * Sistemin kendi ECDH'i. cryptography-kotlin burada kullanılmaz: AlgorithmParameters "EC" ister,
 * o da Android'de ancak API 26'da geldi (minSdk 24).
 */
internal actual object P256 {
    private fun newPair() = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    private val params: ECParameterSpec by lazy { (newPair().public as ECPublicKey).params }

    actual fun generate(): KeyPair {
        val pair = newPair()
        val w = (pair.public as ECPublicKey).w
        return KeyPair(byteArrayOf(4) + w.affineX.to32() + w.affineY.to32(), pair.private.encoded)
    }

    actual fun sharedSecret(privateDer: ByteArray, remotePublic: ByteArray): ByteArray {
        val x = BigInteger(1, remotePublic.copyOfRange(1, 33))
        val y = BigInteger(1, remotePublic.copyOfRange(33, 65))
        // Bazı sağlayıcılar denetlemez; eğri dışı nokta özel anahtarı sızdırabilir.
        val p = (params.curve.field as ECFieldFp).p
        require(x < p && y < p && (y * y - (x * x * x + params.curve.a * x + params.curve.b)).mod(p).signum() == 0) { "Geçersiz anahtar" }

        val factory = KeyFactory.getInstance("EC")
        return KeyAgreement.getInstance("ECDH").run {
            init(factory.generatePrivate(PKCS8EncodedKeySpec(privateDer)))
            doPhase(factory.generatePublic(ECPublicKeySpec(ECPoint(x, y), params)), true)
            generateSecret()
        }
    }

    private fun BigInteger.to32(): ByteArray {
        val raw = toByteArray()   // başında işaret baytı olabilir ya da 32'den kısa olabilir
        return ByteArray(32).also { out ->
            val n = minOf(raw.size, 32)
            raw.copyInto(out, 32 - n, raw.size - n)
        }
    }
}
