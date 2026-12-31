package org.percin.p2ps.secure

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH

/** CryptoKit; eğri dışı noktaları kendisi reddeder. */
internal actual object P256 {
    private val ecdh get() = CryptographyProvider.Default.get(ECDH)

    actual fun generate(): KeyPair {
        val pair = ecdh.keyPairGenerator(EC.Curve.P256).generateKeyBlocking()
        return KeyPair(
            pair.publicKey.encodeToByteArrayBlocking(EC.PublicKey.Format.RAW),
            pair.privateKey.encodeToByteArrayBlocking(EC.PrivateKey.Format.DER)
        )
    }

    actual fun sharedSecret(privateDer: ByteArray, remotePublic: ByteArray): ByteArray {
        val private = ecdh.privateKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PrivateKey.Format.DER, privateDer)
        val remote = ecdh.publicKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PublicKey.Format.RAW, remotePublic)
        return private.sharedSecretGenerator().generateSharedSecretToByteArrayBlocking(remote)
    }
}
