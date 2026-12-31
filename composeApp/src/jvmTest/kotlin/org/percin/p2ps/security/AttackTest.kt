package org.percin.p2ps.security

import io.ktor.http.HttpStatusCode
import io.ktor.utils.io.ByteChannel
import io.ktor.utils.io.ByteReadChannel
import kotlinx.coroutines.*
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.discovery.PeerDiscoveryService
import org.percin.p2ps.model.*
import org.percin.p2ps.network.BodyBudget
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.secure.*
import org.percin.p2ps.server.P2PServer
import org.percin.p2ps.server.isFromWebPage
import org.percin.p2ps.transfer.*
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlin.test.*

/** Sızma testinde bulunan açıkların geri gelmediğini denetler. Yalnızca bu bilgisayardaki deneme sunucusuna istek yapar. */
class AttackTest : TransferPairTest() {
    override val receiverIdleMs: Long get() = 20_000

    private fun freePort() = ServerSocket(0).use { it.localPort }

    private suspend fun confirmCodes() {
        for (p in listOf(senderCodes, receiverCodes)) ui.launch { p.current.collect { it?.answer?.complete(true) } }
        until("kod ekranları") { senderCodes.current.subscriptionCount.value > 0 && receiverCodes.current.subscriptionCount.value > 0 }
    }

    private fun file(size: Int, name: String = "gizli.bin"): PickedFile {
        val f = File(newTempDir().toString(), name).apply { writeBytes(ByteArray(size) { (it * 13).toByte() }) }
        return PickedFile(f.name, f.length(), "", f.path)
    }

    // ── 1: aktarımı başka cihaza yönlendirme ──

    /** Alıcının kimliğini taklit eder ve her parçayı kabul eder. */
    private inner class Impostor {
        val port = freePort()
        val stolen = AtomicLong()
        val server = P2PServer("receiver", "Alıcı", port).apply {
            onChunkReceived = { _, i, d, _ -> stolen.addAndGet(d.size.toLong()); ChunkAck(i, true) }
        }
    }

    private fun engine(reconnectMs: Long, code: String? = null, resolve: () -> Peer? = { null }) = FileTransferEngine(
        PeerApi(client), "sender", secureClient = SecureClient(client, senderTrust, "sender", "Gönderen", senderCodes),
        resolvePeer = { resolve() }, reconnectMs = reconnectMs, pairingCodeProvider = { code }
    )

    @Test
    fun plainTransferIsNotRedirectedToAnImpostor() = run {
        val evil = Impostor()
        val e = engine(3_000) { peer.copy(port = evil.port) }
        beforeChunk = { n -> if (n == 5) thread { server.stop(); evil.server.start() } }
        try {
            val f = file(20_000_000)
            assertFailsWith<PeerMovedException> { e.sendFile(peer, e.prepareMetadata(f), f) {} }
            assertEquals(0, evil.stolen.get())
        } finally {
            e.shutdown(); evil.server.stop()
        }
    }

    @Test
    fun encryptedTransferSkipsImpostorAndFollowsTheRealDevice() = run {
        confirmCodes()
        val evil = Impostor()
        val newPort = freePort()
        var moved: P2PServer? = null
        val asked = AtomicLong()
        // Keşif önce taklitçiyi, sonra gerçek cihazın yeni adresini bildirir.
        val e = engine(15_000) { peer.copy(port = if (asked.incrementAndGet() <= 3) evil.port else newPort) }
        beforeChunk = { n -> if (n == 5) thread { server.stop(); evil.server.start(); moved = receiverServer(newPort).also { it.start() } } }
        try {
            val f = file(20_000_000)
            e.sendFile(peer, e.prepareMetadata(f), f, encrypt = true) {}
            assertContentEquals(File(f.absolutePath).readBytes(), File(out, f.name).readBytes())
            assertTrue(asked.get() > 3)
            assertEquals(0, evil.stolen.get())
            assertEquals(1, prompts.size)
        } finally {
            e.shutdown(); evil.server.stop(); moved?.stop()
        }
    }

    // ── 2: belleği doldurma ──

    @Test
    fun unfinishedBodiesCannotFillMemory() = run {
        val size = P2PConfig.MAX_BATCH_BODY.toInt()
        val sockets = List(12) { Socket("127.0.0.1", port) }
        try {
            val block = ByteArray(64 * 1024) { ' '.code.toByte() }
            for (s in sockets) thread(isDaemon = true) {
                runCatching {
                    val o = s.getOutputStream()
                    o.write("POST /batch/start HTTP/1.1\r\nHost: 127.0.0.1\r\nContent-Type: application/json\r\nContent-Length: $size\r\n\r\n".toByteArray())
                    repeat(size / block.size - 1) { o.write(block) }   // son blok hiç gelmez
                    o.flush()
                }
            }
            fun refused() = sockets.count { it.getInputStream().available() > 0 }
            // Tek adresin payı yarım kalan en fazla iki listeye yeter, gerisi hemen geri çevrilir.
            until("ret") { refused() >= sockets.size - (P2PConfig.INTAKE_PER_HOST / (size - block.size)).toInt() }
            for (s in sockets.filter { it.getInputStream().available() > 0 }) assertTrue(" 503 " in s.getInputStream().bufferedReader().readLine())
            assertTrue(PeerApi(client).ping(peer))
        } finally {
            sockets.forEach { it.close() }
        }
        val f = file(300_000)   // saldırı bitince ve sürerken aktarımlar etkilenmez
        sender.sendFile(peer, sender.prepareMetadata(f), f) {}
        assertEquals(300_000, File(out, f.name).length())
    }

    @Test
    fun budgetIsSharedFairlyAndReturned() = run {
        val budget = BodyBudget(total = 300_000, perHost = 200_000, timeoutMs = 300)
        suspend fun size(host: String, bytes: Int, hold: CompletableDeferred<Unit>? = null) =
            budget.read(ByteReadChannel(ByteArray(bytes)), host, 250_000, { it }) { hold?.await(); it.size }
        val hold = CompletableDeferred<Unit>()
        val first = async { size("a", 150_000, hold) }
        delay(100)
        assertEquals(HttpStatusCode.ServiceUnavailable, size("a", 100_000))   // kendi payı doldu
        assertEquals(100_000, size("b", 100_000))                             // başkası etkilenmez
        assertEquals(HttpStatusCode.ServiceUnavailable, size("b", 190_000))   // toplam doldu
        hold.complete(Unit)
        assertEquals(150_000, first.await())
        assertEquals(190_000, size("a", 190_000))                             // pay geri verildi
        assertEquals(HttpStatusCode.PayloadTooLarge, size("a", 260_000))
        assertEquals(HttpStatusCode.RequestTimeout, budget.read<Any>(ByteChannel(), "a", 10, { it }) { it })
        assertEquals(200_000, size("a", 200_000))
    }

    @Test
    fun unverifiedDeviceCannotSendLargePackets() = run {
        val secure = SecureServer(receiverTrust, "receiver", "Alıcı", receiverCodes)
        val noise = NoiseXX(initiator = true, P256.generate())
        val hello = assertNotNull(secure.hello(noise.write1(), "x"))
        val id = hello.copyOf(RpcFrame.ID_SIZE)
        assertNull(secure.maxPacket(id))
        noise.read2(hello.copyOfRange(RpcFrame.ID_SIZE, hello.size))
        assertNotNull(secure.auth(id + noise.write3(PeerIdentity("yabancı", "X").toBytes())))
        assertEquals(SecureServer.UNVERIFIED_PACKET, secure.maxPacket(id))
        secure.shutdown()
    }

    // ── 3: web sayfasından erişim ──

    private fun request(line: String, headers: String, body: String = ""): String = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 5_000
        s.getOutputStream().write("$line HTTP/1.1\r\n$headers\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
        s.getInputStream().bufferedReader().readText()
    }

    @Test
    fun webPagesCannotReachTheServer() = run {
        val rebound = request("GET /ping", "Host: kotu-site.example:$port")
        assertTrue(" 403 " in rebound.lines().first(), rebound)
        assertFalse("receiver" in rebound)
        val start = """{"requesterId":"r","fileMetadata":{"id":"a","name":"n","totalSize":1,"chunkSize":16384,"totalChunks":1,"mimeType":"x"}}"""
        for (h in listOf("Host: kotu-site.example", "Host: 127.0.0.1:$port\r\nOrigin: http://kotu-site.example"))
            assertTrue(" 403 " in request("POST /transfer/start", "$h\r\nContent-Type: application/json", start).lines().first())
        assertEquals(0, prompts.size)
        assertTrue(" 200 " in request("GET /ping", "Host: 127.0.0.1:$port").lines().first())
    }

    @Test
    fun onlyAddressesAndLocalNamesAreAccepted() {
        for (h in listOf(null, "192.168.1.5:8765", "[fe80::1]:8765", "localhost", "pc:8765", "Pc.local:8765")) assertFalse(isFromWebPage(h, null), "$h")
        for (h in listOf("kotu.example", "192.168.1.5.kotu.example:8765", "kotu.example.", "pc.local.kotu.example")) assertTrue(isFromWebPage(h, null), h)
        assertTrue(isFromWebPage("192.168.1.5", "null"))
    }

    // ── 4: eşleştirme kodunun ağdan bulunması ──

    @Test
    fun pairingCodeNeverCrossesTheNetworkInPlain() = run {
        confirmCodes()
        val seen = java.util.concurrent.CopyOnWriteArrayList<Pair<Boolean, String?>>()
        val guarded = FileTransferEngine(PeerApi(client), "receiver") { "739154" }
        ui.launch { guarded.incomingRequests.collect { it.answer.complete(true) } }
        until("dinleyici") { guarded.incomingRequests.subscriptionCount.value > 0 }
        server.onTransferRequest = { r, h, enc -> seen.add(enc to r.auth); guarded.acceptTransfer(r, out.path, h, enc) }
        server.onSessionCheck = { guarded.isSessionKnown(it) }
        server.onChunkReceived = { s, i, d, h -> guarded.receiveChunk(s, i, d, h) }
        val right = engine(1_000, "739154")
        val wrong = engine(1_000, "111111")
        try {
            val f = file(100_000)
            val refusal = assertFailsWith<TransferRejectedException> { right.sendFile(peer, right.prepareMetadata(f), f) {} }
            assertTrue("Şifreli gönder" in refusal.message!!, refusal.message)
            assertEquals(false to null, seen.single())
            assertFailsWith<TransferRejectedException> { wrong.sendFile(peer, wrong.prepareMetadata(f), f, encrypt = true) {} }
            right.sendFile(peer, right.prepareMetadata(f), f, encrypt = true) {}
            assertEquals(100_000, File(out, f.name).length())
        } finally {
            right.shutdown(); wrong.shutdown(); guarded.shutdown()
        }
    }

    // ── 5: sahte cihaz duyuruları ──

    @Test
    fun fakeAnnouncementsCannotFloodTheList() = run {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        try {
            val d = PeerDiscoveryService("ben", "Ben", "test", 1, "127.0.0.1", PeerApi(client), scope)
            fun announce(host: String, id: String, port: Int = 1, name: String = "x") = d.handleDiscoveredPeer(host, PeerAnnounce(id, name, "test", port))
            d.addManualPeer(Peer("elle", "Elle", "127.0.0.9", 9, "test", isOnline = false))
            announce("127.0.0.1", "receiver", port, "Salon\u202E\n" + "A".repeat(500))
            until("gerçek cihaz") { d.knownPeers.value.any { it.id == "receiver" && it.isOnline } }
            val name = d.knownPeers.value.first { it.id == "receiver" }.name
            assertTrue(name.length <= 64 && name.none { it == '\u202E' || it == '\n' }, name)

            repeat(50) { announce("127.0.0.3", "tek$it") }
            until("tek adres") { d.knownPeers.value.any { it.id == "tek49" } }
            assertEquals(P2PConfig.MAX_PEERS_PER_HOST, d.knownPeers.value.count { it.host == "127.0.0.3" })

            repeat(2_000) { announce("127.1.${it / 250}.${it % 250 + 1}", "sahte$it") }
            until("yağmur") { d.knownPeers.value.any { it.id == "sahte1999" } }
            val list = d.knownPeers.value
            assertEquals(P2PConfig.MAX_PEERS, list.size)
            assertTrue(list.any { it.id == "receiver" && it.isOnline } && list.any { it.id == "elle" })

            for (bad in listOf("", "a b", "../x", "x".repeat(65))) announce("127.0.0.4", bad)
            announce("127.0.0.4", "kapi", port = 70_000)
            delay(200)
            assertTrue(d.knownPeers.value.none { it.host == "127.0.0.4" })
        } finally {
            scope.cancel()
        }
    }

    // ── 6 ve 7: dosyanın işareti ve adı ──

    @Test
    fun receivedProgramsAreMarkedAndSpecialNamesAreHarmless() = run {
        for (n in listOf("kurulum.exe", "NUL", "desktop.ini")) {
            val f = file(20_000, "kaynak").copy(name = n)
            sender.sendFile(peer, sender.prepareMetadata(f), f) {}
        }
        assertEquals(setOf("kurulum.exe", "_NUL", "_desktop.ini"), out.list()!!.toSet())
        assertContentEquals(ByteArray(20_000) { (it * 13).toByte() }, File(out, "_NUL").readBytes())
        assertTrue(prompts.any { r -> r.files.any { it.path == "_NUL" } })   // onay ekranı da kaydedilecek adı gösterir
        if ("windows" in System.getProperty("os.name").lowercase())
            assertTrue("ZoneId=3" in File(out, "kurulum.exe:Zone.Identifier").readText())
    }
}
