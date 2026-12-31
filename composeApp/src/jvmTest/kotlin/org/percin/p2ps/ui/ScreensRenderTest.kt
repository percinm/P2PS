package org.percin.p2ps.ui

import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.unit.Density
import org.jetbrains.skia.EncodedImageFormat
import org.percin.p2ps.AppFrame
import org.percin.p2ps.Page
import org.percin.p2ps.discovery.ReceiveUiState
import org.percin.p2ps.discovery.SelfInfo
import org.percin.p2ps.discovery.SendUiState
import org.percin.p2ps.model.BatchEntry
import org.percin.p2ps.model.Peer
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.picker.toBatchEntry
import org.percin.p2ps.secure.PairingPrompt
import org.percin.p2ps.secure.TrustStore
import org.percin.p2ps.settings.SettingsManager
import org.percin.p2ps.transfer.IncomingRequest
import org.percin.p2ps.transfer.MemoryStore
import org.percin.p2ps.transfer.PartialFile
import org.percin.p2ps.transfer.PendingTransfer
import org.percin.p2ps.transfer.Selection
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Ekranları çizer; çökme olmadığını denetler ve görüntüleri build/screens klasörüne bırakır. */
class ScreensRenderTest {
    private val self = SelfInfo("Pixel 8", "192.168.1.24")
    private val peers = listOf(
        Peer("1", "Salon bilgisayarı", "192.168.1.20", 8765, "JVM 21 (Windows 11)"),
        Peer("2", "Ayşe iPhone", "192.168.1.31", 8765, "iOS 26"),
        Peer("3", "Galaxy Tab", "192.168.1.40", 8765, "Android 16", isOnline = false)
    )
    private val pending = listOf(PendingTransfer("k", "1", "Salon bilgisayarı", "Yaz Tatili 2026", 300_000_000, "", folder = "/f", sentBytes = 100_000_000), PendingTransfer("f", "1", "Salon bilgisayarı", "fotoğraflar.zip", 96_000_000, "application/zip", "/x"))
    private val file = PickedFile("tatil-videosu.mp4", 260_046_848, "video/mp4", "/v")
    private val one = Selection(listOf(file))
    private val folder = Selection(List(128) { PickedFile("IMG_$it.jpg", 2_400_000, "image/jpeg", "/f/$it", relativePath = "Yaz Tatili 2026/IMG_$it.jpg") }, "/f", "Yaz Tatili 2026")
    private val several = Selection(List(3) { PickedFile("belge-$it.pdf", 900_000, "application/pdf", "/b/$it") })

    private fun shot(name: String, wide: Boolean = false, content: @Composable () -> Unit) {
        for (dark in listOf(false, true)) shot(if (dark) "$name-koyu" else name, wide, dark, content)
    }

    private fun shot(name: String, wide: Boolean, dark: Boolean, content: @Composable () -> Unit) {
        val (w, h) = if (wide) 1100 to 740 else 390 to 844
        val scene = ImageComposeScene(w, h, Density(1f)) { P2PSTheme(dark, content) }
        try {
            scene.render(0)
            val png = scene.render(2_000_000_000L).encodeToData(EncodedImageFormat.PNG)!!.bytes
            assertTrue(png.size > 2_000, "$name boş çizildi")
            File("build/screens").apply { mkdirs() }.resolve("$name.png").writeBytes(png)
        } finally {
            scene.close()
        }
    }

    private fun send(name: String, wide: Boolean, peers: List<Peer> = this.peers, setup: SendUiState.() -> Unit) = shot(name, wide) {
        AppFrame(Page.SEND, self, {}) { SendPage(SendUiState().apply(setup), peers, if (peers.isEmpty()) emptyList() else pending, false, null, it, SendActions()) }
    }

    private fun receive(name: String, wide: Boolean, self: SelfInfo = this.self, partials: List<PartialFile> = emptyList(), setup: ReceiveUiState.() -> Unit) = shot(name, wide) {
        AppFrame(Page.RECEIVE, self, {}) { ReceivePage(ReceiveUiState().apply(setup), self, "/storage/emulated/0/Download/P2PS", it, partials) {} }
    }

    @Test
    fun sendScreens() {
        for (wide in listOf(false, true)) {
            val s = if (wide) "genis" else "dar"
            send("gonder-$s", wide) { selection = one; selectedPeer = peers[0] }
            send("gonderiliyor-$s", wide) {
                selection = one; selectedPeer = peers[0]; isTransferring = true
                transferStatus = "Gönderiliyor"; transferProgress = 0.48f; transferSpeed = 18_400_000
            }
            send("gonder-hizli-$s", wide) { selection = one; selectedPeer = peers[0]; direct = true }
            send("gonderiliyor-hizli-$s", wide) {
                selection = one; selectedPeer = peers[0]; isTransferring = true; direct = true
                networkNotice = "Hızlı doğrudan bağlantı açık. Bitince eski Wi-Fi'a dönülecek."
                transferStatus = "Gönderiliyor"; transferProgress = 0.48f; transferSpeed = 88_400_000
            }
        }
        send("gonder-bos-dar", false, emptyList()) {}
        send("gonder-bos-genis", true) {}
        for (wide in listOf(false, true)) {
            val s = if (wide) "genis" else "dar"
            send("gonder-klasor-$s", wide) { selection = folder; selectedPeer = peers[0] }
            send("gonderiliyor-klasor-$s", wide) {
                selection = folder; selectedPeer = peers[0]; isTransferring = true; fileIndex = 42; currentFile = "IMG_41.jpg"
                transferStatus = "Gönderiliyor"; transferProgress = 0.33f; transferSpeed = 18_400_000
            }
        }
        send("gonder-coklu-dar", false) { selection = several }
        send("gonderildi-atlanan-dar", false) {
            selection = folder; selectedPeer = peers[0]; transferStatus = "✅ Tamamlandı!"; skippedFiles = List(5) { "Yaz Tatili 2026/IMG_$it.jpg" }
        }
        send("gonder-hata-dar", false) {
            selection = one; transferStatus = "❌ Hata"; showErrorDetail = true
            errorDetail = "Karşı taraf reddetti: Kullanıcı reddetti veya yanıt vermedi"
        }
        send("gonderildi-dar", false) { selection = one; selectedPeer = peers[0]; transferStatus = "✅ Tamamlandı!" }
    }

    @Test
    fun receiveScreens() {
        receive("al-dar", false) {}
        receive("al-genis", true) {}
        val halves = listOf(PartialFile("/a", "tatil-videosu.mp4", 260_046_848, 161_000_000, 161_000_000), PartialFile("/b", "çok-uzun-adlı-bir-sunum-dosyası-son-hali-2026.pdf", 13_000_000, 600_000, 700_000))
        receive("al-yarim-dar", false, partials = halves) {}
        receive("al-yarim-genis", true, partials = halves) {}
        receive("al-hata-dar", false, self = self.copy(error = "Address already in use: bind")) {}
        receive("aliniyor-dar", false) {
            isReceiving = true; activeFileName = "sunum-son.pdf"; receiveProgress = 1f; receiveSpeed = 9_000_000; activeSessionId = "s"
        }
        receive("aliniyor-klasor-dar", false) {
            isReceiving = true; activeFileName = "Yaz Tatili 2026"; currentFile = "IMG_41.jpg"; fileIndex = 42; fileCount = 128
            receiveProgress = 0.33f; receiveSpeed = 9_000_000; activeSessionId = "s"
        }
        receive("alindi-klasor-dar", false) { activeFileName = "Yaz Tatili 2026"; fileIndex = 126; fileCount = 128; receiveStatus = "✅ Tamamlandı" }
        receive("alindi-genis", true) { activeFileName = "sunum-son.pdf"; receiveStatus = "✅ Tamamlandı" }
        for (wide in listOf(false, true)) shot("istek-${if (wide) "genis" else "dar"}", wide) {
            IncomingRequestScreen("Salon bilgisayarı", IncomingRequest("1", listOf(BatchEntry("belgeler/2026/çok-uzun-bir-sunum-dosyası-adı-son-hali.pdf", 13_000_000))), "/storage/emulated/0/Download/P2PS") {}
        }
        for (wide in listOf(false, true)) shot("istek-klasor-${if (wide) "genis" else "dar"}", wide) {
            IncomingRequestScreen("Salon bilgisayarı", IncomingRequest("1", folder.files.map { it.toBatchEntry() }), "/storage/emulated/0/Download/P2PS") {}
        }
    }

    @Test
    fun settingsScreen() {
        val settings = SettingsManager(MemoryStore())
        val trust = TrustStore(settings).apply { add("1", "Salon bilgisayarı", ByteArray(65)); add("2", "Ayşe iPhone", ByteArray(65)) }
        shot("ayarlar-dar") { AppFrame(Page.SETTINGS, self, {}) { SettingsPage(settings, trust, true, {}, true, true) {} } }
        shot("ayarlar-genis", true) { AppFrame(Page.SETTINGS, self, {}) { SettingsPage(settings, TrustStore(SettingsManager(MemoryStore())), false, {}, false, true) {} } }
    }

    @Test
    fun encryptionScreens() {
        for (wide in listOf(false, true)) shot("dogrulama-${if (wide) "genis" else "dar"}", wide) { PairingScreen(PairingPrompt("482913", "Salon bilgisayarı")) {} }
        send("gonder-sifreli-dar", false) { selection = one; selectedPeer = peers[0]; encrypt = true }
        send("gonder-hep-sifreli-dar", false) { selection = one; selectedPeer = peers[0]; alwaysEncrypt = true }
        val guide = org.percin.p2ps.direct.MacHotspotGuide
        val login = org.percin.p2ps.direct.HotspotLogin("Ayşe'nin Mac'i", "ornek-sifre")
        shot("erisim-gir-dar") { HotspotEnterScreen(org.percin.p2ps.direct.HotspotStep.Enter(login), guide) }
        shot("erisim-ac-dar") { HotspotOpenScreen(org.percin.p2ps.direct.HotspotStep.Open(login), guide) }
        shot("istek-hizli-dar") { IncomingRequestScreen("Salon bilgisayarı", IncomingRequest("1", listOf(BatchEntry("video.mp4", 2_600_000_000)), direct = true), "/storage/emulated/0/Download/P2PS") {} }
        shot("istek-sifreli-dar") { IncomingRequestScreen("Salon bilgisayarı", IncomingRequest("1", listOf(BatchEntry("sunum.pdf", 13_000_000)), encrypted = true), "/storage/emulated/0/Download/P2PS") {} }
    }

    /** Yazı / zemin çiftleri iki temada da WCAG AA (4,5:1) sınırını geçmeli. */
    @Test
    fun textContrast() {
        fun ratio(a: Color, b: Color): Float {
            val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
            return (hi + 0.05f) / (lo + 0.05f)
        }
        for ((name, p) in listOf("açık" to LightPalette, "koyu" to DarkPalette)) {
            val pairs = listOf(
                p.ink to p.ground, p.ink to p.card, p.ink to p.soft, p.onInk to p.ink,
                p.muted to p.ground, p.muted to p.card, p.muted to p.soft,
                p.accent to p.ground, p.accent to p.card, Color.White to p.green,
                p.errorInk to p.errorSoft, p.errorInk to p.ground, P2PColors.OnLime to P2PColors.Lime
            )
            pairs.forEachIndexed { i, (fg, bg) -> assertTrue(ratio(fg, bg) >= 4.5f, "$name çift $i: ${ratio(fg, bg)}") }
        }
    }

    @Test
    fun labels() {
        assertEquals("1,5 KB", formatSize(1536))
        assertEquals("Windows", platformName("JVM 21 (Windows 11)"))
        assertEquals("Bilgisayar", platformName("Java 21"))
        assertEquals("Hata", plainStatus("❌ Hata"))
    }

    /** İstek ekranı belirdiği anda gelen dokunuş onay sayılmamalı; kısa süre sonra sayılmalı. */
    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun acceptButtonIsArmedAfterShortDelay() {
        val answers = mutableListOf<Boolean>()
        val scene = ImageComposeScene(390, 844, Density(1f)) {
            P2PSTheme { IncomingRequestScreen("X", IncomingRequest("x", listOf(BatchEntry("a.pdf", 1))), "/d") { answers.add(it) } }
        }
        fun click(x: Float, time: Long) {
            scene.sendPointerEvent(PointerEventType.Press, Offset(x, 794f), timeMillis = time)
            scene.sendPointerEvent(PointerEventType.Release, Offset(x, 794f), timeMillis = time + 50)
        }
        try {
            scene.render(0)
            click(290f, 10)
            assertEquals(emptyList(), answers)
            Thread.sleep(1_000)
            scene.render(1_000_000_000L)
            scene.render(1_100_000_000L)
            click(290f, 1_200)
            click(100f, 2_000)
            assertEquals(listOf(true, false), answers)
        } finally {
            scene.close()
        }
    }
}
