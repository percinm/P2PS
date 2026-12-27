package org.percin.p2ps.discovery

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.percin.p2ps.model.Peer
import org.percin.p2ps.model.PeerAnnounce
import org.percin.p2ps.network.PeerApi

class PeerDiscoveryService(
    private val selfId: String,
    private val selfName: String,
    private val selfPlatform: String,
    private val selfHttpPort: Int,
    private val broadcastAddress: String,
    private val api: PeerApi,
    private val scope: CoroutineScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
) {
    private val _knownPeers = MutableStateFlow<Map<String, Peer>>(emptyMap())

    val knownPeers: StateFlow<List<Peer>> = _knownPeers
        .map { it.values.toList() }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    private var beacon: PeerBeacon? = null
    private var ttlJob: Job? = null

    private val failedPings = mutableMapOf<String, Int>()
    private val pingMutex = Mutex()

    /** Adres değişikliği şu an doğrulanan peer'lar; aynı anda tek doğrulama yapılır. */
    private val verifyingMove = MutableStateFlow<Set<String>>(emptySet())

    private val self = PeerAnnounce(
        id       = selfId,
        name     = selfName,
        platform = selfPlatform,
        port     = selfHttpPort
    )

    fun start() {
        beacon = PeerBeacon(
            self              = self,
            broadcastAddress  = broadcastAddress,
            onPeerDiscovered  = ::handleDiscoveredPeer,
            scope             = scope
        ).also { it.start() }

        startTtlChecker()
    }

    fun stop() {
        beacon?.stop()
        beacon = null
        ttlJob?.cancel()
        ttlJob = null
    }

    fun refresh() {
        beacon?.broadcast(15_000L)
    }

    /** IP girilerek elle eklenen cihaz (broadcast'in çalışmadığı ağlar / iOS için). */
    fun addManualPeer(peer: Peer) {
        if (peer.id == selfId) return
        _knownPeers.update { it + (peer.id to peer) }
    }

    /**
     * UDP'den peer geldi — HEMEN listeye ekle (isOnline=false), HTTP ping ile arka planda doğrula.
     * Zaten bilinen ve değişmemiş peer'ın durumu bozulmaz (liste titremez).
     */
    internal fun handleDiscoveredPeer(rawHost: String, announce: PeerAnnounce) {
        val host = rawHost.substringBefore('%')   // IPv6 scope id'yi at
        val existing = _knownPeers.value[announce.id]
        if (existing != null && existing.isOnline &&
            (existing.host != host || existing.port != announce.port)
        ) {
            verifyMove(existing, host, announce)
            return
        }
        val peer = Peer(
            id       = announce.id,
            name     = announce.name,
            host     = host,
            port     = announce.port,
            platform = announce.platform,
            isOnline = existing?.isOnline ?: false
        )
        val changed = existing == null || existing.host != peer.host ||
            existing.port != peer.port || existing.name != peer.name
        if (changed) _knownPeers.update { it + (peer.id to peer) }

        // İlk defa görüyorsak karşı tarafın da bizi görebilmesi için kısa bir anons yap
        if (existing == null) beacon?.broadcast(3_000L, restart = false)

        if (existing == null || !existing.isOnline || changed) {
            scope.launch {
                var alive = false
                for (i in 1..4) {   // karşı sunucunun ayağa kalkması birkaç yüz ms sürebilir
                    alive = api.ping(peer)
                    if (alive) break
                    delay(400)
                }
                setOnline(peer.id, alive)
            }
        }
    }

    /**
     * Çevrimiçi bir cihazın kimliği başka adresten anons edildi. Anonslar doğrulanmadığı için
     * eski adres hâlâ yanıt veriyorsa yok say (taklit ya da ikinci ağ kartı); vermiyorsa cihaz
     * gerçekten taşınmıştır.
     */
    private fun verifyMove(existing: Peer, host: String, announce: PeerAnnounce) {
        val before = verifyingMove.getAndUpdate { it + existing.id }
        if (existing.id in before) return
        scope.launch {
            try {
                repeat(2) {
                    if (api.ping(existing)) return@launch
                    delay(400)
                }
                setOnline(existing.id, false)
            } finally {
                verifyingMove.update { it - existing.id }
            }
            handleDiscoveredPeer(host, announce)
        }
    }

    private fun setOnline(peerId: String, online: Boolean) {
        _knownPeers.update { current ->
            val p = current[peerId] ?: return@update current
            if (p.isOnline == online) current else current + (peerId to p.copy(isOnline = online))
        }
    }

    private fun startTtlChecker() {
        ttlJob = scope.launch {
            while (isActive) {
                delay(TTL_CHECK_MS)
                _knownPeers.value.values.forEach { peer ->
                    launch {
                        val alive = api.ping(peer)
                        pingMutex.withLock {
                            val fails = if (alive) 0 else (failedPings[peer.id] ?: 0) + 1
                            failedPings[peer.id] = fails
                            // Hemen offline yapma; art arda 2 kez yanıtsız kalırsa yap
                            if (alive) setOnline(peer.id, true)
                            else if (fails >= 2) setOnline(peer.id, false)
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TTL_CHECK_MS = 30_000L
    }
}
