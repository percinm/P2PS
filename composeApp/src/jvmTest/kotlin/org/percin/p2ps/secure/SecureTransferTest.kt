package org.percin.p2ps.secure

import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import kotlinx.coroutines.*
import org.percin.p2ps.model.*
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.server.P2PServer
import org.percin.p2ps.settings.SettingsManager
import org.percin.p2ps.transfer.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.test.*

/** Şifreli gönderimin bütün yolu gerçek HTTP üzerinden: doğrulama, ağı dinleyen, değiştiren ve taklit eden saldırgan. */
class SecureTransferTest : TransferPairTest() {
    private val shown = CopyOnWriteArrayList<Pair<String, String>>()   // ekran, kod
    private val answers = java.util.concurrent.ConcurrentHashMap(mapOf("gönderen" to true, "alan" to true))
    private val marker = "COK-GIZLI-ICERIK"

    /** İki ekranda çıkan kodları [answers]'a göre yanıtlar. */
    private suspend fun screens() {
        for ((who, p) in listOf("gönderen" to senderCodes, "alan" to receiverCodes)) {
            ui.launch { p.current.collect { if (it != null) { shown.add(who to it.code); answers[who]?.let(it.answer::complete) } } }
            until("ekran") { p.current.subscriptionCount.value > 0 }
        }
    }

    private fun file(size: Int = 1_300_000): PickedFile {
        val f = File(newTempDir().toString(), "maas-bordrosu.txt")
        f.writeText(marker.repeat(size / marker.length))
        return PickedFile(f.name, f.length(), "text/plain", f.path)
    }

    private suspend fun send(f: PickedFile, to: Peer = peer, encrypt: Boolean = true, engine: FileTransferEngine = sender) =
        engine.sendFile(to, engine.prepareMetadata(f), f, encrypt) {}

    private fun received(name: String = "maas-bordrosu.txt") = File(out, name)

    /** Ağdaki saldırgan: iki yöndeki baytları kaydeder, istenirse değiştirir. */
    private inner class Wire(var tamper: (ByteArray, Int) -> Unit = { _, _ -> }) : AutoCloseable {
        val seen = ByteArrayOutputStream()
        private val listener = ServerSocket(0)
        val peer = this@SecureTransferTest.peer.copy(port = listener.localPort)
        init {
            thread(isDaemon = true) {
                runCatching { while (true) { val a = listener.accept(); val b = Socket("127.0.0.1", port); pump(a, b, true); pump(b, a, false) } }
            }
        }
        private fun pump(from: Socket, to: Socket, request: Boolean) = thread(isDaemon = true) {
            runCatching {
                val buf = ByteArray(65536)
                while (true) {
                    val n = from.getInputStream().read(buf)
                    if (n < 0) break
                    if (request) tamper(buf, n)
                    synchronized(seen) { seen.write(buf, 0, n) }
                    to.getOutputStream().write(buf, 0, n)
                }
            }
            runCatching { from.close() }; runCatching { to.close() }
        }
        fun text() = synchronized(seen) { seen.toString(Charsets.ISO_8859_1) }
        override fun close() = listener.close()
    }

    @Test
    fun codeIsAskedOnceAndNothingReadableCrossesTheNetwork() = run {
        screens()
        val f = file()
        Wire().use { wire ->
            send(f, wire.peer)
            assertContentEquals(File(f.absolutePath).readBytes(), received().readBytes())
            assertEquals(setOf("gönderen", "alan"), shown.map { it.first }.toSet())
            assertEquals(1, shown.map { it.second }.toSet().size, "kodlar farklı: $shown")
            assertTrue(prompts.single().encrypted)
            assertTrue(wire.text().length > f.size)
            for (secret in listOf(marker, "maas-bordrosu", "requesterId", "sessionId", "sha")) assertFalse(secret in wire.text(), secret)
            // Aynı düzenek şifresizde sırrı görüyor: üstteki denetim boşa geçmiyor.
            send(f, wire.peer, encrypt = false)
            assertTrue(marker in wire.text() && "maas-bordrosu" in wire.text())
        }
        send(file(10), peer)
        assertEquals(2, shown.size)
    }

    @Test
    fun folderCancelAndResumeWorkEncrypted() = run {
        screens()
        val src = source("a.bin" to 700_000, "alt/b.bin" to 5_000_000, "bos.txt" to 0)
        val files = src.walk().filter { it.isFile }.map { PickedFile(it.name, it.length(), "", it.path, relativePath = "Tatil/" + it.relativeTo(src).invariantSeparatorsPath) }.toList()
        var job: Job? = null
        beforeChunk = { if (it == 6) job!!.cancel() }
        job = ui.launch(start = CoroutineStart.LAZY) { sender.sendBatch(peer, files, encrypt = true) {} }
        job.join()
        until("alıcı kapandı") { receiver.activeReceiveSessionId.value == null }
        beforeChunk = {}
        chunks.set(0)
        sender.sendBatch(peer, files, encrypt = true) {}
        assertTrue(chunks.get() < 12, "${chunks.get()} parça")
        assertContentEquals(File(src, "alt/b.bin").readBytes(), File(out, "Tatil/alt/b.bin").readBytes())
        assertEquals(2, shown.size)
    }

    @Test
    fun tamperedDataNeverReachesTheFile() = run {
        screens()
        send(file(10))
        var budget = 3
        // Büyük gövdelerin ortasındaki baytı bozar; motor parçayı yeniden göndermeli ya da durmalı.
        Wire { b, n -> if (n > 20_000 && budget > 0) { budget--; b[n / 2] = (b[n / 2].toInt() xor 1).toByte() } }.use { wire ->
            val f = file(1_200_000)
            val result = runCatching { send(f, wire.peer) }
            assertEquals(0, budget)
            val got = received("maas-bordrosu (1).txt")
            if (result.isSuccess) assertContentEquals(File(f.absolutePath).readBytes(), got.readBytes()) else assertFalse(got.exists())
        }
    }

    @Test
    fun rejectedCodeSendsNothingAndTrustsNobody() = run {
        screens()
        for (who in listOf("gönderen", "alan")) {
            answers["gönderen"] = true; answers["alan"] = true; answers[who] = false
            assertFailsWith<SecureException>(who) { send(file(10)) }
            until("ekranlar kapandı") { senderCodes.current.value == null && receiverCodes.current.value == null }
            assertEquals(emptyList(), senderTrust.all() + receiverTrust.all(), who)
        }
        assertEquals(0, prompts.size)
        assertFalse(received().exists())
    }

    @Test
    fun senderCancellingClosesTheOtherScreen() = run {
        screens()
        answers.clear()
        val job = ui.launch { send(file(10)) }
        until("kodlar") { senderCodes.current.value != null && receiverCodes.current.value != null }
        job.cancelAndJoin()
        until("ekranlar kapandı") { senderCodes.current.value == null && receiverCodes.current.value == null }
    }

    @Test
    fun impostorWithAnotherKeyIsRefused() = run {
        screens()
        send(file(10))
        // Aynı kimlik ve adı kullanan ama anahtarı olmayan cihaz
        val fakePort = ServerSocket(0).use { it.localPort }
        val fake = P2PServer("receiver", "Alıcı", fakePort, SecureServer(TrustStore(SettingsManager(MemoryStore())), "receiver", "Alıcı", receiverCodes))
        fake.start()
        try {
            val e = assertFailsWith<SecureException> { send(file(10), peer.copy(port = fakePort)) }
            assertContains(e.message!!, "anahtarı değişmiş")
        } finally { fake.stop() }
        // Tersi: gönderen kılığına giren cihaz
        val thief = FileTransferEngine(PeerApi(client), "sender", secureClient = SecureClient(client, TrustStore(SettingsManager(MemoryStore())), "sender", "Gönderen", senderCodes))
        try { assertFailsWith<SecureException> { send(file(10), engine = thief) } } finally { thief.shutdown() }
        assertEquals(2, shown.size)
        assertEquals(1, prompts.size)
    }

    @Test
    fun neverFallsBackToPlain() = run {
        screens()
        val oldPort = ServerSocket(0).use { it.localPort }
        val plainRequests = java.util.concurrent.atomic.AtomicInteger()
        val old = P2PServer("receiver", "Eski", oldPort).apply { onTransferRequest = { _, _, _ -> plainRequests.incrementAndGet(); TransferStartResponse("s", true) } }
        old.start()
        try {
            val e = assertFailsWith<SecureException> { send(file(10), peer.copy(port = oldPort)) }
            assertContains(e.message!!, "desteklemiyor")
            senderAlways = true   // ayar açıkken düğme kapalı olsa da şifresiz gitmez
            assertFailsWith<SecureException> { send(file(10), peer.copy(port = oldPort), encrypt = false) }
        } finally { old.stop() }
        assertEquals(0, plainRequests.get())
        send(file(10), encrypt = false)
        assertTrue(prompts.single().encrypted)
    }

    @Test
    fun alwaysOnReceiverRefusesPlain() = run {
        screens()
        receiverAlways = true
        val e = assertFails { send(file(10), encrypt = false) }
        assertContains(e.message!!, "yalnızca şifreli")
        assertFails { sender.sendBatch(peer, listOf(file(10), file(20))) {} }
        assertEquals(0, prompts.size)
        send(file(10))
        assertTrue(received().exists())
    }

    // ── Protokolü doğrudan kullanan saldırgan ────────────────────────────────

    private suspend fun post(step: String, body: ByteArray, type: ContentType = ContentType.Application.OctetStream): HttpResponse =
        client.post("${peer.baseUrl}/secure/$step") { contentType(type); setBody(body) }

    private suspend fun handshake(keys: KeyPair, id: String): Pair<ByteArray, SecureSession> {
        val noise = NoiseXX(true, keys)
        val hello = post("hello", noise.write1()).readRawBytes()
        val sid = hello.copyOf(16)
        noise.read2(hello.copyOfRange(16, hello.size))
        assertEquals(HttpStatusCode.OK, post("auth", sid + noise.write3(PeerIdentity(id, "Saldırgan").toBytes())).status)
        return sid to noise.split()
    }

    @Test
    fun unverifiedOrLyingClientsCannotStartTransfers() = run {
        screens()
        fun start(id: String) = encodeJson(TransferStartRequest(id, testMetadata(ByteArray(1), "f", "x.txt")))
        val (sid, session) = handshake(P256.generate(), "yabancı")
        val link = SecureLink(client, peer.baseUrl, sid, session)
        for (op in listOf(RpcHeader.START, RpcHeader.BATCH, RpcHeader.CHUNK, RpcHeader.CANCEL))
            assertFailsWith<SecureException>(op) { link.call(RpcHeader(op), start("yabancı")) }
        assertFailsWith<SecureException> { link.call(RpcHeader(RpcHeader.CONFIRM), byteArrayOf(1)) }     // kod gösterilmeden onay
        // "Beni tanıyorsun" demek yetmez
        assertFalse(decodeJson<HelloReply>(link.call(RpcHeader(RpcHeader.HELLO), encodeJson(HelloRequest(true)))).paired)
        assertFailsWith<SecureException> { link.call(RpcHeader(RpcHeader.START), start("yabancı")) }

        // Doğrulanmış cihaz başka bir cihazın kimliğiyle istek yapamaz; listeden silinince de yeni aktarım açamaz
        val keys = P256.generate()
        receiverTrust.add("dost", "Dost", keys.publicKey)
        val (sid2, session2) = handshake(keys, "dost")
        val friend = SecureLink(client, peer.baseUrl, sid2, session2)
        assertTrue(decodeJson<HelloReply>(friend.call(RpcHeader(RpcHeader.HELLO), encodeJson(HelloRequest(true)))).paired)
        assertFailsWith<SecureException> { friend.call(RpcHeader(RpcHeader.START), start("sender")) }
        receiverTrust.remove("dost")
        assertFailsWith<SecureException> { friend.call(RpcHeader(RpcHeader.START), start("dost")) }
        assertEquals(0, prompts.size)
    }

    @Test
    fun replayedAndMalformedMessagesAreRefused() = run {
        val (sid, session) = handshake(P256.generate(), "x")
        val packet = sid + session.seal(RpcFrame.request(RpcHeader(RpcHeader.HELLO), encodeJson(HelloRequest(false))), sid)
        assertEquals(HttpStatusCode.OK, post("rpc", packet).status)
        assertEquals(HttpStatusCode.Forbidden, post("rpc", packet).status)
        for (bad in listOf(ByteArray(0), ByteArray(5), sid, sid + ByteArray(40), ByteArray(16) + ByteArray(5_000_000))) {
            for (step in listOf("hello", "auth", "rpc")) {
                val status = runCatching { post(step, bad).status }.getOrDefault(HttpStatusCode.Forbidden)   // okunmayan büyük gövdede bağlantı kesilebilir
                assertEquals(HttpStatusCode.Forbidden, status, "$step ${bad.size}")
            }
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, post("hello", ByteArray(65), ContentType.Text.Plain).status)
        assertEquals(HttpStatusCode.OK, post("hello", NoiseXX(true, P256.generate()).write1()).status)   // sunucu hâlâ ayakta
    }

    @Test
    fun identityAndTrustSurviveRestart() {
        val store = MemoryStore()
        val first = TrustStore(SettingsManager(store))
        val key = first.identity.publicKey
        first.add("a", "A", key)
        val second = TrustStore(SettingsManager(store))
        assertContentEquals(key, second.identity.publicKey)
        assertTrue(second.isTrusted("a", key))
        assertTrue(second.isChanged("a", ByteArray(65)))
        assertFalse(second.isChanged("b", key))
        assertEquals("Adsız cihaz", PeerIdentity.parse("""{"id":"x","name":"\u202e\n"}""".encodeToByteArray()).name)
    }
}
