package org.percin.p2ps.discovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.Path.Companion.toPath
import org.percin.p2ps.BackgroundTransferSupport
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.direct.DirectArrivals
import org.percin.p2ps.direct.DirectNetwork
import org.percin.p2ps.direct.DirectReceiver
import org.percin.p2ps.direct.DirectSender
import org.percin.p2ps.direct.ManualHotspot
import org.percin.p2ps.direct.SharedNetwork
import org.percin.p2ps.direct.createDirectNetwork
import org.percin.p2ps.direct.hotspotGuide
import org.percin.p2ps.model.Peer
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.network.createHttpClient
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.picker.refreshPickedFile
import org.percin.p2ps.picker.scanFolder
import org.percin.p2ps.secure.PairingPrompts
import org.percin.p2ps.secure.SecureClient
import org.percin.p2ps.secure.SecureServer
import org.percin.p2ps.secure.TrustStore
import org.percin.p2ps.server.P2PServer
import org.percin.p2ps.settings.SettingsManager
import org.percin.p2ps.transfer.FileTransferEngine
import org.percin.p2ps.transfer.PartialStore
import org.percin.p2ps.transfer.PendingTransfer
import org.percin.p2ps.transfer.PendingTransferStore
import org.percin.p2ps.transfer.Selection
import org.percin.p2ps.transfer.SentLog
import org.percin.p2ps.transfer.TransferState
import org.percin.p2ps.transfer.fingerprint
import org.percin.p2ps.transfer.rootCauseMessage
import kotlin.time.TimeSource

class DiscoveryViewModel(
    private val settings: SettingsManager = SettingsManager(),
    appDataDir: String = getAppDataDirectory(),
    /** Testlerde sunucu ve ağ keşfi açılmaz. */
    private val startNetwork: Boolean = true,
    directNetwork: DirectNetwork = createDirectNetwork()
) : ViewModel() {

    /** Yayını kullanıcının açtığı sistemlerde (iPhone, Mac) ekranda gösterilecek adımlar; diğerlerinde null. */
    val hotspot: ManualHotspot? = hotspotGuide()?.let { ManualHotspot(directNetwork, it, settings::getHotspot, settings::setHotspot) }

    val sendUiState = SendUiState()
    val receiveUiState = ReceiveUiState()

    private val httpClient = createHttpClient()
    private val api        = PeerApi(httpClient)
    private val pendingStore = PendingTransferStore(settings)
    private val pendingMutex = Mutex()
    private val appData = appDataDir.toPath()
    private val sentLog = SentLog(appData)

    /** Doğrulanmış cihazlar ve ekranda gösterilecek doğrulama kodu. */
    val trust = TrustStore(settings)
    val pairingPrompts = PairingPrompts()

    private val sharedNetwork = SharedNetwork(hotspot ?: directNetwork)
    private val senderNetwork = sharedNetwork.user()
    private val receiverNetwork = sharedNetwork.user()
    private val arrivals = DirectArrivals()

    /** Hızlı doğrudan bağlantının alıcı tarafı; ekran izin sorusunu buradan izler. */
    private val _directReceiver = MutableStateFlow<DirectReceiver?>(null)
    val directReceiver: StateFlow<DirectReceiver?> = _directReceiver.asStateFlow()

    private var server: P2PServer? = null
    internal var discoveryService: PeerDiscoveryService? = null
        private set
    private var selfId: String = ""

    private val _engine = MutableStateFlow<FileTransferEngine?>(null)
    val engine: StateFlow<FileTransferEngine?> = _engine.asStateFlow()
    private val transferEngine: FileTransferEngine? get() = _engine.value

    private val _peers = MutableStateFlow<List<Peer>>(emptyList())
    val peers: StateFlow<List<Peer>> = _peers.asStateFlow()

    private val _isInitializing = MutableStateFlow(true)
    val isInitializing: StateFlow<Boolean> = _isInitializing.asStateFlow()

    private val _selfInfo = MutableStateFlow(SelfInfo())
    val selfInfo: StateFlow<SelfInfo> = _selfInfo.asStateFlow()

    private val _pending = MutableStateFlow<List<PendingTransfer>>(emptyList())
    val pendingTransfers: StateFlow<List<PendingTransfer>> = _pending.asStateFlow()

    /** Elle IP ekleme sonucu (hata metni ya da null). */
    private val _manualAddError = MutableStateFlow<String?>(null)
    val manualAddError: StateFlow<String?> = _manualAddError.asStateFlow()

    init {
        _pending.value = pendingStore.all()
        sentLog.keepOnly(_pending.value)
        sendUiState.alwaysEncrypt = settings.getAlwaysEncrypt()
        sendUiState.direct = settings.getDirectWifi()

        viewModelScope.launch {
            val deviceId   = generateDeviceId()
            selfId         = deviceId
            val deviceName = getDeviceName()
            val platform   = getPlatformLabel()
            val preferredNetwork = settings.getPreferredNetwork()

            val localIp    = getLocalIpAddress(preferredNetwork)
            val broadcast  = getSubnetBroadcastAddress(preferredNetwork)

            _selfInfo.value = SelfInfo(deviceName, localIp)

            val engine = FileTransferEngine(
                api = api,
                selfId = deviceId,
                partials = PartialStore(appData / "partials.json"),
                secureClient = SecureClient(httpClient, trust, deviceId, deviceName, pairingPrompts),
                requireEncryption = { settings.getAlwaysEncrypt() },
                directSender = DirectSender(senderNetwork, arrivals, P2PConfig.HTTP_PORT),
                resolvePeer = { id -> _peers.value.firstOrNull { it.id == id && it.isOnline } },
                searchPeers = { discoveryService?.refresh() },
                pairingCodeProvider = { settings.getPairingCode() }
            )

            val srv = P2PServer(selfId = deviceId, selfName = deviceName, port = P2PConfig.HTTP_PORT, secure = SecureServer(trust, deviceId, deviceName, pairingPrompts))

            val direct = DirectReceiver(
                receiverNetwork, engine, P2PConfig.HTTP_PORT, announce = api::announceArrival,
                onRestored = { discoveryService?.refresh() }
            )
            srv.onDirect = direct::handle
            srv.onDirectArrived = arrivals::arrived

            srv.onTransferRequest = { req, host, encrypted -> engine.acceptTransfer(req, settings.getDownloadDirectory(), host, encrypted) }
            srv.onBatchRequest = { req, host, encrypted -> engine.acceptBatch(req, settings.getDownloadDirectory(), host, encrypted) }
            srv.onBatchFinish = { batchId -> engine.finishBatch(batchId) }
            srv.onChunkReceived = { sessionId, index, data, sha ->
                engine.receiveChunk(sessionId, index, data, sha)
            }
            srv.onSessionCheck = { sessionId -> engine.isSessionKnown(sessionId) }
            srv.onTransferStatusRequest = { sessionId -> engine.getStatus(sessionId) }
            srv.onTransferCancel = { sessionId -> engine.handleRemoteCancel(sessionId) }

            val svc = PeerDiscoveryService(
                selfId           = deviceId,
                selfName         = deviceName,
                selfPlatform     = platform,
                selfHttpPort     = P2PConfig.HTTP_PORT,
                broadcastAddress = broadcast,
                api              = api,
                scope            = viewModelScope
            )

            server           = srv
            discoveryService = svc
            _engine.value    = engine
            _directReceiver.value = direct

            launch { engine.sendNotice.collect { sendUiState.networkNotice = it } }
            launch { direct.isActive.collect { receiveUiState.direct = it } }
            launch { svc.knownPeers.collect { _peers.value = it } }

            // Port meşgulse (ikinci kopya vb.) uygulama çökmesin; bilgi satırında göster.
            try {
                if (startNetwork) {
                    srv.start()
                    svc.start()
                }
            } catch (e: Exception) {
                _selfInfo.value = _selfInfo.value.copy(error = e.rootCauseMessage())
            } finally {
                _isInitializing.value = false
            }
        }
    }

    // ── Seçim ────────────────────────────────────────────────────────────────

    fun selectFiles(files: List<PickedFile>) {
        if (files.isEmpty()) return   // vazgeçildi, önceki seçim korunur
        sendUiState.scanJob?.cancel()
        sendUiState.isScanning = false
        select(Selection(files))
    }

    fun selectFolder(ref: String) = scanFolderThen(ref) {}

    private fun select(selection: Selection, notice: String = ""): Boolean {
        val state = sendUiState
        if (state.isTransferring) return false
        state.transferProgress = -1f
        state.transferSpeed = 0L
        state.showErrorDetail = false
        if (selection.files.isEmpty() || selection.files.size > P2PConfig.MAX_BATCH_FILES) {
            state.selection = null
            state.transferStatus = if (selection.files.isEmpty()) "❌ Klasörde gönderilecek dosya yok"
            else "❌ Tek seferde en fazla ${P2PConfig.MAX_BATCH_FILES} dosya gönderilebilir"
            return false
        }
        state.selection = selection
        state.unreadableFolders = 0
        state.transferStatus = notice
        return true
    }

    private fun scanFolderThen(ref: String, onReady: () -> Unit) {
        val state = sendUiState
        if (state.isTransferring) return
        state.scanJob?.cancel()
        state.isScanning = true
        state.scanJob = viewModelScope.launch {
            try {
                val scan = withContext(Dispatchers.Default) { scanFolder(ref) }
                val notice = if (scan.unreadable == 0) ""
                else "${scan.unreadable} alt klasör açılamadı, içindekiler gönderilmeyecek"
                state.isScanning = false
                if (select(Selection(scan.files, ref, scan.name), notice)) {
                    state.unreadableFolders = scan.unreadable
                    onReady()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state.transferStatus = "❌ Klasör okunamadı"
                state.errorDetail = e.rootCauseMessage()
                state.isScanning = false
                state.showErrorDetail = true
            }
        }
    }

    fun setAlwaysEncrypt(on: Boolean) {
        settings.setAlwaysEncrypt(on)
        sendUiState.alwaysEncrypt = on
    }

    /** Aktarım sürüyorsa hemen uygular: aktarım durur, ağ değişir, kaldığı yerden sürer. */
    fun setDirect(on: Boolean) {
        settings.setDirectWifi(on)
        sendUiState.direct = on
        transferEngine?.setDirect(on)
        if (on) viewModelScope.launch(Dispatchers.Default) {
            val caps = senderNetwork.capabilities()
            // Başka bir aktarım kartı kullanırken yetenekler boş görünür.
            if (!receiveUiState.direct) sendUiState.directSupported = caps.hostBands.isNotEmpty() || caps.joinBands.isNotEmpty() || caps.manualHost > 0
        }
    }

    // ── Gönderme ─────────────────────────────────────────────────────────────

    /** Seçimi seçili cihaza gönderir. Bitene kadar "yarım kalanlar" kaydında durur. */
    fun startSend() = startSend(null)

    private fun startSend(resumed: PendingTransfer?) {
        val state = sendUiState
        val selection = state.selection ?: return
        val peer = state.selectedPeer ?: return
        val engine = transferEngine
        if (engine == null) { state.transferStatus = "Motor hazır değil"; return }
        if (state.isTransferring || state.isScanning) return

        val title = selection.title
        // Şifreli başlayan aktarım, kullanıcı fark etmeden şifresiz sürdürülmez.
        if (resumed?.encrypted == true) state.encrypt = true
        val encrypt = state.encrypt || state.alwaysEncrypt
        state.transferProgress = 0f
        state.isTransferring = true
        state.transferStatus = "Hazırlanıyor..."
        state.transferSpeed = 0L
        state.fileIndex = 0
        state.currentFile = null
        state.skippedFiles = emptyList()
        state.errorDetail = null
        state.showErrorDetail = false
        BackgroundTransferSupport.onTransferStart(title)

        var pendingId: String? = null
        val clock = TimeSource.Monotonic.markNow()
        var savedAtMs = 0L
        fun saveProgress(fraction: Float) {
            pendingId?.let { saveSent(it, peer.id, (fraction.toDouble() * selection.totalSize).toLong()) }
        }
        val onProgress = { ts: TransferState ->
            state.transferProgress = ts.progress
            state.transferSpeed = ts.speedBytesPerSec
            state.fileIndex = ts.fileIndex
            state.currentFile = ts.fileName
            state.transferStatus = "Gönderiliyor"
            BackgroundTransferSupport.onTransferProgress(title, (ts.progress * 100).toInt())
            val now = clock.elapsedNow().inWholeMilliseconds
            if (now - savedAtMs >= PENDING_SAVE_MS) {
                savedAtMs = now
                saveProgress(ts.progress)
            }
        }

        state.sendJob = viewModelScope.launch(Dispatchers.Default) {
            try {
                val file = selection.single
                if (file != null) {
                    val meta = engine.prepareMetadata(file)
                    // Dosya bu arada değiştiyse kimliği de değişir; eski kayıt artık sürdürülemez.
                    if (resumed != null && resumed.fileId != meta.id) removePending(resumed.fileId, resumed.peerId)
                    addPending(
                        PendingTransfer(
                            fileId = meta.id, peerId = peer.id, peerName = peer.name,
                            name = file.name, size = file.size, mimeType = file.mimeType,
                            absolutePath = file.absolutePath, uri = file.uri, relativePath = file.relativePath,
                            sentBytes = sentBytesOf(meta.id, peer.id), encrypted = encrypt
                        )
                    )
                    pendingId = meta.id
                    state.transferStatus = "Bağlanılıyor..."
                    engine.sendFile(peer, meta, file, encrypt, state.direct, onProgress)
                    removePending(meta.id, peer.id)
                } else {
                    val key = selection.batchKey!!
                    if (pendingStore.find(key, peer.id) == null) sentLog.delete(key, peer.id)
                    val log = sentLog.read(key, peer.id)
                    val sent = if (log.isEmpty()) emptySet() else selection.files.filterTo(HashSet()) { it.fingerprint() in log }
                    addPending(
                        PendingTransfer(
                            fileId = key, peerId = peer.id, peerName = peer.name,
                            name = title, size = selection.totalSize, mimeType = "",
                            folder = selection.folder, files = selection.files.takeIf { selection.folder == null },
                            sentBytes = selection.files.sumOf { if (it in sent) it.size else 0L }, encrypted = encrypt
                        )
                    )
                    pendingId = key
                    state.transferStatus = "Bağlanılıyor..."
                    val skipped = engine.sendBatch(
                        peer, selection.files,
                        isSent = { it in sent },
                        onFileSent = { sentLog.add(key, peer.id, listOf(it)) },
                        encrypt = encrypt,
                        direct = state.direct,
                        onProgress = onProgress
                    )
                    removePending(key, peer.id)
                    state.skippedFiles = skipped.map { it.relativePath ?: it.name }
                }
                state.isTransferring = false
                state.transferSpeed = 0L
                state.transferProgress = 1f
                state.transferStatus = "✅ Tamamlandı!"
                BackgroundTransferSupport.onTransferComplete(title, true)
            } catch (e: Exception) {
                val cancelled = e is CancellationException
                if (state.transferStatus == "Gönderiliyor") saveProgress(state.transferProgress)
                sendFailed(title, if (cancelled) CANCELLED_BY_USER else e.rootCauseMessage())
                if (cancelled) throw e
            }
        }
    }

    private fun sendFailed(title: String, error: String) {
        sendUiState.fail(error)
        BackgroundTransferSupport.onTransferComplete(title, false)
    }

    fun cancelSend() {
        sendUiState.sendJob?.cancel()
    }

    // ── Yarım kalanlar ───────────────────────────────────────────────────────

    /** Cihaz çevrimiçiyse kaldığı yerden hemen gönderir; değilse seçimi geri getirip cihazı bekler. */
    fun resumePending(item: PendingTransfer) {
        val state = sendUiState
        if (state.isTransferring || state.isScanning) return
        val ready = {
            state.selectedPeer = _peers.value.firstOrNull { it.id == item.peerId && it.isOnline }
            if (item.encrypted) state.encrypt = true
            if (state.selectedPeer != null) startSend(item)
            else state.transferStatus = "${item.peerName} şu an çevrimdışı. Cihaz görününce seçip Gönder'e basın, kaldığı yerden devam eder"
        }
        if (item.folder != null) {
            scanFolderThen(item.folder, ready)
            return
        }
        state.isScanning = true
        state.scanJob = viewModelScope.launch {
            // Dosyalar o zamandan beri değişmiş olabilir
            val files = withContext(Dispatchers.Default) { (item.files ?: listOf(item.toPickedFile())).map(::refreshPickedFile) }
            state.isScanning = false
            if (select(Selection(files, savedKey = item.fileId.takeIf { item.isBatch }))) ready()
        }
    }

    fun dismissPending(item: PendingTransfer) {
        viewModelScope.launch(Dispatchers.Default) { removePending(item.fileId, item.peerId) }
    }

    private fun sentBytesOf(fileId: String, peerId: String): Long =
        pendingStore.find(fileId, peerId)?.sentBytes ?: 0L

    private fun saveSent(fileId: String, peerId: String, bytes: Long) {
        viewModelScope.launch(Dispatchers.Default) {
            pendingMutex.withLock {
                pendingStore.updateSent(fileId, peerId, bytes)
                _pending.value = _pending.value.map { if (it.fileId == fileId && it.peerId == peerId) it.copy(sentBytes = bytes) else it }
            }
        }
    }

    private suspend fun addPending(item: PendingTransfer) = pendingMutex.withLock {
        pendingStore.add(item)
        _pending.value = pendingStore.all()
    }

    private suspend fun removePending(fileId: String, peerId: String) = pendingMutex.withLock {
        pendingStore.remove(fileId, peerId)
        sentLog.delete(fileId, peerId)
        _pending.value = pendingStore.all()
    }

    // ── Elle cihaz ekleme ────────────────────────────────────────────────────

    fun addManualPeer(hostInput: String) {
        val host = hostInput.trim()
        if (host.isEmpty()) { _manualAddError.value = "IP adresi girin"; return }
        _manualAddError.value = null
        viewModelScope.launch(Dispatchers.Default) {
            val info = api.fetchInfo(host, P2PConfig.HTTP_PORT).getOrNull()
            when {
                info == null -> _manualAddError.value = "$host adresindeki cihaza ulaşılamadı"
                info.id == selfId -> _manualAddError.value = "Bu cihazın kendi adresi"
                else -> discoveryService?.addManualPeer(
                    Peer(
                        id = info.id,
                        name = info.name.ifBlank { host },
                        host = host,
                        port = if (info.port > 0) info.port else P2PConfig.HTTP_PORT,
                        platform = info.platform,
                        isOnline = true
                    )
                )
            }
        }
    }

    fun clearManualAddError() { _manualAddError.value = null }

    // ── Yenile / temizlik ────────────────────────────────────────────────────

    fun refresh() {
        _isInitializing.value = true

        val preferredNetwork = settings.getPreferredNetwork()
        val localIp   = getLocalIpAddress(preferredNetwork)
        _selfInfo.value = _selfInfo.value.copy(name = getDeviceName(), ip = localIp)

        discoveryService?.refresh()
        viewModelScope.launch {
            delay(2000)
            _isInitializing.value = false
        }
    }

    private companion object {
        const val PENDING_SAVE_MS = 2_000L
    }

    override fun onCleared() {
        discoveryService?.stop()
        server?.stop()
        transferEngine?.shutdown()
        directReceiver.value?.shutdown()
        // Uygulama kapanırken cihaz geçici ağda kalmasın.
        CoroutineScope(Dispatchers.Default).launch { senderNetwork.leave(); receiverNetwork.leave() }
        httpClient.close()
        super.onCleared()
    }
}
