package org.percin.p2ps.transfer

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okio.Buffer
import okio.ByteString.Companion.toByteString
import okio.FileSystem
import okio.Path
import okio.Path.Companion.toPath
import okio.Source
import okio.buffer
import org.percin.p2ps.P2PConfig
import org.percin.p2ps.generateUUID
import org.percin.p2ps.model.*
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.picker.PickedFile
import org.percin.p2ps.picker.openFileSource
import org.percin.p2ps.picker.toBatchEntry
import org.percin.p2ps.direct.DirectGrants
import org.percin.p2ps.direct.DirectSender
import org.percin.p2ps.secure.SecureClient
import org.percin.p2ps.secure.SecureException
import org.percin.p2ps.secure.SecureLink
import kotlin.time.TimeSource

/** Transfer durumu — UI'a iletilir */
data class TransferState(
    val progress: Float,          // 0..1, hata durumunda -1
    val speedBytesPerSec: Long,   // anlık hız (bytes/s)
    val elapsedMs: Long,          // geçen süre
    val errorMessage: String? = null,
    // Toplu aktarımda: kaçıncı dosya, toplam dosya, o anki dosyanın adı
    val fileIndex: Int = 0,
    val fileCount: Int = 0,
    val fileName: String? = null
)

/** Hata zinciri — kök nedene kadar gider */
fun Throwable.rootCauseMessage(): String {
    var t: Throwable = this
    val seen = mutableSetOf<Throwable>()
    val parts = mutableListOf<String>()
    while (!seen.contains(t)) {
        seen.add(t)
        val msg = t.message?.takeIf { it.isNotBlank() } ?: t::class.simpleName ?: "Bilinmeyen hata"
        parts.add(msg)
        t = t.cause ?: break
    }
    return parts.distinct().joinToString("\n↳ ")
}

/** Kimliği ekler, [max] aşılınca en eskileri atar. */
internal fun Set<String>.plusRecent(id: String, max: Int): Set<String> {
    val all = this + id
    return if (all.size > max) all.drop(all.size - max).toSet() else all
}

class TransferRejectedException(reason: String?) :
    Exception("Karşı taraf reddetti: ${reason ?: "neden belirtilmedi"}")

class PeerAbortedException(message: String) : Exception(message)

class FileTransferEngine(
    private val api: PeerApi,
    private val selfId: String,
    private val fileSystem: FileSystem = FileSystem.SYSTEM,
    private val sessionIdleTimeoutMs: Long = P2PConfig.SESSION_IDLE_TIMEOUT_MS,
    private val partials: PartialStore = PartialStore(null),
    private val secureClient: SecureClient? = null,
    /** "Her zaman şifreli" ayarı: şifresiz gönderilmez ve şifresiz istekler reddedilir. */
    private val requireEncryption: () -> Boolean = { false },
    private val directSender: DirectSender? = null,
    private val resolvePeer: (String) -> Peer? = { null },
    private val searchPeers: () -> Unit = {},
    private val reconnectMs: Long = P2PConfig.RECONNECT_TIMEOUT_MS,
    private val directMinBytes: Long = P2PConfig.DIRECT_MIN_BYTES,
    /** Ayarlardaki eşleştirme kodu. Boş/null ise yalnızca kullanıcı onayı yeterlidir. */
    private val pairingCodeProvider: () -> String? = { null }
) : DirectGrants {
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    /** Alıcı tarafı ilerleme / hata olayları (UI dinler). */
    val receiverProgressFlow = MutableSharedFlow<TransferState>(
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    /** Gelen transfer istekleri; UI kullanıcıya sorup [IncomingRequest.answer] ile yanıtlar. */
    val incomingRequests = MutableSharedFlow<IncomingRequest>(
        extraBufferCapacity = 10
    )

    // ── Alıcı durumu ─────────────────────────────────────────────────────────
    private val activeSessions = mutableMapOf<String, ReceiverSession>()
    private val batches = mutableMapOf<String, IncomingBatch>()
    private val completedSessions = mutableSetOf<String>()
    private val failedSessions = mutableMapOf<String, String>()
    private val limiter = RequestLimiter()
    private val sessionMutex = Mutex()
    private val promptMutex = Mutex()
    private val cancelledByReceiver = MutableStateFlow<Set<String>>(emptySet())

    /** Şu an alınan oturumun ya da toplu aktarımın kimliği (UI'daki "İptal Et" bunu kullanır). */
    val activeReceiveSessionId = MutableStateFlow<String?>(null)

    /** Yarım alınmış, şu an sürmeyen dosyalar ("Al" ekranında listelenir). */
    val partialFiles = MutableStateFlow<List<PartialFile>>(emptyList())
    private var partialDir: Path? = null

    /** Oturum kilidi dışında çağrılır. */
    suspend fun refreshPartials(downloadDir: String? = null) = withContext(Dispatchers.Default) {
        if (downloadDir != null) partialDir = downloadDir.toPath().normalized()
        sessionMutex.withLock {
            val active = activeSessions.values.map { it.targetPath }.toSet()
            partialFiles.value = partials.list(partialDir) { it in active }
        }
    }

    suspend fun deletePartial(item: PartialFile) {
        withContext(Dispatchers.Default) {
            val target = item.path.toPath()
            sessionMutex.withLock {
                if (activeSessions.values.none { it.targetPath == target }) {
                    try { partials.delete(target) } catch (_: okio.IOException) { }   // silinemeyen listede kalır
                }
            }
        }
        refreshPartials()
    }

    private fun pairingCode(): String? = pairingCodeProvider()?.takeIf { it.isNotBlank() }

    /**
     * Gönderilecek kod jetonu. Şifresiz gönderimde hiç yollanmaz: ağı dinleyen biri kısa bir kodu jetondan
     * bir saniyede bulabilir.
     */
    private fun authFor(route: TransferRoute, subject: String): String? =
        if (route.link == null) null else pairingCode()?.let { pairingAuthToken(it, selfId, subject) }

    private fun clearActive(sessionId: String) {
        activeReceiveSessionId.update { if (it == sessionId) null else it }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  GÖNDERİCİ
    // ══════════════════════════════════════════════════════════════════════════

    /** Dosyanın içeriğinden türetilen kimlik ve parça bilgisiyle metadata üretir. */
    suspend fun prepareMetadata(
        file: PickedFile,
        chunkSize: Long = P2PConfig.DEFAULT_CHUNK_SIZE
    ): FileMetadata = withContext(Dispatchers.Default) {
        FileMetadata(
            id = computeFileId(file),
            name = file.name,
            totalSize = file.size,
            chunkSize = chunkSize,
            totalChunks = chunkCountFor(file.size, chunkSize),
            mimeType = file.mimeType
        )
    }

    /** Gönderirken ağla ilgili bilgi ("duraklatıldı", "eski ağa dönülüyor"); söylenecek bir şey yoksa null. */
    val sendNotice = MutableStateFlow<String?>(null)
    private val currentRoute = MutableStateFlow<TransferRoute?>(null)

    private suspend fun secureLink(peer: Peer): SecureLink =
        (secureClient ?: throw SecureException("Şifreli gönderim kullanılamıyor")).connect(peer)

    /** Şifreli kanal kurulamazsa hata fırlatır; şifresize dönmez. */
    private suspend fun openRoute(peer: Peer, encrypt: Boolean) = TransferRoute(
        original = peer,
        link = if (encrypt || requireEncryption()) secureLink(peer) else null,
        direct = directSender, openControl = ::secureLink, resolve = resolvePeer, ping = api::ping,
        reconnectMs = reconnectMs, search = searchPeers, onNotice = { sendNotice.value = it }
    )

    /** Alıcı onayladıktan sonra çağrılır: istenmişse ve değecek büyüklükteyse önce hızlı ağa geçilir. */
    private suspend fun started(route: TransferRoute, id: String, direct: Boolean, bytes: Long) {
        route.grantId = id
        currentRoute.value = route
        if (!direct || directSender == null) return
        if (bytes >= directMinBytes) switchNetwork(route, true).join()
        else route.notice("Aktarım küçük olduğu için mevcut ağdan gidiyor.")
    }

    private suspend fun closeRoute(route: TransferRoute) {
        currentRoute.compareAndSet(route, null)
        route.close()
    }

    /** Aktarım sürerken açılıp kapatılabilir; süren aktarım yoksa bir şey yapmaz. */
    fun setDirect(on: Boolean) {
        switchNetwork(currentRoute.value ?: return, on)
    }

    private fun switchNetwork(route: TransferRoute, on: Boolean): Job {
        val previous = route.switching
        return scope.launch {
            previous?.cancelAndJoin()   // hızlıca açıp kapatınca son seçim geçerli olur
            if (on) route.goDirect() else route.goHome()
        }.also { route.switching = it }
    }

    /** Tek dosya gönderir. Başarısızlıkta hata fırlatır. */
    suspend fun sendFile(
        peer: Peer,
        metadata: FileMetadata,
        file: PickedFile,
        encrypt: Boolean = false,
        direct: Boolean = false,
        onProgress: (TransferState) -> Unit
    ) = withContext(Dispatchers.Default) {
        val route = openRoute(peer, encrypt)
        var sessionId: String? = null
        val tracker = ProgressTracker(metadata.totalSize, 0L, onProgress)
        try {
            sendOneFile(route, metadata, file, null, tracker, direct) { id, left ->
                sessionId = id
                started(route, id, direct, left)
            }
        } catch (e: Exception) {
            sessionId?.let {
                tracker.flush()
                if (e is CancellationException) notifyCancel(route, it)
            }
            throw e
        } finally {
            closeRoute(route)
        }
    }

    /**
     * Dosyaları tek onayla sırayla gönderir. Okunamayan dosyalar atlanır ve sonuçta döner;
     * diğer hatalar fırlatılır. [isSent]: önceki denemede gitmiş dosyalar.
     */
    suspend fun sendBatch(
        peer: Peer,
        files: List<PickedFile>,
        isSent: (PickedFile) -> Boolean = { false },
        onFileSent: suspend (PickedFile) -> Unit = {},
        encrypt: Boolean = false,
        direct: Boolean = false,
        onProgress: (TransferState) -> Unit
    ): List<PickedFile> = withContext(Dispatchers.Default) {
        val (sent, rest) = files.partition(isSent)
        if (rest.isEmpty()) return@withContext emptyList()
        val entries = rest.map { it.toBatchEntry() }
        val route = openRoute(peer, encrypt)
        val res = api.startBatch(
            peer, BatchStartRequest(selfId, entries, authFor(route, manifestHash(entries)), direct), route.link
        ).getOrThrow()
        if (!res.accepted) throw TransferRejectedException(res.reason)

        val skipped = mutableListOf<PickedFile>()
        val tracker = ProgressTracker(files.sumOf { it.size }, sent.sumOf { it.size }, onProgress)
        try {
            started(route, res.batchId, direct, rest.sumOf { it.size })
            rest.forEachIndexed { i, file ->
                ensureActive()
                tracker.startFile(sent.size + i + 1, files.size, file.name)
                val metadata = try {
                    prepareMetadata(file)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {   // silinmiş, kilitli ya da izni kalkmış dosya diğerlerini durdurmasın
                    null
                }
                if (metadata == null) {
                    skipped.add(file)
                    tracker.skip(file.size)
                } else {
                    sendOneFile(route, metadata, file, res.batchId, tracker) { _, _ -> }
                    onFileSent(file)
                }
            }
            api.finishBatch(route.peer, res.batchId, route.link)
            if (skipped.size == rest.size) throw Exception("Seçilen dosyalar okunamadı")
            skipped
        } catch (e: Exception) {
            tracker.flush()
            // Alıcı kendisi durdurduysa zaten biliyor; diğer hatalarda boşuna beklemesin.
            if (e !is PeerAbortedException && e !is TransferRejectedException) notifyCancel(route, res.batchId)
            throw e
        } finally {
            closeRoute(route)
        }
    }

    /** İptal edilmiş coroutine içinde de gönderilebilsin diye NonCancellable. */
    private suspend fun notifyCancel(route: TransferRoute, id: String) {
        withContext(NonCancellable) {
            withTimeoutOrNull(3_000) { api.cancelTransfer(route.peer, id, route.link) }
        }
    }

    /** [onSession]: oturum kimliği ve gönderilecek bayt; parçalar bundan sonra yola çıkar. */
    private suspend fun sendOneFile(
        route: TransferRoute,
        metadata: FileMetadata,
        file: PickedFile,
        batchId: String?,
        tracker: ProgressTracker,
        direct: Boolean = false,
        onSession: suspend (String, Long) -> Unit
    ) {
        val request = TransferStartRequest(
            requesterId = selfId,
            fileMetadata = metadata,
            batchId = batchId,
            relativePath = file.relativePath,
            auth = authFor(route, metadata.id),
            direct = direct
        )
        var recoveries = 0
        var at = route.ready()
        var started = api.startTransferSession(at.peer, request, route.link)
        // Toplu aktarımda onay zaten verildi, kopan istek yinelenebilir. Tek dosyada kullanıcıya ikinci kez sorulmaz.
        while (batchId != null && started.exceptionOrNull()?.isNetworkError() == true && recoveries++ < MAX_RECOVERIES && route.recover(at)) {
            at = route.ready()
            started = api.startTransferSession(at.peer, request, route.link)
        }
        val startRes = started.getOrThrow()
        if (!startRes.accepted) throw TransferRejectedException(startRes.reason)
        val sid = startRes.sessionId

        val acked = startRes.receivedChunks.filter { it in 0 until metadata.totalChunks }.toSet()
        val ackedBytes = acked.sumOf { chunkLengthFor(it, metadata.totalSize, metadata.chunkSize).toLong() }
        tracker.skip(ackedBytes)
        onSession(sid, metadata.totalSize - ackedBytes)

        val queue = Channel<Int>(Channel.UNLIMITED)
        for (idx in 0 until metadata.totalChunks) if (idx !in acked) queue.trySend(idx)
        queue.close()

        coroutineScope {
            repeat(minOf(CONCURRENCY, metadata.totalChunks - acked.size)) {
                launch {
                    for (idx in queue) {
                        ensureActive()
                        sendOneChunk(route, sid, file, metadata, idx)
                        tracker.add(chunkLengthFor(idx, metadata.totalSize, metadata.chunkSize).toLong())
                    }
                }
            }
        }
    }

    private suspend fun sendOneChunk(
        route: TransferRoute,
        sessionId: String,
        file: PickedFile,
        metadata: FileMetadata,
        idx: Int
    ) {
        val offset = idx.toLong() * metadata.chunkSize
        val length = chunkLengthFor(idx, metadata.totalSize, metadata.chunkSize)
        val data = readChunk(file, offset, length)
        val sha = data.toByteString().sha256().hex()

        var attempt = 0
        var recoveries = 0
        while (true) {
            val at = route.ready()
            val result = route.untilMoved(at) { SendOutcome(api.sendChunk(at.peer, sessionId, idx, data, sha, route.link)) }?.result ?: continue
            val ack = result.getOrNull()
            if (ack?.success == true) return
            if (ack?.fatal == true) {
                throw PeerAbortedException(ack.errorMessage ?: "Karşı taraf transferi durdurdu")
            }
            if (route.changedSince(at)) {   // istek ağ değişirken koptu; yeni ağdan yinelenir
                attempt = 0
                continue
            }
            val error = result.exceptionOrNull()
            ++attempt
            // Ağ kopmuşsa aynı adresi zorlamak yerine cihazın yeniden görünmesi beklenir.
            if (attempt > 1 && error?.isNetworkError() == true) {
                if (recoveries < MAX_RECOVERIES && route.recover(at)) {
                    delay(500L * recoveries++)
                    attempt = 0
                    continue
                }
            } else if (attempt < MAX_ATTEMPTS) {
                delay(500L * attempt)
                continue
            }
            throw Exception("Parça $idx gönderilemedi ($MAX_ATTEMPTS deneme): ${ack?.errorMessage ?: error?.rootCauseMessage() ?: "Bağlantı hatası"}")
        }
    }

    private class SendOutcome(val result: Result<ChunkAck>)

    private fun readChunk(file: PickedFile, offset: Long, length: Int): ByteArray {
        val source = openFileSource(file, offset).buffer()
        try {
            return source.readByteArray(length.toLong())
        } finally {
            source.close()
        }
    }

    /** Ad + boyut + başta/ortada/sonda 64 KB'lık örneklerden SHA-256 türetir. */
    private fun computeFileId(file: PickedFile): String {
        val size = file.size
        val offsets = listOf(
            0L,
            maxOf(0L, size / 2 - SAMPLE / 2),
            maxOf(0L, size - SAMPLE)
        ).distinct()
        val buf = Buffer()
        buf.writeUtf8("${file.name}|$size|")
        for (off in offsets) {
            val want = minOf(SAMPLE, size - off)
            buf.write(readSample(openFileSource(file, off), want))
        }
        return buf.readByteString().sha256().hex().take(32)
    }

    private fun readSample(source: Source, max: Long): ByteArray {
        val b = source.buffer()
        try {
            b.request(max)
            return b.readByteArray(minOf(max, b.buffer.size))
        } finally {
            b.close()
        }
    }

    /** Birden çok işçi coroutine'in güvenle güncelleyebildiği ilerleme / hız hesaplayıcı. */
    private class ProgressTracker(
        private val totalSize: Long,
        initialBytes: Long,
        private val onProgress: (TransferState) -> Unit
    ) {
        private val mutex = Mutex()
        private val clock = TimeSource.Monotonic.markNow()
        private var sent = initialBytes
        private var speedAtMs = 0L
        private var speedAtBytes = initialBytes
        private var speed = 0L
        private var lastUiMs = -1_000L
        private var fileIndex = 0
        private var fileCount = 0
        private var fileName: String? = null

        suspend fun startFile(index: Int, count: Int, name: String) = mutex.withLock {
            fileIndex = index
            fileCount = count
            fileName = name
        }

        suspend fun add(n: Long) = mutex.withLock {
            sent += n
            val now = clock.elapsedNow().inWholeMilliseconds
            val dt = now - speedAtMs
            if (dt >= 500) {
                speed = (sent - speedAtBytes) * 1000L / dt
                speedAtMs = now
                speedAtBytes = sent
            }
            emit(now, force = sent >= totalSize)
        }

        /** Gönderilmesi gerekmeyen baytlar: ilerlemeye sayılır, hıza sayılmaz. */
        suspend fun skip(n: Long) = mutex.withLock {
            sent += n
            speedAtBytes += n
            emit(clock.elapsedNow().inWholeMilliseconds, force = fileCount == 0)
        }

        /** Aktarım kesildi: kısıtlamaya takılan son ilerlemeyi de bildirir ("yarım kalanlar"daki yüzde). */
        suspend fun flush() = withContext(NonCancellable) {
            mutex.withLock { emit(clock.elapsedNow().inWholeMilliseconds, force = true) }
        }

        private fun emit(now: Long, force: Boolean) {
            if (!force && now - lastUiMs < 150) return
            lastUiMs = now
            onProgress(
                TransferState(
                    progress = if (totalSize <= 0L) 1f else (sent.toFloat() / totalSize).coerceIn(0f, 1f),
                    speedBytesPerSec = speed,
                    elapsedMs = now,
                    fileIndex = fileIndex, fileCount = fileCount, fileName = fileName
                )
            )
        }
    }

    // ══════════════════════════════════════════════════════════════════════════
    //  ALICI
    // ══════════════════════════════════════════════════════════════════════════

    suspend fun acceptTransfer(
        req: TransferStartRequest,
        downloadDir: String,
        host: String = "",
        encrypted: Boolean = false
    ): TransferStartResponse {
        if (!encrypted && requireEncryption()) return reject(ENCRYPTION_REQUIRED)
        val meta = req.fileMetadata
        validateMetadata(meta)?.let { return reject(it) }
        checkSender(host, req.requesterId, meta.id, req.auth, encrypted)?.let { return reject(it) }
        val relative = req.savedPath() ?: return reject("Geçersiz dosya yolu")

        if (req.batchId != null) return acceptBatchFile(req.batchId, req, BatchEntry(relative, meta.totalSize), encrypted)

        val basePath = resolveInside(downloadDir, relative)
            ?: return reject("Dosya yolu indirme klasörünün dışına çıkıyor")
        val request = IncomingRequest(req.requesterId, listOf(BatchEntry(relative, meta.totalSize)), encrypted, req.direct)
        askUser(request, host)?.let { return reject(it) }
        return openSession(basePath, meta, null).also { if (it.accepted) remember(it.sessionId, request) }
    }

    // ── Hızlı doğrudan bağlantı izni ─────────────────────────────────────────

    private class Grant(val senderId: String, var direct: Boolean)
    private val grants = mutableMapOf<String, Grant>()

    private suspend fun remember(id: String, request: IncomingRequest) = sessionMutex.withLock {
        grants[id] = Grant(request.requesterId, request.allowDirect)
        if (grants.size > MAX_REMEMBERED) grants.remove(grants.keys.first())
    }

    private fun isOpenLocked(id: String) = id in activeSessions || id in batches

    override suspend fun isGranted(id: String, senderId: String): Boolean? = sessionMutex.withLock {
        grants[id]?.takeIf { it.senderId == senderId && isOpenLocked(id) }?.direct
    }

    override suspend fun grant(id: String) = sessionMutex.withLock { grants[id]?.direct = true }

    override suspend fun idleMs(id: String): Long? =
        sessionMutex.withLock { batches[id]?.idleMs() ?: activeSessions[id]?.idleMs() }

    override suspend fun touch(id: String) = sessionMutex.withLock {
        batches[id]?.touch()
        activeSessions[id]?.touch()
        Unit
    }

    /** Dosya listesini kullanıcıya bir kez sorar; onaylanırsa dosyalar [BatchStartResponse.batchId] ile gelir. */
    suspend fun acceptBatch(req: BatchStartRequest, downloadDir: String, host: String = "", encrypted: Boolean = false): BatchStartResponse {
        fun reject(reason: String) = BatchStartResponse("", false, reason)

        if (!encrypted && requireEncryption()) return reject(ENCRYPTION_REQUIRED)
        if (req.files.isEmpty()) return reject("Dosya listesi boş")
        if (req.files.size > P2PConfig.MAX_BATCH_FILES) return reject("Tek seferde en fazla ${P2PConfig.MAX_BATCH_FILES} dosya gönderilebilir")
        if (req.files.any { it.size !in 0L..P2PConfig.MAX_FILE_SIZE }) return reject("Geçersiz dosya boyutu")
        checkSender(host, req.requesterId, manifestHash(req.files), req.auth, encrypted)?.let { return reject(it) }
        val files = req.files.map {
            val path = PathSanitizer.safeRelativePath(it.path, null)
            if (path == null || resolveInside(downloadDir, path) == null) return reject("Geçersiz dosya yolu")
            BatchEntry(path, it.size)
        }

        val request = IncomingRequest(req.requesterId, files, encrypted, req.direct)
        askUser(request, host)?.let { return reject(it) }

        val batch = IncomingBatch("bat_" + newToken(), req.requesterId, downloadDir, files, encrypted)
        sessionMutex.withLock { batches[batch.id] = batch }
        remember(batch.id, request)
        activeReceiveSessionId.value = batch.id
        watchIdle(batch)
        return BatchStartResponse(batch.id, true)
    }

    private suspend fun acceptBatchFile(
        batchId: String,
        req: TransferStartRequest,
        entry: BatchEntry,
        encrypted: Boolean
    ): TransferStartResponse {
        val batch = sessionMutex.withLock {
            val b = batches[batchId]?.takeIf { it.requesterId == req.requesterId && it.encrypted == encrypted }
                ?: return reject(if (batchId in cancelledByReceiver.value) CANCELLED_BY_RECEIVER else "Toplu aktarım oturumu kapanmış")
            b.touch()
            b.session?.let { open ->
                // Yanıtı yolda kaybolan istek yinelendi: aynı oturum sürer.
                if (open.metadata == req.fileMetadata && b.current == entry) return TransferStartResponse(open.sessionId, true, receivedChunks = open.snapshot())
                return reject("Önceki dosya henüz bitmedi")
            }
            if (!b.take(entry)) return reject("Dosya onaylanan listede yok: ${entry.path}")
            b
        }
        val basePath = resolveInside(batch.downloadDir, entry.path) ?: return reject("Geçersiz dosya yolu")
        val res = openSession(basePath, req.fileMetadata, batch)
        if (!res.accepted && endBatch(batchId) != null) {
            emitFailure(res.reason)
        }
        return res
    }

    /** Bekletme süresi ve eşleştirme kodu denetimi. Sorun yoksa null, varsa ret nedeni. */
    private suspend fun checkSender(host: String, requesterId: String, subject: String, auth: String?, encrypted: Boolean): String? {
        limiter.waitSeconds(host)?.let { return "Çok sık istek gönderildi, $it saniye sonra yeniden deneyin" }
        val code = pairingCode() ?: return null
        if (!encrypted) return CODE_NEEDS_ENCRYPTION
        if (auth == pairingAuthToken(code, requesterId, subject)) return null
        limiter.failed(host)
        return "Eşleştirme kodu uyuşmuyor"
    }

    /** Kullanıcıya sorar. Kabul edilirse null, edilmezse ret nedeni. */
    private suspend fun askUser(request: IncomingRequest, host: String): String? {
        if (incomingRequests.subscriptionCount.value == 0) return "Alıcı uygulama henüz hazır değil"
        if (!promptMutex.tryLock()) return "Alıcı başka bir isteği yanıtlıyor"
        val accepted = try {
            incomingRequests.emit(request)
            val answer = withTimeoutOrNull(P2PConfig.ACCEPT_TIMEOUT_MS) { request.answer.await() }
            if (answer == null) request.answer.complete(false)
            answer == true
        } finally {
            promptMutex.unlock()
        }
        if (accepted) limiter.succeeded(host) else limiter.failed(host)
        return if (accepted) null else "Kullanıcı reddetti veya yanıt vermedi"
    }

    private fun reject(reason: String) = TransferStartResponse("", false, reason)

    private fun emitFailure(message: String?) {
        receiverProgressFlow.tryEmit(TransferState(-1f, 0L, 0L, message))
    }

    private fun resolveInside(downloadDir: String, relative: String): Path? {
        val root = downloadDir.toPath().normalized()
        val path = (root / relative).normalized()
        return path.takeIf { it.toString().startsWith(root.toString() + Path.DIRECTORY_SEPARATOR) }
    }

    private suspend fun openSession(basePath: Path, meta: FileMetadata, batch: IncomingBatch?): TransferStartResponse {
        return try {
            var done: TransferState? = null

            val res = sessionMutex.withLock {
                if (batch != null && batches[batch.id] !== batch) return@withLock reject(CANCELLED_BY_RECEIVER)
                if (activeSessions.size >= MAX_SESSIONS) {
                    return@withLock reject("Çok fazla eşzamanlı transfer var")
                }
                val target = chooseTarget(basePath, meta)
                val session = ReceiverSession("trx_" + newToken(), meta, target, fileSystem, batch)
                // Aynı hedefe yazan eski oturum varsa kapat (devam etme senaryosu).
                activeSessions.values.filter { it.targetPath == target }.forEach {
                    closeLocked(it)
                }
                session.open()
                if (session.isComplete()) {
                    // Sıfır baytlık dosya ya da önceki denemede tüm parçalar gelmiş.
                    session.finish()
                    partials.remove(target)
                    rememberCompletedLocked(session.sessionId)
                    done = if (batch == null) TransferState(1f, 0L, 0L) else fileDoneLocked(batch, meta.totalSize)
                } else {
                    activeSessions[session.sessionId] = session
                    if (!session.isSmall) partials.add(target)
                    if (batch == null) {
                        activeReceiveSessionId.value = session.sessionId
                        watchIdle(session)
                    } else {
                        batch.session = session
                    }
                }
                TransferStartResponse(session.sessionId, true, receivedChunks = session.snapshot())
            }
            done?.let { receiverProgressFlow.tryEmit(it) }
            res
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reject("Dosya oluşturulamadı: ${e.rootCauseMessage()}")
        }
    }

    /** [sessionMutex] altında çağrılır: dosyaya gerçek adını verir. */
    private suspend fun finishLocked(session: ReceiverSession) {
        session.finish()
        partials.remove(session.targetPath)
        activeSessions.remove(session.sessionId)
        rememberCompletedLocked(session.sessionId)
    }

    /** [sessionMutex] altında çağrılır. Yalnızca geç gelen tekrar parçalar için gerekir; en eskiler unutulur. */
    private fun rememberCompletedLocked(sessionId: String) {
        completedSessions.add(sessionId)
        if (completedSessions.size > MAX_REMEMBERED) completedSessions.remove(completedSessions.first())
    }

    /** [sessionMutex] altında çağrılır. Listenin son dosyasıysa bitiş durumunu döner. */
    private fun fileDoneLocked(batch: IncomingBatch, size: Long): TransferState? {
        if (!batch.fileDone(size)) return null
        batches.remove(batch.id)
        clearActive(batch.id)
        return batch.finished()
    }

    suspend fun receiveChunk(
        sessionId: String,
        chunkIndex: Int,
        data: ByteArray,
        sha256: String?
    ): ChunkAck {
        val session = sessionMutex.withLock {
            if (sessionId in completedSessions) return ChunkAck(chunkIndex, true) // tekrar gelen son parça
            activeSessions[sessionId]?.also { it.touch(); it.batch?.touch() }
        } ?: return ChunkAck(
            chunkIndex, false,
            if (sessionId in cancelledByReceiver.value) CANCELLED_BY_RECEIVER
            else failedSessions[sessionId] ?: "Oturum bulunamadı: $sessionId",
            fatal = true
        )
        val batch = session.batch

        return try {
            val result = session.write(chunkIndex, data, sha256)
            if (result.complete) {
                val done = sessionMutex.withLock {
                    if (sessionId !in activeSessions) return@withLock null   // bitişi başka bir parça bildirdi ya da iptal edildi
                    finishLocked(session)
                    if (batch != null) fileDoneLocked(batch, session.metadata.totalSize)
                    else TransferState(1f, 0L, result.elapsedMs)
                }
                clearActive(sessionId)
                done?.let { receiverProgressFlow.tryEmit(it) }
            } else if (batch != null) {
                sessionMutex.withLock { batch.progress(result.receivedBytes, session.targetPath.name) }
                    ?.let { receiverProgressFlow.tryEmit(it) }
            } else if (result.emitProgress) {
                val progress = result.receivedBytes.toFloat() / session.metadata.totalSize
                receiverProgressFlow.tryEmit(TransferState(progress, result.speedBytesPerSec, result.elapsedMs))
            }
            ChunkAck(chunkIndex, true)
        } catch (e: ChunkRejectedException) {
            // Bozuk / hatalı parça: gönderici yeniden deneyecek, UI'da hata göstermeye gerek yok.
            ChunkAck(chunkIndex, false, e.message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (sessionId in cancelledByReceiver.value) {   // iptal, parça yazılırken geldi
                return ChunkAck(chunkIndex, false, CANCELLED_BY_RECEIVER, fatal = true)
            }
            val err = e.rootCauseMessage()
            // Paralel parçaların yalnızca ilki hatayı bildirir; diğerleri de göndericiye aynı nedeni söyler.
            sessionMutex.withLock {
                if (sessionId in activeSessions) failedSessions[sessionId] = err
                if (failedSessions.size > MAX_REMEMBERED) failedSessions.remove(failedSessions.keys.first())
            }
            if ((if (batch != null) endBatch(batch.id) else removeSession(sessionId)) != null) {
                emitFailure(err)
            }
            ChunkAck(chunkIndex, false, err, fatal = true)
        }
    }

    /** Oturum sürüyor ya da az önce tamamlandı mı? (sunucu, gövdeyi okumadan önce sorar) */
    suspend fun isSessionKnown(sessionId: String): Boolean =
        sessionMutex.withLock { sessionId in activeSessions || sessionId in completedSessions }

    /** Gönderici haber vermeden koparsa oturumu kapatır; meta kaldığı için sonra devam edilebilir. */
    private fun watchIdle(session: ReceiverSession) {
        scope.launch {
            while (true) {
                delay((sessionIdleTimeoutMs - session.idleMs()).coerceAtLeast(1))
                val expired = sessionMutex.withLock {
                    if (activeSessions[session.sessionId] !== session) return@launch
                    (session.idleMs() >= sessionIdleTimeoutMs)
                        .also { if (it) closeLocked(session) }
                }
                if (expired) break
            }
            val wasShown = activeReceiveSessionId.value == session.sessionId
            clearActive(session.sessionId)
            refreshPartials()
            if (wasShown) emitFailure(SENDER_SILENT)
        }
    }

    /** Aynı denetimin toplu aktarım hali: dosya aralarındaki sessizliği de kapsar. */
    private fun watchIdle(batch: IncomingBatch) {
        scope.launch {
            while (batch.idleMs() < sessionIdleTimeoutMs) {
                delay((sessionIdleTimeoutMs - batch.idleMs()).coerceAtLeast(1))
                if (sessionMutex.withLock { batches[batch.id] !== batch }) return@launch
            }
            if (endBatch(batch.id) != null) emitFailure(SENDER_SILENT)
        }
    }

    suspend fun getStatus(sessionId: String): List<Int> =
        sessionMutex.withLock { activeSessions[sessionId] }?.snapshot() ?: emptyList()

    /** Alıcı kullanıcısı transferi iptal etti ([id] oturum ya da toplu aktarım). Meta kalır; sonra devam edilebilir. */
    fun cancelTransfer(id: String) {
        cancelledByReceiver.update { it.plusRecent(id, MAX_REMEMBERED) }
        scope.launch {
            if (endBatch(id, byReceiver = true) == null) removeSession(id)
        }
    }

    /** Gönderici iptal etti (veya bağlantıyı bıraktı). */
    fun handleRemoteCancel(id: String) {
        scope.launch {
            // Bilinmeyen kimlikle gelen (sahte ya da gecikmiş) iptal, süren transferin ekranını bozmasın.
            if (endBatch(id) == null) {
                val session = sessionMutex.withLock { activeSessions[id] } ?: return@launch
                if (session.batch != null) endBatch(session.batch.id) ?: return@launch
                else removeSession(id) ?: return@launch
            }
            emitFailure("Gönderici cihaz transferi iptal etti")
        }
    }

    /** Gönderici listeyi bitirdi. Bütün dosyalar geldiyse toplu aktarım zaten kapanmıştır. */
    suspend fun finishBatch(batchId: String) {
        val batch = endBatch(batchId) ?: return
        if (batch.doneFiles > 0) receiverProgressFlow.tryEmit(batch.finished())
        else emitFailure("Gönderici dosyaları okuyamadı")
    }

    /** Toplu aktarımı ve açık dosyasını kapatır; zaten kapalıysa null. */
    private suspend fun endBatch(batchId: String, byReceiver: Boolean = false): IncomingBatch? {
        val batch = sessionMutex.withLock {
            batches.remove(batchId)?.also { b ->
                b.session?.let { s ->
                    if (byReceiver) cancelledByReceiver.update { it.plusRecent(s.sessionId, MAX_REMEMBERED) }
                    closeLocked(s)
                }
            }
        } ?: return null
        clearActive(batchId)
        refreshPartials()
        return batch
    }

    /** Uygulama kapanırken açık dosya tutamaçlarını bırakır. */
    fun shutdown() {
        val sessions = activeSessions.values.toList()
        activeSessions.clear()
        batches.clear()
        sessions.forEach { it.closeNow() }
        scope.cancel()
    }

    /** Oturumu kapatıp listeden çıkarır; zaten yoksa null. */
    private suspend fun removeSession(sessionId: String): ReceiverSession? {
        clearActive(sessionId)
        return sessionMutex.withLock { activeSessions[sessionId]?.also { closeLocked(it) } }?.also { refreshPartials() }
    }

    /**
     * [sessionMutex] altında çağrılır. Dosya, oturum listeden çıkmadan kapanmalı: yoksa hemen yeniden
     * bağlanan gönderici için açılan oturum aynı dosyaya ve meta kaydına eskisiyle birlikte yazabilir.
     */
    private suspend fun closeLocked(session: ReceiverSession) {
        session.close()
        partials.add(session.targetPath)
        activeSessions.remove(session.sessionId)
    }

    /**
     * Hedef dosya adını seçer: boşsa kullan; aynı dosyanın yarım kalmış hali varsa ona devam et;
     * aksi halde var olan bir dosyanın üzerine yazmamak için "ad (1).uzantı" dene.
     * [sessionMutex] altında çağrılır: şu an alınan küçük dosyaların diskte kaydı yoktur, oturumlara da bakılır.
     */
    private fun chooseTarget(base: Path, meta: FileMetadata): Path = freeName(base) { path ->
        val active = activeSessions.values.firstOrNull { it.targetPath == path }?.metadata
        if (active != null) {
            return@freeName active.id == meta.id && active.totalSize == meta.totalSize && active.chunkSize == meta.chunkSize
        }
        val saved = PartialMeta.read(fileSystem, metaPathFor(path))
        val taken = fileSystem.exists(path)
        val partExists = fileSystem.exists(partPathFor(path))
        if (saved != null && saved.matches(meta)) !taken || partExists || saved.legacy
        else !taken && (saved == null || !partExists)
    }

    private fun newToken(): String =
        (generateUUID() + generateUUID()).replace("-", "")

    private companion object {
        const val CONCURRENCY = 4
        const val MAX_ATTEMPTS = 3
        /** Bir parça için bağlantının geri gelmesi kaç kez beklenir. */
        const val MAX_RECOVERIES = 5
        const val MAX_SESSIONS = 16
        /** Bitmiş / iptal edilmiş oturumlardan kaçının kimliği hatırlanır. */
        const val MAX_REMEMBERED = 1_000
        const val SAMPLE = 64L * 1024
        const val ENCRYPTION_REQUIRED = "Bu cihaz yalnızca şifreli gönderim kabul ediyor. Gönderirken \"Şifreli gönder\"i açın (gerekiyorsa uygulamayı güncelleyin)."
        const val CODE_NEEDS_ENCRYPTION = "Bu cihaz eşleştirme kodu kullanıyor ve yalnızca şifreli gönderim kabul ediyor. Gönderirken \"Şifreli gönder\"i açın (gerekiyorsa uygulamayı güncelleyin)."
        const val CANCELLED_BY_RECEIVER = "Alıcı transferi iptal etti"
        const val SENDER_SILENT = "Gönderici yanıt vermiyor. Dosya yeniden gönderilirse kaldığı yerden devam eder."
    }
}
