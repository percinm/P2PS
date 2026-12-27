package org.percin.p2ps.discovery

import kotlinx.cinterop.*
import platform.darwin.inet_addr
import platform.darwin.inet_ntoa
import platform.posix.*
import kotlin.concurrent.AtomicInt
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.TransferMode
import kotlin.native.concurrent.Worker

@OptIn(ExperimentalForeignApi::class, ObsoleteWorkersApi::class)
actual class UdpSocket actual constructor(private val listenPort: Int) {

    private val running = AtomicInt(0)   // 0=stop 1=run

    actual fun send(host: String, port: Int, data: ByteArray) {
        val fd = createUdpSocket(broadcast = true)
        if (fd < 0) return
        try {
            memScoped {
                val addr = alloc<sockaddr_in>()
                addr.sin_family = AF_INET.convert()
                addr.sin_port = htons(port.convert())
                addr.sin_addr.s_addr = inet_addr(host)

                data.usePinned { pinned ->
                    sendto(
                        fd,
                        pinned.addressOf(0),
                        data.size.convert(),
                        0,
                        addr.ptr.reinterpret(),
                        sizeOf<sockaddr_in>().convert()
                    )
                }
            }
        } finally {
            close(fd)
        }
    }

    actual fun startListening(onReceive: (senderHost: String, data: ByteArray) -> Unit) {
        if (!running.compareAndSet(0, 1)) return

        Worker.start(name = "udp-discovery-ios").execute(
            TransferMode.SAFE,
            { Triple(listenPort, running, onReceive) }
        ) { (port, running, callback) ->
            val fd = createUdpSocket(broadcast = true)
            if (fd < 0) return@execute

            // SO_RCVTIMEO → 1 sn timeout
            memScoped {
                val tv = alloc<timeval>()
                tv.tv_sec = 1
                tv.tv_usec = 0
                setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
            }

            // bind
            memScoped {
                val addr = alloc<sockaddr_in>()
                addr.sin_family = AF_INET.convert()
                addr.sin_port = htons(port.convert())
                addr.sin_addr.s_addr = INADDR_ANY
                bind(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert())
            }

            val buf = ByteArray(2048)
            while (running.value == 1) {
                memScoped {
                    val sender = alloc<sockaddr_in>()
                    val senderLen = alloc<socklen_tVar>()
                    senderLen.value = sizeOf<sockaddr_in>().convert()

                    buf.usePinned { pinned ->
                        val n = recvfrom(
                            fd,
                            pinned.addressOf(0),
                            buf.size.convert(),
                            0,
                            sender.ptr.reinterpret(),
                            senderLen.ptr
                        ).toInt()

                        if (n > 0) {
                            val senderIp = inet_ntoa(sender.sin_addr.readValue())?.toKString() ?: return@usePinned
                            callback(senderIp, buf.copyOf(n))
                        }
                    }
                }
            }
            close(fd)
        }
    }

    actual fun close() {
        running.value = 0
    }
}

// htons bir C makrosu olduğundan Kotlin/Native'de yok; Apple hedeflerinin hepsi little-endian.
@OptIn(ExperimentalForeignApi::class)
private fun htons(value: UShort): UShort = _OSSwapInt16(value)

// Worker.execute'un lambdası sınıfı (this) yakalayamaz; bu yüzden sınıfın dışında.
@OptIn(ExperimentalForeignApi::class)
private fun createUdpSocket(broadcast: Boolean): Int {
    val fd = socket(AF_INET, SOCK_DGRAM, 0)
    if (fd < 0) return -1
    if (broadcast) {
        memScoped {
            val flag = alloc<IntVar>()
            flag.value = 1
            setsockopt(fd, SOL_SOCKET, SO_BROADCAST, flag.ptr, sizeOf<IntVar>().convert())
        }
    }
    return fd
}
