package org.percin.p2ps.transfer

import kotlinx.coroutines.*
import okio.Path.Companion.toPath
import org.percin.p2ps.model.TransferStartRequest
import java.io.File
import kotlin.test.*

class PartialFilesTest : TransferPairTest() {
    private val content = testContent()
    private fun req(rel: String? = null) = TransferStartRequest("sender", testMetadata(content), relativePath = rel)

    private suspend fun half(rel: String? = null): String {
        val r = receiver.acceptTransfer(req(rel), out.path)
        assertTrue(r.accepted, r.reason)
        for (i in 0..1) assertTrue(receiver.receiveChunk(r.sessionId, i, chunkOf(content, i), sha(chunkOf(content, i))).success)
        return r.sessionId
    }

    private suspend fun finish(rel: String? = null) {
        val r = receiver.acceptTransfer(req(rel), out.path)
        assertEquals(listOf(0, 1), r.receivedChunks)
        assertTrue(receiver.receiveChunk(r.sessionId, 2, chunkOf(content, 2), sha(chunkOf(content, 2))).success)
    }

    private fun names() = out.walk().filter { it.isFile }.map { it.name }.sorted().toList()

    @Test
    fun partialKeepsTempNameIsListedAndResumes() = run {
        val sid = half("Klasör/dosya.bin")
        receiver.refreshPartials(out.path)
        assertEquals(emptyList(), receiver.partialFiles.value)            // sürerken listelenmez
        assertEquals(listOf("dosya.bin.p2ppart"), names())                // küçük dosyanın kaydı ancak yarım kalınca yazılır
        receiver.cancelTransfer(sid)
        until("liste") { receiver.partialFiles.value.size == 1 }
        val p = receiver.partialFiles.value.single()
        assertEquals("dosya.bin", p.name)
        assertEquals(2 * TEST_CHUNK, p.receivedBytes)
        assertEquals(content.size.toLong(), p.totalSize)

        finish("Klasör/dosya.bin")
        assertEquals(listOf("dosya.bin"), names())
        assertContentEquals(content, File(out, "Klasör/dosya.bin").readBytes())
        receiver.refreshPartials()
        assertEquals(emptyList(), receiver.partialFiles.value)
    }

    @Test
    fun deleteRemovesOnlyThePartial() = run {
        File(out, "dosya (1).bin").writeText("benim")
        receiver.cancelTransfer(half())
        until("liste") { receiver.partialFiles.value.size == 1 }
        receiver.deletePartial(receiver.partialFiles.value.single())
        assertEquals(emptyList(), receiver.partialFiles.value)
        assertEquals(listOf("dosya (1).bin"), names())
    }

    @Test
    fun activeTransferCannotBeDeleted() = run {
        half()
        receiver.deletePartial(PartialFile(File(out, "dosya.bin").path, "dosya.bin", 1, 1, 1))
        assertEquals(listOf("dosya.bin.p2ppart"), names())
    }

    /** Sahte "eski sürüm" kaydı gönderip var olan dosyanın üzerine yazdırma denemesi. */
    @Test
    fun forgedMetaCannotOverwriteExistingFile() = run {
        File(out, "dosya.bin").writeText("benim")
        val m = testMetadata(content)
        val forged = "P2PMETA2\n${m.id}\n${m.totalSize}\n${m.chunkSize}\n".toByteArray()
        val f = receiver.acceptTransfer(TransferStartRequest("sender", testMetadata(forged, "f0", "dosya.bin.p2p.meta")), out.path)
        assertTrue(receiver.receiveChunk(f.sessionId, 0, forged, sha(forged)).success)
        val r = receiver.acceptTransfer(req(), out.path)
        for (i in 0..2) assertTrue(receiver.receiveChunk(r.sessionId, i, chunkOf(content, i), sha(chunkOf(content, i))).success)
        assertEquals("benim", File(out, "dosya.bin").readText())
        assertContentEquals(content, File(out, "dosya (1).bin").readBytes())
    }

    /** Aynı anda gelen, aynı adlı iki farklı küçük dosya birbirine karışmaz. */
    @Test
    fun sameNameInParallelGetsItsOwnFile() = run {
        val other = ByteArray(content.size) { 5 }
        val a = receiver.acceptTransfer(req(), out.path)
        val b = receiver.acceptTransfer(TransferStartRequest("sender", testMetadata(other, "bbb222")), out.path)
        for (i in 0..2) {
            assertTrue(receiver.receiveChunk(a.sessionId, i, chunkOf(content, i), sha(chunkOf(content, i))).success)
            assertTrue(receiver.receiveChunk(b.sessionId, i, chunkOf(other, i), sha(chunkOf(other, i))).success)
        }
        assertContentEquals(content, File(out, "dosya.bin").readBytes())
        assertContentEquals(other, File(out, "dosya (1).bin").readBytes())
        assertEquals(2, names().size)
    }

    @Test
    fun recordsSurviveRestart() = run {
        val log = File(newTempDir().toString(), "x/partials.json").path.toPath()
        val sub = File(out, "alt").apply { mkdirs() }.path.toPath() / "a.bin"
        val s = ReceiverSession("s", testMetadata(content), sub, okio.FileSystem.SYSTEM)
        s.open(); s.write(0, chunkOf(content, 0), sha(chunkOf(content, 0))); s.close()
        PartialStore(log).add(sub)
        assertEquals(listOf("a.bin"), PartialStore(log).list(null) { false }.map { it.name })
        File("$sub.p2ppart").delete()                                        // kullanıcı elle sildi
        assertEquals(0, PartialStore(log).list(null) { false }.size)
        assertFalse(File("$sub.p2p.meta").exists())
    }

    /** Önceki sürüm yarım dosyayı gerçek adıyla ve P2PMETA2 kaydıyla bırakıyordu. */
    @Test
    fun partialOfOldVersionIsListedAndResumed() = run {
        val m = testMetadata(content)
        File(out, "dosya.bin").writeBytes(chunkOf(content, 0) + chunkOf(content, 1))
        File(out, "dosya.bin.p2p.meta").writeText("P2PMETA2\n${m.id}\n${m.totalSize}\n${m.chunkSize}\n" + (0..1).joinToString("") { "$it ${sha(chunkOf(content, it))}\n" })
        receiver.refreshPartials(out.path)
        assertEquals(listOf("dosya.bin"), receiver.partialFiles.value.map { it.name })
        finish()
        assertEquals(listOf("dosya.bin"), names())
        assertContentEquals(content, File(out, "dosya.bin").readBytes())
    }

    /** Yarım parça silinip aynı adla başka dosya konduysa ona ne devam edilir ne de "yarım" denir. */
    @Test
    fun foreignFileWithSameNameIsNeverTouched() = run {
        receiver.cancelTransfer(half())
        until("liste") { receiver.partialFiles.value.size == 1 }
        File(out, "dosya.bin.p2ppart").delete()
        File(out, "dosya.bin").writeText("benim")
        val r = receiver.acceptTransfer(req(), out.path)
        for (i in 0..2) receiver.receiveChunk(r.sessionId, i, chunkOf(content, i), sha(chunkOf(content, i)))
        receiver.refreshPartials(out.path)
        assertEquals(emptyList(), receiver.partialFiles.value)
        assertEquals("benim", File(out, "dosya.bin").readText())
        assertContentEquals(content, File(out, "dosya (1).bin").readBytes())
    }

    /** Aktarım sürerken aynı adda dosya oluşursa üzerine yazılmaz. */
    @Test
    fun nameTakenDuringTransferIsNotOverwritten() = run {
        val sid = half()
        File(out, "dosya.bin").writeText("benim")
        assertTrue(receiver.receiveChunk(sid, 2, chunkOf(content, 2), sha(chunkOf(content, 2))).success)
        assertEquals("benim", File(out, "dosya.bin").readText())
        assertContentEquals(content, File(out, "dosya (1).bin").readBytes())
        assertEquals(2, names().size)
    }
}
