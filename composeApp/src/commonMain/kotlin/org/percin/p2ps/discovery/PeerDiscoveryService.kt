package org.percin.p2ps.discovery

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.percin.p2ps.model.Peer
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.model.PeerAnnounce
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.transfer.PathSanitizer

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

    /** Kullanıcının IP ile eklediği cihazlar; liste dolunca bunlar silinmez. */
    private val manualIds = MutableStateFlow<Set<String>>(emptySet())

    /** Şu an yoklanan yeni cihazlar; sahte duyuru yağmuru sınırsız bağlantı açtıramasın. */
    private val checking = MutableStateFlow<Set<String>>(emptySet())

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
        if (peer.id == selfId || !isValid(peer.id, peer.port)) return
        manualIds.update { it + peer.id }
        _knownPeers.update { it + (peer.id to peer.cleaned()) }
    }

    private fun isValid(id: String, port: Int) =
        id.length in 1..64 && id.all { it.isLetterOrDigit() || it == '-' || it == '_' } && port in 1..65535

    private fun Peer.cleaned() =
        copy(name = PathSanitizer.displayName(name), platform = platform.ifBlank { null }?.let(PathSanitizer::displayName).orEmpty())

    /**
     * Yeni cihaza yer açar. Çevrimiçi olduğu doğrulanmış ve elle eklenmiş cihazlar silinmez; silinecek başka
     * kayıt yoksa null döner ve duyuru yok sayılır.
     */
    private fun Map<String, Peer>.withRoomFor(peer: Peer): Map<String, Peer>? {
        if (peer.id in this) return this
        fun oldest(among: (Peer) -> Boolean) = values.firstOrNull { !it.isOnline && it.id !in manualIds.value && among(it) }
        val sameHost = values.count { it.host == peer.host }
        val drop = when {
            sameHost >= P2PConfig.MAX_PEERS_PER_HOST -> oldest { it.host == peer.host }
            size >= P2PConfig.MAX_PEERS -> oldest { true }
            else -> return this
        } ?: return null
        return this - drop.id
    }

    /**
     * UDP'den peer geldi — HEMEN listeye ekle (isOnline=false), HTTP ping ile arka planda doğrula.
     * Zaten bilinen ve değişmemiş peer'ın durumu bozulmaz (liste titremez).
     */
    internal fun handleDiscoveredPeer(rawHost: String, announce: PeerAnnounce) {
        if (!isValid(announce.id, announce.port)) return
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
        ).cleaned()
        val changed = existing == null || existing.host != peer.host ||
            existing.port != peer.port || existing.name != peer.name
        if (changed) {
            _knownPeers.update { current -> current.withRoomFor(peer)?.plus(peer.id to peer) ?: current }
            if (peer.id !in _knownPeers.value) return   // liste dolu
        }

        // İlk defa görüyorsak karşı tarafın da bizi görebilmesi için kısa bir anons yap
        if (existing == null) beacon?.broadcast(3_000L, restart = false)

        if (existing == null || !existing.isOnline || changed) check(peer)
    }

    /** Cihazı yoklar. Yer yoksa atlanır; cihaz duyurusunu yineler, listedekiler ayrıca düzenli yoklanır. */
    private fun check(peer: Peer) {
        val key = "${peer.id}|${peer.host}|${peer.port}"
        val before = checking.getAndUpdate { if (it.size < MAX_CHECKS) it + key else it }
        if (key in before || before.size >= MAX_CHECKS) return
        scope.launch {
            try {
                var alive = false
                for (i in 1..4) {   // karşı sunucunun ayağa kalkması birkaç yüz ms sürebilir
                    alive = api.ping(peer)
                    if (alive) break
                    delay(400)
                }
                setOnline(peer, alive)
            } finally {
                checking.update { it - key }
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
                setOnline(existing, false)
            } finally {
                verifyingMove.update { it - existing.id }
            }
            handleDiscoveredPeer(host, announce)
        }
    }

    /** Yoklama sürerken cihazın adresi değiştiyse sonuç eski adrese aittir ve kullanılmaz. */
    private fun setOnline(checked: Peer, online: Boolean) {
        _knownPeers.update { current ->
            val p = current[checked.id]?.takeIf { it.host == checked.host && it.port == checked.port } ?: return@update current
            if (p.isOnline == online) current else current + (p.id to p.copy(isOnline = online))
        }
    }

    private fun startTtlChecker() {
        ttlJob = scope.launch {
            while (isActive) {
                delay(TTL_CHECK_MS)
                pingMutex.withLock { failedPings.keys.retainAll(_knownPeers.value.keys) }
                _knownPeers.value.values.forEach { peer ->
                    launch {
                        val alive = api.ping(peer)
                        pingMutex.withLock {
                            val fails = if (alive) 0 else (failedPings[peer.id] ?: 0) + 1
                            failedPings[peer.id] = fails
                            // Hemen offline yapma; art arda 2 kez yanıtsız kalırsa yap
                            if (alive) setOnline(peer, true)
                            else if (fails >= 2) setOnline(peer, false)
                        }
                    }
                }
            }
        }
    }

    companion object {
        private const val TTL_CHECK_MS = 30_000L
        private const val MAX_CHECKS = 32
    }
}
