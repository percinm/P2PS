package org.percin.p2ps.direct

import kotlinx.coroutines.*
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.secure.SecureClient
import org.percin.p2ps.server.P2PServer
import org.percin.p2ps.transfer.*
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

/** Hızlı doğrudan bağlantı: seçim kuralı ile sahte bir Wi-Fi üstünde gerçek HTTP'li geçiş, dönüş ve kopma. */
class DirectTransferTest : TransferPairTest() {
    /** Yeni ağdaki adres: aynı sunucuya başka bir yerel adresten ulaşılır (macOS'ta yalnızca 127.0.0.1 vardır). */
    private val fastHost = if ("mac" in System.getProperty("os.name").lowercase()) "127.0.0.1" else "127.0.0.2"

    override val receiverIdleMs: Long get() = 20_000   // gerçekte de göndericinin beklemesinden uzundur

    private inner class FakeNetwork(val caps: DirectCaps) : DirectNetwork {
        val log = CopyOnWriteArrayList<String>()
        @Volatile var fail: String? = null
        @Volatile var stuck = false
        override suspend fun capabilities() = caps
        override suspend fun host(bands: List<Int>): DirectCredentials {
            log.add("yayın ${bands.first()}")
            fail?.let { throw DirectException(it) }
            return DirectCredentials(DirectCredentials.newSsid(), DirectCredentials.newPassphrase(), fastHost, band = bands.first())
        }
        override suspend fun join(credentials: DirectCredentials) {
            log.add("katıl ${credentials.band}")
            if (stuck) awaitCancellation()
            fail?.let { throw DirectException(it) }
        }
        override suspend fun leave() { log.add("dön") }
    }

    private val both = DirectCaps(listOf(5), listOf(5), hostKeepsInternet = true)
    private val joinOnly = DirectCaps(emptyList(), listOf(6, 5))
    private var senderNet = FakeNetwork(both)
    private var receiverNet = FakeNetwork(joinOnly)
    private val arrivals = DirectArrivals()
    private val senderPort = ServerSocket(0).use { it.localPort }
    private val senderServer = P2PServer("sender", "Gönderen", senderPort).apply { onDirectArrived = arrivals::arrived }
    private val notices = CopyOnWriteArrayList<String>()
    private lateinit var engine: FileTransferEngine
    private lateinit var direct: DirectReceiver

    private suspend fun prepare(minGain: Double = 0.0, minBytes: Long = 0, silenceMs: Long = 2_000, net: DirectNetwork = senderNet, receiverSide: DirectNetwork = receiverNet) {
        senderServer.start()
        for (p in listOf(senderCodes, receiverCodes)) ui.launch { p.current.collect { it?.answer?.complete(true) } }
        direct = DirectReceiver(receiverSide, receiver, port, PeerApi(client)::announceArrival, silenceMs)
        server.onDirect = direct::handle
        engine = FileTransferEngine(
            PeerApi(client), "sender", secureClient = SecureClient(client, senderTrust, "sender", "Gönderen", senderCodes),
            directSender = DirectSender(net, arrivals, senderPort, joinTimeoutMs = 3_000, minGain = minGain),
            reconnectMs = 8_000, directMinBytes = minBytes
        )
        ui.launch { engine.sendNotice.collect { if (it != null) notices.add(it) } }
        until("dinleyiciler") {
            listOf(senderCodes.current, receiverCodes.current, engine.sendNotice).all { it.subscriptionCount.value > 0 }
        }
    }

    @AfterTest
    fun stopSender() {
        senderServer.stop()
        if (::engine.isInitialized) { engine.shutdown(); direct.shutdown() }
    }

    private fun file(size: Int = 8_000_000): PickedFile {
        val f = File(newTempDir().toString(), "video.mp4").apply { writeBytes(ByteArray(size) { (it * 17).toByte() }) }
        return PickedFile(f.name, f.length(), "video/mp4", f.path)
    }

    private suspend fun send(f: PickedFile, encrypt: Boolean = true, on: Boolean = true) =
        engine.sendFile(peer, engine.prepareMetadata(f), f, encrypt, on) {}

    private fun assertReceived(f: PickedFile, name: String = f.name) =
        assertContentEquals(File(f.absolutePath).readBytes(), File(out, name).readBytes())

    private suspend fun assertBothReturned() {
        assertEquals("dön", senderNet.log.last())
        until("alıcının dönüşü") { receiverNet.log.lastOrNull() == "dön" }
    }

    // ── Seçim ──

    @Test
    fun highestCommonBandWins() {
        val six = DirectCaps(listOf(6, 5), listOf(6, 5))
        assertEquals(DirectPlan(true, listOf(6, 5)), chooseDirectPlan(six, joinOnly))
        assertEquals(DirectPlan(false, listOf(6, 5)), chooseDirectPlan(DirectCaps(listOf(5), listOf(6, 5)), six))
        assertEquals(DirectPlan(true, listOf(5)), chooseDirectPlan(six, DirectCaps(joinBands = listOf(5))))
        assertNull(chooseDirectPlan(joinOnly, joinOnly))   // ikisi de yayın açamıyor
        assertNull(chooseDirectPlan(DirectCaps(listOf(2), listOf(2)), DirectCaps(listOf(2), listOf(2))))
        assertNull(chooseDirectPlan(six.copy(wired = true), six.copy(wired = true)))
    }

    @Test
    fun equalBandPrefersKeepingInternet() {
        val plain = DirectCaps(listOf(5), listOf(5))
        assertEquals(false, chooseDirectPlan(plain, both)?.localHosts)
        assertEquals(true, chooseDirectPlan(both, plain)?.localHosts)
        assertEquals(false, chooseDirectPlan(plain.copy(wired = true), plain)?.localHosts)   // kablolu olan katılır
    }

    @Test
    fun credentialsCannotInjectCommands() {
        val ok = DirectCredentials(DirectCredentials.newSsid(), DirectCredentials.newPassphrase(), "192.168.49.1", 8765)
        assertTrue(ok.isValid())
        for (good in listOf("Ayşe'nin iPhone’u", "Ali & Ayşe")) assertTrue(ok.copy(ssid = good).isValid(), good)
        for (bad in listOf("", "a\nb", "a\u0000b", "--help", "ş".repeat(17))) assertFalse(ok.copy(ssid = bad).isValid(), bad)
        for (bad in listOf("kısa", "1234567", "-yes12345", "şifreşifre", "a\nbcdefgh")) assertFalse(ok.copy(passphrase = bad).isValid(), bad)
        assertFalse(ok.copy(host = "evil.example").isValid())
        assertFalse(ok.copy(host = "999.1.1.1").isValid())
    }

    @Test
    fun capsLine() {
        assertEquals(DirectCaps(listOf(5), listOf(6, 5), true, false), parseCaps("yayin=5 katil=6,5 internet=1 kablo=0"))
        assertEquals(DirectCaps(wired = true), parseCaps("yayin= katil= internet=0 kablo=1"))
    }

    // ── Aktarım ──

    @Test
    fun senderHostsAndBothReturn() = run {
        prepare()
        val f = file()
        send(f)
        assertReceived(f)
        assertTrue(prompts.single().direct)
        assertBothReturned()
        assertEquals(listOf("yayın 5", "dön"), senderNet.log)
        assertEquals(listOf("katıl 5", "dön"), receiverNet.log)
        assertTrue(notices.any { "açık" in it }, "$notices")
    }

    @Test
    fun receiverHostsWhenSenderCannot() = run {
        senderNet = FakeNetwork(joinOnly); receiverNet = FakeNetwork(both)
        prepare()
        val f = file()
        send(f)
        assertReceived(f)
        assertBothReturned()
        assertEquals(listOf("katıl 5", "dön"), senderNet.log)
        assertEquals(listOf("yayın 5", "dön"), receiverNet.log)
    }

    /** Dosya şifresiz gitse de ağ bilgisi şifreli kanaldan gider. */
    @Test
    fun plainFileStillNegotiatesSecurely() = run {
        prepare()
        val f = file()
        send(f, encrypt = false)
        assertReceived(f)
        assertFalse(prompts.single().encrypted)
        assertNotNull(receiverTrust.find("sender"))
        assertTrue("yayın 5" in senderNet.log)
    }

    @Test
    fun batchUsesOneSwitch() = run {
        prepare()
        val src = source("a.bin" to 3_000_000, "b/c.bin" to 2_000_000, "d.txt" to 10)
        val files = src.walk().filter { it.isFile }.map {
            PickedFile(it.name, it.length(), "", it.path, relativePath = "Tatil/" + it.relativeTo(src).invariantSeparatorsPath)
        }.toList()
        engine.sendBatch(peer, files, encrypt = true, direct = true) {}
        assertSameTree(src)
        assertBothReturned()
        assertEquals(listOf("yayın 5", "dön"), senderNet.log)
    }

    @Test
    fun offOrSmallStaysOnCurrentNetwork() = run {
        prepare(minBytes = 100_000_000)
        send(file())
        assertTrue(notices.any { "küçük" in it })
        send(file(7_000_000), on = false)
        assertTrue(senderNet.log.isEmpty() && receiverNet.log.isEmpty())
    }

    @Test
    fun declinedByReceiverStaysOnCurrentNetwork() = run {
        prepare()
        server.onTransferRequest = { r, h, e -> receiver.acceptTransfer(r.copy(direct = false), out.path, h, e) }
        val f = file()
        send(f)
        assertReceived(f)
        assertTrue(senderNet.log.isEmpty() && receiverNet.log.isEmpty())
        assertTrue(notices.any { "izin vermedi" in it }, "$notices")
    }

    @Test
    fun slowerNetworkFallsBack() = run {
        prepare(minGain = 1e9)
        val f = file()
        send(f)
        assertReceived(f)
        assertTrue(notices.any { "daha hızlı çıkmadı" in it }, "$notices")
        assertBothReturned()
    }

    @Test
    fun failedJoinFallsBack() = run {
        prepare()
        receiverNet.fail = "Ağa bağlanılamadı"
        val f = file()
        send(f)
        assertReceived(f)
        assertTrue(notices.any { "süre doldu" in it }, "$notices")
        assertBothReturned()
    }

    @Test
    fun droppedConnectionResumesByItself() = run {
        prepare()
        val f = file(20_000_000)
        var cut = false
        beforeChunk = { n -> if (n == 8) { cut = true; Thread { server.stop() }.start() } }
        val job = async(Dispatchers.Default) { send(f) }
        until("kopma") { cut }
        delay(4_000)
        assertTrue(job.isActive, "beklemeliydi: $notices")
        server.start()
        job.await()
        assertReceived(f)
        assertEquals(1, prompts.size)
        assertTrue(notices.any { "koptu" in it }, "$notices")
        assertBothReturned()
    }

    @Test
    fun turnedOnDuringTransferAsksReceiver() = run {
        prepare()
        ui.launch { direct.consent.collect { it?.answer?.complete(true) } }
        until("izin ekranı") { direct.consent.subscriptionCount.value > 0 }
        val f = file(20_000_000)
        beforeChunk = { Thread.sleep(60) }
        val job = async(Dispatchers.Default) { send(f, on = false) }
        until("parçalar") { chunks.get() >= 3 }
        engine.setDirect(true)
        job.await()
        assertReceived(f)
        assertEquals(1, prompts.size)
        assertBothReturned()
        assertEquals(listOf("yayın 5", "dön"), senderNet.log)
    }

    @Test
    fun turnedOffDuringTransferReturnsAndContinues() = run {
        prepare()
        val f = file(20_000_000)
        beforeChunk = { Thread.sleep(60) }
        val job = async(Dispatchers.Default) { send(f) }
        until("parçalar") { chunks.get() >= 3 }
        engine.setDirect(false)
        until("dönüş") { senderNet.log.last() == "dön" }
        assertTrue(job.isActive, "aktarım sürüyor olmalıydı")
        job.await()
        assertReceived(f)
        assertEquals(1, prompts.size)
        assertBothReturned()
    }

    @Test
    fun cancelRestoresBothNetworks() = run {
        prepare()
        beforeChunk = { Thread.sleep(50) }
        val job = launch(Dispatchers.Default) { send(file(20_000_000)) }
        until("parçalar") { chunks.get() >= 3 }
        job.cancelAndJoin()
        assertBothReturned()
    }

    /** Gönderici haber vermeden kaybolursa alıcı kendiliğinden eski ağına döner. */
    @Test
    fun silentSenderReleasesReceiver() = run {
        prepare(silenceMs = 300)
        val link = SecureClient(client, senderTrust, "sender", "Gönderen", senderCodes).connect(peer)
        val f = file()
        val request = org.percin.p2ps.model.TransferStartRequest("sender", engine.prepareMetadata(f), direct = true)
        val id = PeerApi(client).startTransferSession(peer, request, link).getOrThrow().sessionId
        DirectSender(senderNet, arrivals, senderPort, minGain = 0.0).connect(peer, link, id)
        assertEquals(listOf("katıl 5"), receiverNet.log)
        until("alıcının dönüşü") { receiverNet.log.last() == "dön" }
    }

    @Test
    fun strangerCannotSwitchNetwork() = run {
        prepare()
        val link = SecureClient(client, senderTrust, "sender", "Gönderen", senderCodes).connect(peer)
        assertFails { DirectSender(senderNet, arrivals, senderPort, minGain = 0.0).connect(peer, link, "uydurma") }
        assertTrue(receiverNet.log.isEmpty())
        arrivals.expect("gizli")
        assertFalse(PeerApi(client).announceArrival(DirectCredentials("a", "b", "127.0.0.1", senderPort, token = "tahmin")))
    }

    // ── Kullanıcının açtığı erişim noktası ──

    private val guide = HotspotGuide("", listOf("aç"), "kapat", fastHost, priority = 2)
    private val login = HotspotLogin("Ayşe'nin iPhone’u", "abcd 1234")
    private var saved = HotspotLogin("", "")

    /** Ekrandaki kullanıcı: bilgileri girer; [opens] değilse ikinci adımda vazgeçer. */
    private suspend fun user(hotspot: ManualHotspot, answer: HotspotLogin? = login, opens: Boolean = true, seen: MutableList<HotspotStep?> = CopyOnWriteArrayList()) {
        ui.launch {
            hotspot.step.collect { s ->
                seen.add(s)
                if (s is HotspotStep.Enter) s.answer.complete(answer)
                if (s is HotspotStep.Open && !opens) s.aborted.complete(Unit)
            }
        }
        until("ekran") { seen.isNotEmpty() }
    }

    @Test
    fun manualHostOnlyWhenNothingElseWorks() {
        val iphone = DirectCaps(manualHost = 2)
        val mac = DirectCaps(joinBands = listOf(5), manualHost = 1)
        assertEquals(DirectPlan(true, listOf(5), manual = true), chooseDirectPlan(iphone, mac))
        assertEquals(DirectPlan(false, listOf(5), manual = true), chooseDirectPlan(mac, iphone))
        assertEquals(DirectPlan(false, listOf(5)), chooseDirectPlan(iphone.copy(joinBands = listOf(5)), both))   // karşısı kendisi açar
        assertNull(chooseDirectPlan(iphone, iphone))   // katılacak kimse yok
    }

    @Test
    fun senderOpensOwnHotspot() = run {
        val hotspot = ManualHotspot(FakeNetwork(DirectCaps()), guide, { saved }, { saved = it })
        val seen = CopyOnWriteArrayList<HotspotStep?>()
        prepare(net = hotspot)
        user(hotspot, seen = seen)
        val f = file()
        send(f)
        assertReceived(f)
        assertEquals(login, saved)
        until("alıcının dönüşü") { receiverNet.log == listOf("katıl 5", "dön") }
        assertEquals<HotspotStep?>(HotspotStep.Close, hotspot.step.value)   // kapatması hatırlatılır
        assertTrue(seen.any { it is HotspotStep.Open })
        hotspot.dismissClose()
        assertNull(hotspot.step.value)
    }

    @Test
    fun receiverOpensOwnHotspot() = run {
        val hotspot = ManualHotspot(FakeNetwork(DirectCaps()), guide, { saved }, { saved = it })
        prepare(receiverSide = hotspot)
        user(hotspot)
        val f = file()
        send(f)
        assertReceived(f)
        assertEquals("dön", senderNet.log.last())
        until("hatırlatma") { hotspot.step.value == HotspotStep.Close }
    }

    @Test
    fun givingUpStaysOnCurrentNetwork() = run {
        for (entered in listOf(false, true)) {
            val hotspot = ManualHotspot(FakeNetwork(DirectCaps()), guide, { saved }, { saved = it })
            receiverNet.stuck = true   // yayın açılmadığı için bağlanamaz
            if (entered) { senderServer.stop(); engine.shutdown(); direct.shutdown() }
            prepare(net = hotspot)
            user(hotspot, answer = login.takeIf { entered }, opens = false)
            val f = file(if (entered) 7_000_000 else 6_000_000)
            send(f)
            assertNull(hotspot.step.value)
        }
        assertTrue(notices.any { "açılmadı" in it } && notices.any { "vazgeçtiniz" in it }, "$notices")
    }

    /** Kullanıcı beklerken anahtarı kapatırsa aktarım hemen sürer. */
    @Test
    fun switchingOffEndsWaiting() = run {
        val hotspot = ManualHotspot(FakeNetwork(DirectCaps()), guide, { saved }, { saved = it })
        receiverNet.stuck = true
        prepare(net = hotspot)
        user(hotspot)
        val f = file()
        val job = async(Dispatchers.Default) { send(f) }
        until("bekleme") { hotspot.step.value is HotspotStep.Open }
        engine.setDirect(false)
        job.await()
        assertReceived(f)
    }

    @Test
    fun oneNetworkForBothRoles() = run {
        val real = FakeNetwork(both)
        val shared = SharedNetwork(real)
        val a = shared.user()
        val b = shared.user()
        a.host(listOf(5))
        assertEquals(DirectCaps(), b.capabilities())
        assertFailsWith<DirectException> { b.host(listOf(5)) }
        b.leave()
        assertEquals(listOf("yayın 5"), real.log)
        a.leave()
        b.host(listOf(5))
        assertEquals(listOf("yayın 5", "dön", "yayın 5"), real.log)
    }
}
