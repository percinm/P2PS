package org.percin.p2ps.transfer

import kotlinx.coroutines.*
import org.percin.p2ps.discovery.DiscoveryViewModel
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.settings.PreferencesStore
import org.percin.p2ps.settings.SettingsManager
import java.io.File
import java.util.prefs.Preferences
import kotlin.test.*

/** "Yarım kalanlar" kartının bütün yolu: ViewModel, kayıtlar, motor ve gerçek HTTP. Kullanıcının ayarlarına dokunmaz. */
class ResumeFromUiTest : TransferPairTest() {
    private val prefs = Preferences.userRoot().node("org.percin.p2ps.test-${System.nanoTime()}")
    private val data = File(newTempDir().toString())

    @AfterTest
    fun cleanPrefs() { prefs.removeNode(); Preferences.userRoot().flush() }

    private suspend fun app(): DiscoveryViewModel {
        val vm = DiscoveryViewModel(SettingsManager(PreferencesStore(prefs)), data.path, startNetwork = false)
        until("açılış") { vm.engine.value != null && vm.discoveryService != null }
        vm.discoveryService!!.addManualPeer(peer)
        until("cihaz") { vm.peers.value.isNotEmpty() }
        return vm
    }

    private fun logs() = data.list().orEmpty().filter { it.startsWith("sent-") }

    @Test
    fun changedFolderResumesWithOneTapAndSendsOnlyWhatIsNeeded() = run {
        val src = source("a.bin" to 700_000, "b.bin" to 6_000_000, "c.bin" to 1_000)
        val vm = app()
        vm.selectFolder(src.path)
        until("tarama") { vm.sendUiState.selection != null && !vm.sendUiState.isScanning }
        vm.sendUiState.selectedPeer = peer
        var recorded = 0
        beforeChunk = {
            if (it == 1) recorded = PendingTransferStore(SettingsManager(PreferencesStore(prefs))).all().size   // ani kapanmada kalacak kayıt
            if (it == 8) vm.cancelSend()
        }
        vm.startSend()
        until("iptal") { vm.sendUiState.transferStatus.startsWith("❌") }
        assertEquals(1, recorded)
        until("yüzde") { (vm.pendingTransfers.value.singleOrNull()?.sentBytes ?: 0L) > 700_000L }
        assertEquals(1, logs().size)
        until("alıcı kapandı") { receiver.activeReceiveSessionId.value == null }

        // Klasör değişti; uygulama yeniden açıldı
        File(src, "0-yeni.bin").writeBytes(ByteArray(5_000) { 9 })
        beforeChunk = {}; chunks.set(0); prompts.clear()
        val vm2 = app()
        vm2.resumePending(vm2.pendingTransfers.value.single())
        until("bitiş") { vm2.sendUiState.transferStatus.startsWith("✅") }
        assertSameTree(src)                                            // "(1)" kopyası yok
        assertEquals(listOf("0-yeni.bin", "b.bin", "c.bin"), prompts.single().files.map { it.path.substringAfter('/') })
        assertTrue(chunks.get() < 14, "${chunks.get()} parça")
        assertEquals(emptyList(), vm2.pendingTransfers.value)
        assertEquals(emptyList(), logs())
    }

    @Test
    fun editedFileIsSentAgain() = run {
        val src = source("a.txt" to 10, "b.bin" to 3_000_000)
        val vm = app()
        vm.selectFiles(listOf("a.txt", "b.bin").map { File(src, it) }.map { PickedFile(it.name, it.length(), "x", it.path, modifiedAt = it.lastModified()) })
        vm.sendUiState.selectedPeer = peer
        beforeChunk = { if (it == 4) vm.cancelSend() }
        vm.startSend()
        until("iptal") { vm.sendUiState.transferStatus.startsWith("❌") }
        until("alıcı kapandı") { receiver.activeReceiveSessionId.value == null }
        File(src, "a.txt").apply { writeText("yeni içerik"); setLastModified(System.currentTimeMillis() + 5_000) }
        beforeChunk = {}
        until("kayıt") { vm.pendingTransfers.value.size == 1 }
        vm.resumePending(vm.pendingTransfers.value.single())
        until("bitiş") { vm.sendUiState.transferStatus.startsWith("✅") }
        assertEquals("yeni içerik", File(out, "a (1).txt").readText())   // eskisinin üzerine yazılmaz
        assertContentEquals(File(src, "b.bin").readBytes(), File(out, "b.bin").readBytes())
        assertEquals(emptyList(), vm.pendingTransfers.value)
    }

    @Test
    fun singleFileResumesAndOfflinePeerIsAwaited() = run {
        val f = File(source("tek.bin" to 5_000_000), "tek.bin")
        val vm = app()
        vm.selectFiles(listOf(PickedFile(f.name, f.length(), "x", f.path)))
        vm.sendUiState.selectedPeer = peer
        beforeChunk = { if (it == 5) vm.cancelSend() }
        vm.startSend()
        until("iptal") { vm.sendUiState.transferStatus.startsWith("❌") }
        until("alıcı kapandı") { receiver.activeReceiveSessionId.value == null }
        beforeChunk = {}
        until("kayıt") { vm.pendingTransfers.value.size == 1 }
        val item = vm.pendingTransfers.value.single()

        val offline = DiscoveryViewModel(SettingsManager(PreferencesStore(prefs)), data.path, startNetwork = false)
        until("açılış") { offline.engine.value != null }
        offline.resumePending(item)
        until("seçim") { offline.sendUiState.selection != null }
        delay(100)
        assertFalse(offline.sendUiState.isTransferring)
        assertTrue("çevrimdışı" in offline.sendUiState.transferStatus)

        vm.resumePending(item)
        until("bitiş") { vm.sendUiState.transferStatus.startsWith("✅") }
        assertContentEquals(f.readBytes(), File(out, "tek.bin").readBytes())
        assertEquals(listOf("tek.bin"), out.list()!!.toList())
        assertEquals(emptyList(), vm.pendingTransfers.value)
    }
}
