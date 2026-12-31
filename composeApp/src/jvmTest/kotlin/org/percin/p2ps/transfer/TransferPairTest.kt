package org.percin.p2ps.transfer

import kotlinx.coroutines.*
import okio.Path.Companion.toPath
import org.percin.p2ps.model.*
import org.percin.p2ps.network.PeerApi
import org.percin.p2ps.network.createHttpClient
import org.percin.p2ps.secure.PairingPrompts
import org.percin.p2ps.secure.SecureClient
import org.percin.p2ps.secure.SecureServer
import org.percin.p2ps.secure.TrustStore
import org.percin.p2ps.server.P2PServer
import org.percin.p2ps.settings.SettingsManager
import org.percin.p2ps.settings.SettingsStore
import java.io.File
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

/** Bellekte duran ayarlar; kullanıcının gerçek ayarlarına dokunulmaz. */
class MemoryStore : SettingsStore {
    private val map = java.util.concurrent.ConcurrentHashMap<String, String>()
    override fun get(key: String) = map[key]
    override fun put(key: String, value: String) { map[key] = value }
}

/** Gerçek HTTP sunucusuyla konuşan gönderici ve alıcı motor çifti. */
abstract class TransferPairTest {
    protected val client = createHttpClient()
    protected val port = ServerSocket(0).use { it.localPort }
    protected val peer = Peer("receiver", "Alıcı", "127.0.0.1", port, "test")
    protected val out = File(newTempDir().toString())
    protected val senderTrust = TrustStore(SettingsManager(MemoryStore()))
    protected val receiverTrust = TrustStore(SettingsManager(MemoryStore()))
    protected val senderCodes = PairingPrompts(timeoutMs = 5_000)
    protected val receiverCodes = PairingPrompts(timeoutMs = 5_000)
    protected open val receiverIdleMs: Long get() = 1_500
    @Volatile protected var senderAlways = false
    @Volatile protected var receiverAlways = false
    protected val sender = FileTransferEngine(
        PeerApi(client), "sender", secureClient = SecureClient(client, senderTrust, "sender", "Gönderen", senderCodes), requireEncryption = { senderAlways }
    )
    protected val receiver = FileTransferEngine(PeerApi(client), "receiver", sessionIdleTimeoutMs = receiverIdleMs, requireEncryption = { receiverAlways }, partials = PartialStore(File(out.parentFile, "kayit-$port/partials.json").path.toPath()))
    protected val chunks = AtomicInteger()
    protected var beforeChunk: (Int) -> Unit = {}
    protected val prompts = CopyOnWriteArrayList<IncomingRequest>()
    protected val states = CopyOnWriteArrayList<TransferState>()
    protected val ui = CoroutineScope(Dispatchers.Default)
    private val receiverSecure = SecureServer(receiverTrust, "receiver", "Alıcı", receiverCodes)
    protected val server = receiverServer(port)

    /** Aynı alıcının sunucusu; başka portla çağrılırsa cihaz adres değiştirmiş olur. */
    protected fun receiverServer(port: Int) = P2PServer("receiver", "Alıcı", port, receiverSecure).apply {
        onTransferRequest = { r, h, e -> receiver.acceptTransfer(r, out.path, h, e) }
        onBatchRequest = { r, h, e -> receiver.acceptBatch(r, out.path, h, e) }
        onBatchFinish = { receiver.finishBatch(it) }
        onSessionCheck = { receiver.isSessionKnown(it) }
        onTransferCancel = { receiver.handleRemoteCancel(it) }
        onChunkReceived = { s, i, d, h -> beforeChunk(chunks.incrementAndGet()); receiver.receiveChunk(s, i, d, h) }
    }

    @BeforeTest
    fun setUp() = runBlocking {
        ui.launch { receiver.incomingRequests.collect { prompts.add(it); it.answer.complete(true) } }
        ui.launch { receiver.receiverProgressFlow.collect { states.add(it) } }
        while (receiver.incomingRequests.subscriptionCount.value == 0 || receiver.receiverProgressFlow.subscriptionCount.value == 0) delay(5)
        server.start()
    }

    @AfterTest
    fun tearDown() {
        ui.cancel(); server.stop(); sender.shutdown(); receiver.shutdown(); client.close()
    }

    protected fun run(block: suspend CoroutineScope.() -> Unit) = runBlocking<Unit> { withTimeout(30_000, block) }

    protected suspend fun until(what: String, cond: () -> Boolean) {
        withTimeoutOrNull(5_000) { while (!cond()) delay(10) } ?: fail("$what gerçekleşmedi: $states")
    }

    protected fun source(vararg files: Pair<String, Int>): File {
        val dir = File(newTempDir().toString(), "Tatil")
        files.forEachIndexed { n, (path, size) ->
            File(dir, path).apply { parentFile.mkdirs() }.writeBytes(ByteArray(size) { (it * 31 + n).toByte() })
        }
        return dir
    }

    protected fun assertSameTree(src: File) {
        fun tree(d: File) = d.walk().filter { it.isFile }.associate { it.relativeTo(d).invariantSeparatorsPath to it.readBytes().toList() }
        val expected = tree(src)
        val actual = tree(File(out, src.name))
        assertEquals(expected.keys, actual.keys)
        for ((k, v) in expected) assertEquals(v, actual[k], k)
    }

}
