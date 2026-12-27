package org.percin.p2ps.discovery

import kotlinx.coroutines.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.model.PeerAnnounce

class PeerBeacon(
    private val self: PeerAnnounce,
    private val broadcastAddress: String,
    private val onPeerDiscovered: (host: String, announce: PeerAnnounce) -> Unit,
    private val broadcastIntervalMs: Long = 3_000L,   // 5s → 3s: daha hızlı bulma
    private val scope: CoroutineScope
) {
    private var socket: UdpSocket? = null
    private var broadcastJob: Job? = null

    fun start() {
        val sock = UdpSocket(P2PConfig.DISCOVERY_PORT)
        socket = sock

        sock.startListening { senderHost, data ->
            runCatching {
                val announce = Json.decodeFromString<PeerAnnounce>(data.decodeToString())
                if (announce.id != self.id) {
                    onPeerDiscovered(senderHost, announce)
                }
            }
        }

        broadcast(15_000L) // Sadece ilk açılışta 15 saniye tarama
    }

    fun broadcast(durationMs: Long = 15_000L, restart: Boolean = true) {
        if (!restart && broadcastJob?.isActive == true) return   // süren taramayı kısaltma
        broadcastJob?.cancel()
        val sock = socket ?: return
        broadcastJob = scope.launch(Dispatchers.Default) {
            val payload = Json.encodeToString(self).encodeToByteArray()
            val broadcastTargets = listOf(
                "255.255.255.255",
                broadcastAddress
            ).distinct()

            var elapsed = 0L
            while (isActive && elapsed < durationMs) {
                broadcastTargets.forEach { target ->
                    runCatching { sock.send(target, P2PConfig.DISCOVERY_PORT, payload) }
                }
                delay(broadcastIntervalMs)
                elapsed += broadcastIntervalMs
            }
        }
    }

    fun stop() {
        broadcastJob?.cancel()
        broadcastJob = null
        socket?.close()
        socket = null
    }
}
