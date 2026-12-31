package org.percin.p2ps.transfer

import kotlinx.coroutines.*
import org.percin.p2ps.model.*
import org.percin.p2ps.picker.DirectoryScanner
import org.percin.p2ps.picker.PickedFile
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

/** İki motor arasında, gerçek HTTP sunucusu üzerinden toplu aktarım. */
class BatchTransferTest : TransferPairTest() {
    @Test
    fun folderIsReceivedWithOnePrompt() = run {
        val src = source("a.jpg" to 1_300_000, "alt/b.txt" to 10, "alt/boş.dat" to 0, "alt/derin/ç ö.bin" to 600_000)
        val files = DirectoryScanner.scan(src.path).files
        val done = mutableListOf<String>()
        val sent = CopyOnWriteArrayList<TransferState>()
        assertEquals(emptyList(), sender.sendBatch(peer, files, onFileSent = { done.add(it.name) }) { sent.add(it) })

        assertSameTree(src)
        assertEquals(1, prompts.size)
        assertEquals("Tatil", prompts[0].title)
        assertEquals(files.map { it.relativePath to it.size }, prompts[0].files.map { it.path to it.size })
        assertEquals(files.map { it.name }, done)
        assertEquals(1f, sent.last().progress)
        until("bitiş") { states.lastOrNull()?.progress == 1f }
        assertEquals(1, states.count { it.progress >= 1f })   // ara dosyalar "tamamlandı" göstermemeli
        assertEquals(4, states.last().fileIndex)
        assertNull(receiver.activeReceiveSessionId.value)
    }

    @Test
    fun manySmallFiles() = run {
        val src = source(*Array(300) { "f$it.txt" to it })
        sender.sendBatch(peer, DirectoryScanner.scan(src.path).files) {}
        assertSameTree(src)
        assertEquals(1, prompts.size)
    }

    @Test
    fun senderCancelThenResumeContinuesWithoutDuplicates() = run {
        val src = source("a.bin" to 700_000, "b.bin" to 6_000_000, "c.bin" to 1_000)
        val files = DirectoryScanner.scan(src.path).files
        val done = CopyOnWriteArrayList<PickedFile>()
        lateinit var job: Job
        beforeChunk = { if (it == 8) job.cancel() }   // b.bin'in ortası
        job = launch(Dispatchers.Default) { sender.sendBatch(peer, files, onFileSent = { done.add(it) }) {} }
        job.join()
        assertEquals(1, done.size)
        until("iptal bildirimi") { states.lastOrNull()?.errorMessage?.contains("iptal") == true }
        assertEquals(1, states.count { it.errorMessage != null })
        assertFalse(File(out, "Tatil/c.bin").exists())

        beforeChunk = {}
        chunks.set(0)
        sender.sendBatch(peer, files, isSent = { it in done }, onFileSent = { done.add(it) }) {}
        assertEquals(3, done.size)
        assertSameTree(src)   // "(1)" kopyası ya da .meta artığı kalmamalı
        assertTrue(chunks.get() < 13, "b.bin baştan gönderildi: ${chunks.get()} parça")
    }

    @Test
    fun receiverCancelStopsSender() = run {
        val src = source("a.bin" to 3_000_000, "b.bin" to 3_000_000)
        beforeChunk = { if (it == 3) receiver.cancelTransfer(receiver.activeReceiveSessionId.value!!) }
        val e = assertFails { sender.sendBatch(peer, DirectoryScanner.scan(src.path).files) {} }
        assertTrue(e.rootCauseMessage().contains("iptal"), e.rootCauseMessage())
        assertFalse(File(out, "Tatil/b.bin").exists())
        delay(200)
        assertEquals(emptyList(), states.filter { it.errorMessage != null })
    }

    @Test
    fun unreadableFileIsSkippedAndReceiverStillFinishes() = run {
        val src = source("a.txt" to 10, "b.txt" to 20, "c.txt" to 30)
        val files = DirectoryScanner.scan(src.path).files
        File(src, "b.txt").delete()
        assertEquals(listOf("b.txt"), sender.sendBatch(peer, files) {}.map { it.name })
        assertSameTree(src)
        until("bitiş") { states.lastOrNull()?.progress == 1f }
        assertEquals(2 to 3, states.last().let { it.fileIndex to it.fileCount })
    }

    @Test
    fun onlyApprovedFilesAreAccepted() = run {
        val ok = receiver.acceptBatch(BatchStartRequest("sender", listOf(BatchEntry("x/a.bin", 40_000))), out.path)
        assertTrue(ok.accepted, ok.reason)
        val content = testContent()
        fun req(path: String, data: ByteArray = content, from: String = "sender", batch: String = ok.batchId) =
            TransferStartRequest(from, testMetadata(data, name = path.substringAfterLast('/')), batch, path)

        assertFalse(receiver.acceptTransfer(req("x/b.exe"), out.path).accepted)
        assertFalse(receiver.acceptTransfer(req("x/a.bin", testContent(39_999)), out.path).accepted)
        assertFalse(receiver.acceptTransfer(req("x/a.bin", from = "başkası"), out.path).accepted)
        assertFalse(receiver.acceptTransfer(req("x/a.bin", batch = "bat_uydurma"), out.path).accepted)
        val first = receiver.acceptTransfer(req("x/a.bin"), out.path)
        assertTrue(first.accepted)
        // Yanıtı yolda kaybolan istek yinelenirse aynı oturum döner, yeni dosya açılmaz.
        assertEquals(first.sessionId, receiver.acceptTransfer(req("x/a.bin"), out.path).sessionId)
        assertFalse(receiver.acceptTransfer(req("x/a.bin").let { it.copy(fileMetadata = it.fileMetadata.copy(id = "baska")) }, out.path).accepted)   // başka içerik
        assertEquals(1, prompts.size)
    }

    @Test
    fun unsafeListIsRejectedWithoutPrompt() = run {
        for (path in listOf("../../evil.exe", "/etc/passwd", "a/../../b", "")) {
            val r = receiver.acceptBatch(BatchStartRequest("sender", listOf(BatchEntry("iyi.txt", 1), BatchEntry(path, 1))), out.path)
            assertFalse(r.accepted, path)
        }
        assertFalse(receiver.acceptBatch(BatchStartRequest("sender", listOf(BatchEntry("a", -1))), out.path).accepted)
        assertFalse(receiver.acceptBatch(BatchStartRequest("sender", emptyList()), out.path).accepted)
        assertEquals(0, prompts.size)
    }

    @Test
    fun silentSenderClosesBatch() = run {
        val r = receiver.acceptBatch(BatchStartRequest("sender", listOf(BatchEntry("a", 1), BatchEntry("b", 1))), out.path)
        assertEquals(r.batchId, receiver.activeReceiveSessionId.value)
        until("zaman aşımı") { states.lastOrNull()?.errorMessage != null }
        assertNull(receiver.activeReceiveSessionId.value)
    }

    @Test
    fun singleFileStillWorks() = run {
        val f = File(source("tek.bin" to 1_200_000), "tek.bin")
        val file = PickedFile(f.name, f.length(), "x", f.path)
        sender.sendFile(peer, sender.prepareMetadata(file), file) {}
        assertContentEquals(f.readBytes(), File(out, "tek.bin").readBytes())
        assertEquals("tek.bin", prompts.single().title)
    }

    @Test
    fun oldReceiverGivesClearError() = run {
        val old = ServerSocket(0)
        launch(Dispatchers.IO) {
            old.accept().use { s ->
                val input = s.getInputStream()
                input.read(ByteArray(8192))
                s.getOutputStream().apply { write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray()); flush() }
            }
        }
        val src = source("a" to 1)
        val e = assertFails { sender.sendBatch(peer.copy(port = old.localPort), DirectoryScanner.scan(src.path).files) {} }
        assertTrue(e.message!!.contains("güncelleyin"), e.message)
        old.close()
    }
}
