package org.percin.p2ps.discovery

import java.net.*
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

actual class UdpSocket actual constructor(private val listenPort: Int) {

    private var sendSocket: DatagramSocket? = null
    private var recvSocket: DatagramSocket? = null
    private val running = AtomicBoolean(false)

    actual fun send(host: String, port: Int, data: ByteArray) {
        try {
            val sock = sendSocket ?: DatagramSocket().also {
                it.broadcast = true
                sendSocket = it
            }
            sock.send(DatagramPacket(data, data.size, InetAddress.getByName(host), port))
        } catch (_: Exception) { }
    }

    actual fun startListening(onReceive: (senderHost: String, data: ByteArray) -> Unit) {
        if (running.getAndSet(true)) return
        thread(isDaemon = true, name = "udp-discovery-listener") {
            try {
                val sock = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast    = true
                    soTimeout    = 1_000
                    bind(InetSocketAddress(listenPort))
                }
                recvSocket = sock
                val buf = ByteArray(2048)
                while (running.get()) {
                    try {
                        val pkt = DatagramPacket(buf, buf.size)
                        sock.receive(pkt)
                        val from = pkt.address.hostAddress ?: continue
                        onReceive(from, pkt.data.copyOf(pkt.length))
                    } catch (_: SocketTimeoutException) { }
                }
                sock.close()
            } catch (_: Exception) { }
        }
    }

    actual fun close() {
        running.set(false)
        sendSocket?.close(); sendSocket = null
        recvSocket?.close(); recvSocket = null
    }
}
