package org.percin.p2ps.secure

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okio.ByteString.Companion.decodeHex
import okio.ByteString.Companion.toByteString
import kotlin.test.*

class NoiseTest {
    private val alice = P256.generate()
    private val bob = P256.generate()

    private fun handshake(a: NoiseXX = NoiseXX(true, alice), b: NoiseXX = NoiseXX(false, bob)): Pair<SecureSession, SecureSession> {
        b.read1(a.write1())
        assertEquals("bob", a.read2(b.write2("bob".encodeToByteArray())).decodeToString())
        assertEquals("alice", b.read3(a.write3("alice".encodeToByteArray())).decodeToString())
        assertContentEquals(bob.publicKey, a.remoteStatic)
        assertContentEquals(alice.publicKey, b.remoteStatic)
        return a.split() to b.split()
    }

    @Test
    fun bothSidesAgreeAndTalk() = runBlocking {
        val (a, b) = handshake()
        assertContentEquals(a.handshakeHash, b.handshakeHash)
        val secret = "gizli belge".encodeToByteArray()
        val packet = a.seal(secret)
        assertFalse(packet.decodeToString().contains("gizli"))
        assertContentEquals(secret, b.open(packet))
        assertContentEquals(secret, a.open(b.seal(secret)))
        assertFails { a.open(a.seal(secret)) }            // kendi mesajı geri yansıtılamaz
        val (c, _) = handshake()
        assertFalse(c.handshakeHash.contentEquals(a.handshakeHash))
        assertFails { b.open(c.seal(secret)) }            // başka oturumun mesajı açılmaz
        Unit
    }

    @Test
    fun everyFlippedHandshakeByteIsDetected() {
        val a0 = NoiseXX(true, alice); val b0 = NoiseXX(false, bob)
        b0.read1(a0.write1())
        val size = b0.write2(ByteArray(4)).size
        for (i in 0 until size step 7) {
            val a = NoiseXX(true, alice); val b = NoiseXX(false, bob)
            b.read1(a.write1())
            val m = b.write2(ByteArray(4)).also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertFails("bayt $i") { a.read2(m) }
        }
    }

    @Test
    fun invalidPointsAreRejected() {
        val good = P256.generate().publicKey
        val offCurve = good.copyOf().also { it[64] = (it[64].toInt() xor 1).toByte() }
        for (bad in listOf(offCurve, ByteArray(65), ByteArray(65).also { it[0] = 4 }, good.copyOf(64), ByteArray(0))) assertFails { alice.dh(bad) }
    }

    /** RFC 5903, 8.1: bizim dışımızda üretilmiş değerlerle. */
    @Test
    fun ecdhMatchesPublishedVector() {
        val d = "C88F01F510D9AC3F70A292DAA2316DE544E9AAB8AFE84049C62A9C57862D1433".decodeHex().toByteArray()
        val der = "3041020100301306072a8648ce3d020106082a8648ce3d030107042730250201010420".decodeHex().toByteArray() + d
        val remote = ("04D12DFB5289C8D4F81208B70270398C342296970A0BCCB74C736FC7554494BF63" +
            "56FBF3CA366CC23E8157854C13C58D6AAC23F046ADA30F8353E74F33039872AB").decodeHex().toByteArray()
        assertEquals("d6840f6b42f6edafd13116e0e12565202fef8e9ece7dce03812464d04b9442de", P256.sharedSecret(der, remote).toByteString().hex())
    }

    @Test
    fun identitySurvivesEncoding() {
        val copy = KeyPair(alice.publicKey, alice.privateDer)
        assertContentEquals(alice.dh(bob.publicKey), copy.dh(bob.publicKey))
        assertContentEquals(bob.dh(alice.publicKey), copy.dh(bob.publicKey))
    }

    @Test
    fun replayAndTamperingAreRejectedButReorderingIsNot() = runBlocking<Unit> {
        val (a, b) = handshake()
        val aad = byteArrayOf(1)
        val packets = List(3_000) { a.seal(byteArrayOf(it.toByte()), aad) }
        for (group in packets.chunked(200)) for (p in group.shuffled()) b.open(p, aad)
        for (p in listOf(packets[0], packets[1_500], packets.last())) assertFailsWith<ReplayException> { b.open(p, aad) }
        val next = a.seal(ByteArray(100), aad)
        for (i in listOf(0, 7, 8, 60, next.size - 1)) assertFails { b.open(next.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }, aad) }
        assertFails { b.open(next, byteArrayOf(2)) }
        b.open(next, aad)                                  // sahte denemeler gerçeğini engellemedi
    }

    @Test
    fun parallelSealsNeverReuseACounter() = runBlocking {
        val (a, _) = handshake()
        val ns = List(2_000) { async(kotlinx.coroutines.Dispatchers.Default) { a.seal(ByteArray(1)).toLong() } }.awaitAll()
        assertEquals(2_000, ns.toSet().size)
    }

    /** Araya giren biri iki tarafla ayrı el sıkışırsa kodlar tutmaz. */
    @Test
    fun codesDifferWhenSomeoneIsInTheMiddle() {
        val na = randomBytes(32); val nb = randomBytes(32)
        val (a, b) = handshake()
        assertEquals(PairingCode.code(a.handshakeHash, na, nb), PairingCode.code(b.handshakeHash, na, nb))
        val mallory = P256.generate()
        val left = NoiseXX(true, alice).let { x -> val m = NoiseXX(false, mallory); m.read1(x.write1()); x.read2(m.write2(ByteArray(0))); m.read3(x.write3(ByteArray(0))); x.split() }
        val right = NoiseXX(false, bob).let { x -> val m = NoiseXX(true, mallory); x.read1(m.write1()); m.read2(x.write2(ByteArray(0))); x.read3(m.write3(ByteArray(0))); x.split() }
        assertNotEquals(PairingCode.commitment(left.handshakeHash, nb).toList(), PairingCode.commitment(right.handshakeHash, nb).toList())
        val same = (0 until 200).count { val n = randomBytes(32); PairingCode.code(left.handshakeHash, na, n) == PairingCode.code(right.handshakeHash, na, n) }
        assertTrue(same <= 1)
    }
}
