package org.percin.p2ps.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import org.percin.p2ps.model.TransferStartRequest
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.network.createHttpClient
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class FileTransferEngineReceiveTest {
    private val fs = FileSystem.SYSTEM

    private fun engine(code: String? = null) =
        FileTransferEngine(PeerApi(createHttpClient()), "receiver", fs) { code }

    /** Gelen her isteği otomatik kabul/ret eden sahte "kullanıcı". */
    private suspend fun FileTransferEngine.withUser(accept: Boolean, block: suspend () -> Unit) = kotlinx.coroutines.coroutineScope {
        val job = launch(Dispatchers.Default) {
            incomingRequests.collect { it.answer.complete(accept) }
        }
        while (incomingRequests.subscriptionCount.value == 0) delay(10)
        try { block() } finally { job.cancel() }
    }

    private fun request(content: ByteArray, name: String = "dosya.bin", rel: String? = null, auth: String? = null) =
        TransferStartRequest("sender", testMetadata(content, name = name), relativePath = rel, auth = auth)

    @Test
    fun fullReceiveWritesFileAndEmitsCompletion() = runBlocking {
        withTimeout(20_000) {
            val dir = newTempDir()
            val content = testContent()
            val e = engine()
            e.withUser(true) {
                val res = e.acceptTransfer(request(content), dir.toString())
                assertTrue(res.accepted, res.reason)
                assertTrue(res.sessionId.startsWith("trx_"))
                for (i in 0 until 3) {
                    val c = chunkOf(content, i)
                    assertTrue(e.receiveChunk(res.sessionId, i, c, sha(c)).success)
                }
                // tamamlandıktan sonra gelen tekrar (ack kaybı) başarılı sayılmalı
                assertTrue(e.receiveChunk(res.sessionId, 2, chunkOf(content, 2), sha(chunkOf(content, 2))).success)
            }
            assertContentEquals(content, fs.read(dir / "dosya.bin") { readByteArray() })
            assertFalse(fs.exists(dir / "dosya.bin.p2p.meta"))
            e.shutdown()
        }
    }

    @Test
    fun secondSessionResumesFromRecordedChunks() = runBlocking {
        withTimeout(20_000) {
            val dir = newTempDir()
            val content = testContent()
            val e = engine()
            e.withUser(true) {
                val r1 = e.acceptTransfer(request(content), dir.toString())
                val c0 = chunkOf(content, 0)
                e.receiveChunk(r1.sessionId, 0, c0, sha(c0))
                e.cancelTransfer(r1.sessionId)           // alıcı iptal etti → meta kalır
                delay(200)
                val dead = e.receiveChunk(r1.sessionId, 1, chunkOf(content, 1), sha(chunkOf(content, 1)))
                assertFalse(dead.success); assertTrue(dead.fatal)

                val r2 = e.acceptTransfer(request(content), dir.toString())
                assertTrue(r2.accepted)
                assertNotEquals(r1.sessionId, r2.sessionId)
                assertEquals(listOf(0), r2.receivedChunks)
            }
            e.shutdown()
        }
    }

    @Test
    fun rejectsTraversalWithoutAskingUser() = runBlocking {
        withTimeout(20_000) {
            val dir = newTempDir()
            val e = engine()
            e.withUser(true) {
                val res = e.acceptTransfer(request(testContent(), name = "x", rel = "../../evil.txt"), dir.toString())
                assertFalse(res.accepted)
            }
            e.shutdown()
        }
    }

    @Test
    fun userRefusalIsReported() = runBlocking {
        withTimeout(20_000) {
            val e = engine()
            e.withUser(false) {
                assertFalse(e.acceptTransfer(request(testContent()), newTempDir().toString()).accepted)
            }
            e.shutdown()
        }
    }

    @Test
    fun pairingCodeMustMatchWhenConfigured() = runBlocking {
        withTimeout(20_000) {
            val content = testContent()
            val e = engine(code = "4242")
            e.withUser(true) {
                val bad = e.acceptTransfer(request(content, auth = "yanlis"), newTempDir().toString(), encrypted = true)
                assertFalse(bad.accepted)
                val none = e.acceptTransfer(request(content), newTempDir().toString(), encrypted = true)
                assertFalse(none.accepted)
                val good = e.acceptTransfer(
                    request(content, auth = pairingAuthToken("4242", "sender", testMetadata(content).id)),
                    newTempDir().toString(), encrypted = true
                )
                assertTrue(good.accepted, good.reason)
            }
            e.shutdown()
        }
    }

    @Test
    fun existingFileIsNotOverwritten() = runBlocking {
        withTimeout(20_000) {
            val dir = newTempDir()
            fs.write(dir / "dosya.bin") { writeUtf8("eski içerik") }
            val content = testContent()
            val e = engine()
            e.withUser(true) {
                val res = e.acceptTransfer(request(content), dir.toString())
                assertTrue(res.accepted)
                for (i in 0 until 3) { val c = chunkOf(content, i); e.receiveChunk(res.sessionId, i, c, sha(c)) }
            }
            assertEquals("eski içerik", fs.read(dir / "dosya.bin") { readUtf8() })
            assertContentEquals(content, fs.read(dir / "dosya (1).bin") { readByteArray() })
            e.shutdown()
        }
    }

    @Test
    fun cancelOfUnknownSessionDoesNotTouchUi() = runBlocking {
        withTimeout(20_000) {
            val content = testContent()
            val e = engine()
            val events = java.util.concurrent.CopyOnWriteArrayList<TransferState>()
            val ui = launch(Dispatchers.Default) { e.receiverProgressFlow.collect { events.add(it) } }
            while (e.receiverProgressFlow.subscriptionCount.value == 0) delay(10)
            e.withUser(true) {
                val res = e.acceptTransfer(request(content), newTempDir().toString())
                e.handleRemoteCancel("uydurma")
                delay(200)
                assertTrue(events.isEmpty())
                assertTrue(e.isSessionKnown(res.sessionId))

                e.handleRemoteCancel(res.sessionId)          // gerçek iptal hâlâ bildirilir
                while (events.isEmpty()) delay(10)
                assertTrue(events.single().errorMessage!!.contains("iptal"))
            }
            ui.cancel()
            e.shutdown()
        }
    }

    @Test
    fun idleSessionIsClosedAndCanBeResumed() = runBlocking {
        withTimeout(20_000) {
            val dir = newTempDir()
            val content = testContent()
            val e = FileTransferEngine(PeerApi(createHttpClient()), "receiver", fs, sessionIdleTimeoutMs = 1_000)
            e.withUser(true) {
                val r1 = e.acceptTransfer(request(content), dir.toString())
                delay(600)
                val c0 = chunkOf(content, 0)
                assertTrue(e.receiveChunk(r1.sessionId, 0, c0, sha(c0)).success)
                delay(600)                                   // parça sayacı sıfırladı
                assertTrue(e.isSessionKnown(r1.sessionId))

                while (e.isSessionKnown(r1.sessionId)) delay(20)
                while (e.activeReceiveSessionId.value != null) delay(20)
                val r2 = e.acceptTransfer(request(content), dir.toString())
                assertEquals(listOf(0), r2.receivedChunks)
            }
            e.shutdown()
        }
    }

    /** İptalin hemen ardından yeniden bağlanan gönderici, son yazılan parçayı kaybetmemeli. */
    @Test
    fun immediateReconnectAfterCancelKeepsChunks() = runBlocking<Unit> {
        withTimeout(20_000) {
            val content = testContent()
            val e = engine()
            e.withUser(true) {
                repeat(100) { round ->
                    val dir = newTempDir()
                    val r1 = e.acceptTransfer(request(content), dir.toString())
                    e.receiveChunk(r1.sessionId, 0, chunkOf(content, 0), sha(chunkOf(content, 0)))
                    e.cancelTransfer(r1.sessionId)
                    while (e.isSessionKnown(r1.sessionId)) kotlinx.coroutines.yield()
                    assertEquals(listOf(0), e.acceptTransfer(request(content), dir.toString()).receivedChunks, "tur $round")
                    e.cancelTransfer(e.activeReceiveSessionId.value!!)
                    while (e.activeReceiveSessionId.value != null) kotlinx.coroutines.yield()
                }
            }
            e.shutdown()
        }
    }
}
