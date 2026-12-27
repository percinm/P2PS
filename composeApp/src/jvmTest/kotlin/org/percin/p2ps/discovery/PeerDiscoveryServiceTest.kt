package org.percin.p2ps.discovery

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.percin.p2ps.model.PeerAnnounce
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.network.createHttpClient
import org.percin.p2ps.server.P2PServer
import java.net.ServerSocket
import kotlin.test.Test
import kotlin.test.assertEquals

class PeerDiscoveryServiceTest {
    private fun freePort() = ServerSocket(0).use { it.localPort }
    private fun announce(port: Int) = PeerAnnounce("kurban", "Telefon", "test", port)

    @Test
    fun onlinePeerAddressChangesOnlyWhenOldAddressIsDead() = runBlocking<Unit> {
        val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        val portA = freePort()
        val real = P2PServer("kurban", "Telefon", portA).also { it.start() }
        val portB = freePort()
        val other = P2PServer("kurban", "Telefon", portB).also { it.start() }
        val svc = PeerDiscoveryService("ben", "Ben", "test", 1, "127.0.0.1", PeerApi(createHttpClient()), scope)
        try {
            withTimeout(30_000) {
                svc.handleDiscoveredPeer("127.0.0.1", announce(portA))
                svc.knownPeers.first { l -> l.any { it.isOnline } }

                svc.handleDiscoveredPeer("127.0.0.1", announce(portB))   // taklit anonsu
                delay(1_500)
                assertEquals(portA, svc.knownPeers.value.single().port)

                real.stop()                                              // cihaz gerçekten taşındı
                svc.handleDiscoveredPeer("127.0.0.1", announce(portB))
                svc.knownPeers.first { l -> l.single().let { it.port == portB && it.isOnline } }
            }
        } finally {
            scope.cancel(); real.stop(); other.stop()
        }
    }

    @Test
    fun addressAnsweringWithAnotherIdIsNotOnline() = runBlocking<Unit> {
        val port = freePort()
        val server = P2PServer("baskasi", "X", port).also { it.start() }
        try {
            val peer = org.percin.p2ps.model.Peer("kurban", "Telefon", "127.0.0.1", port, "test")
            val api = PeerApi(createHttpClient())
            assertEquals(false, api.ping(peer))
            assertEquals(true, api.ping(peer.copy(id = "baskasi")))
        } finally {
            server.stop()
        }
    }
}
