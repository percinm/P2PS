package org.percin.p2ps.server

import org.percin.p2ps.P2PConfig
import org.percin.p2ps.model.ChunkAck
import org.percin.p2ps.model.TransferStartResponse
import java.net.HttpURLConnection
import java.net.ServerSocket
import java.net.URI
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class P2PServerLimitsTest {
    private val port = ServerSocket(0).use { it.localPort }
    private val received = AtomicInteger(-1)
    private val starts = AtomicInteger(0)
    private val server = P2PServer("id", "ad", port).apply {
        onSessionCheck = { it == "bilinen" }
        onChunkReceived = { _, i, data, _ -> received.set(data.size); ChunkAck(i, true) }
        onTransferRequest = { _, _, _ -> starts.incrementAndGet(); TransferStartResponse("s", true) }
        start()
    }

    @AfterTest
    fun tearDown() = server.stop()

    /** Content-Length bildirmeden (chunked) gönderir. */
    private fun post(path: String, body: ByteArray, type: String = "application/octet-stream"): Int {
        val c = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
        c.requestMethod = "POST"
        c.doOutput = true
        c.connectTimeout = 5_000
        c.readTimeout = 10_000
        c.setRequestProperty("Content-Type", type)
        c.setChunkedStreamingMode(64 * 1024)
        c.outputStream.use { it.write(body) }
        return c.responseCode.also { c.disconnect() }
    }

    private val startJson = """{"requesterId":"r","fileMetadata":{"id":"a","name":"n","totalSize":1,"chunkSize":16384,"totalChunks":1,"mimeType":"x"}}"""

    @Test
    fun chunkedBodyOverLimitIsRejected() {
        val max = P2PConfig.MAX_CHUNK_SIZE.toInt()
        assertEquals(413, post("/transfer/bilinen/chunk/0", ByteArray(max + 1)))
        assertEquals(-1, received.get())
        assertEquals(200, post("/transfer/bilinen/chunk/0", ByteArray(max)))
        assertEquals(max, received.get())
    }

    @Test
    fun bodyOfUnknownSessionIsNotBuffered() {
        assertEquals(200, post("/transfer/yok/chunk/0", ByteArray(512 * 1024)))
        assertEquals(0, received.get())
    }

    @Test
    fun startRequestIsLimitedAndMustBeJson() {
        val json = "application/json"
        assertEquals(200, post("/transfer/start", startJson.encodeToByteArray(), json))
        assertEquals(413, post("/transfer/start", ByteArray(P2PConfig.MAX_JSON_BODY.toInt() + 1) { ' '.code.toByte() }, json))
        assertEquals(400, post("/transfer/start", "{bozuk".encodeToByteArray(), json))
        assertEquals(415, post("/transfer/start", startJson.encodeToByteArray(), "text/plain"))
        assertEquals(1, starts.get())
    }

    @Test
    fun batchListIsLimited() {
        val json = "application/json"
        assertEquals(413, post("/batch/start", ByteArray(P2PConfig.MAX_BATCH_BODY.toInt() + 1) { ' '.code.toByte() }, json))
        assertEquals(415, post("/batch/start", """{"requesterId":"r","files":[]}""".encodeToByteArray(), "text/plain"))
    }

    @Test
    fun unusedEndpointsAreGone() {
        for (path in listOf("/peers", "/files", "/files/x/download", "/ws")) {
            val c = URI("http://127.0.0.1:$port$path").toURL().openConnection() as HttpURLConnection
            assertEquals(404, c.responseCode, path)
            c.disconnect()
        }
        assertEquals(404, post("/peers/announce", "{}".encodeToByteArray(), "application/json"))
    }
}
