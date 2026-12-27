package org.percin.p2ps.transfer

import org.percin.p2ps.P2PConfig
import org.percin.p2ps.picker.DirectoryScanner
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.settings.PreferencesStore
import org.percin.p2ps.settings.SettingsManager
import java.io.File
import java.util.prefs.Preferences
import kotlin.test.*

class PendingAndSelectionTest {
    // Kullanıcının gerçek ayarlarına dokunmayan, test sonunda silinen düğüm
    private val prefs = Preferences.userRoot().node("org.percin.p2ps.test-${System.nanoTime()}")
    private val store = PendingTransferStore(SettingsManager(PreferencesStore(prefs)))

    @AfterTest
    fun tearDown() { prefs.removeNode(); Preferences.userRoot().flush() }

    private fun files(n: Int) = List(n) { PickedFile("dosya-$it.jpg", it.toLong(), "image/jpeg", "C:/Kullanıcılar/ayşe/Resimler/dosya-$it.jpg") }

    @Test
    fun longListsSurviveAndShrink() {
        val big = PendingTransfer("k", "p", "Ev", "500 dosya", 1, "", files = files(500), sentBytes = 7)
        store.add(big)
        assertEquals(listOf(big), PendingTransferStore(SettingsManager(PreferencesStore(prefs))).all())
        val small = PendingTransfer("f", "p", "Ev", "a", 1, "x", "/a")
        store.add(small)
        assertEquals(listOf(small, big), store.all())
        store.updateSent("f", "p", 5); store.updateSent("yok", "p", 5)
        assertEquals(listOf(5L, 7L), store.all().map { it.sentBytes })
        store.remove("k", "p"); store.remove("f", "p")
        assertEquals(emptyList(), store.all())
        store.add(small)
        assertEquals(listOf(small), store.all())
    }

    @Test
    fun progressUpdateDoesNotRewriteTheList() {
        store.add(PendingTransfer("k", "p", "Ev", "500 dosya", 1, "", files = files(500)))
        fun listValues() = prefs.keys().filter { it.startsWith("pending_transfers") }.associateWith { prefs.get(it, "") }
        val before = listValues()
        store.updateSent("k", "p", 42)
        assertEquals(before, listValues())
        assertEquals(42L, store.all().single().sentBytes)
    }

    @Test
    fun oldRecordIsStillRead() {
        prefs.put("pending_transfers", """[{"fileId":"f","peerId":"p","peerName":"Ev","name":"a","size":1,"mimeType":"x","absolutePath":"/a"}]""")
        val item = store.all().single()
        assertFalse(item.isBatch)
        assertTrue(Selection(listOf(item.toPickedFile())).matches(item))
        store.add(item.copy(fileId = "g"))
        assertEquals(listOf("g", "f"), store.all().map { it.fileId })
    }

    @Test
    fun selectionIdentity() {
        val three = Selection(files(3))
        assertEquals("3 dosya", three.title)
        assertNull(three.single)
        assertNotEquals(three.batchKey, Selection(files(4)).batchKey)
        val folder = Selection(files(1), "C:/x", "x")
        assertNull(folder.single)   // klasör, tek dosyası olsa da yolunu korur
        val grown = Selection(files(2), "C:/x", "x")
        assertEquals(folder.batchKey, grown.batchKey)
        assertEquals("eski", Selection(files(2), savedKey = "eski").batchKey)
    }

    @Test
    fun titles() {
        assertEquals("a.txt", titleFor(listOf("a.txt")))
        assertEquals("Tatil", titleFor(listOf("Tatil/a", "Tatil/b/c")))
        assertEquals("2 dosya", titleFor(listOf("Tatil/a", "Tatil2/b")))
        assertEquals("2 dosya", titleFor(listOf("a", "b")))
    }

    @Test
    fun scannerStopsAtLimitAndFailsOnMissingFolder() {
        val dir = File(newTempDir().toString(), "çok").apply { mkdirs() }
        assertEquals(0, DirectoryScanner.scan(dir.path).files.size)
        File(dir, "alt").mkdirs(); File(dir, "alt/a").writeText("x"); File(dir, "b").writeText("yy")
        val scan = DirectoryScanner.scan(dir.path)
        assertEquals("çok", scan.name)
        assertEquals(listOf("çok/alt/a" to 1L, "çok/b" to 2L), scan.files.map { it.relativePath to it.size })
        assertFails { DirectoryScanner.scan(File(dir, "yok").path) }
        assertTrue(P2PConfig.MAX_BATCH_FILES >= 1_000)
    }
}
