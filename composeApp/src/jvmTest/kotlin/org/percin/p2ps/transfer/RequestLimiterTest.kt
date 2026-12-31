package org.percin.p2ps.transfer

import kotlinx.coroutines.*
import org.percin.p2ps.model.TransferStartRequest
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.network.createHttpClient
import kotlin.test.*

class RequestLimiterTest {
    @Test
    fun waitDoublesAndSuccessResets() = runBlocking<Unit> {
        var now = 0L
        val l = RequestLimiter { now }
        repeat(2) { l.failed("a"); assertNull(l.waitSeconds("a")) }
        l.failed("a"); assertEquals(30, l.waitSeconds("a"))
        assertNull(l.waitSeconds("b"))
        now += 30_000; assertNull(l.waitSeconds("a"))
        l.failed("a"); assertEquals(60, l.waitSeconds("a"))
        repeat(40) { l.failed("a") }
        assertEquals(600, l.waitSeconds("a"))
        l.succeeded("a"); assertNull(l.waitSeconds("a"))
        repeat(5) { l.failed("") }; assertNull(l.waitSeconds(""))
    }

    /** Yanlış kod denemeleri yavaşlatılmalı; beklerken doğru kod da sorulmadan reddedilmeli. */
    @Test
    fun wrongPairingCodesAreThrottledPerHost() = runBlocking<Unit> {
        val e = FileTransferEngine(PeerApi(createHttpClient()), "r") { "4242" }
        val meta = testMetadata(testContent())
        suspend fun attempt(code: String, host: String) =
            e.acceptTransfer(TransferStartRequest("s", meta, auth = pairingAuthToken(code, "s", meta.id)), newTempDir().toString(), host, encrypted = true).reason!!
        repeat(3) { assertTrue("uyuşmuyor" in attempt("000$it", "10.0.0.5")) }
        assertTrue("saniye sonra" in attempt("4242", "10.0.0.5"))
        assertTrue("hazır değil" in attempt("4242", "10.0.0.6"))   // başka adres etkilenmez
        e.shutdown()
    }
}
