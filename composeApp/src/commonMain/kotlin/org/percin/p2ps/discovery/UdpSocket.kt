package org.percin.p2ps.discovery

expect class UdpSocket(listenPort: Int) {
    fun send(host: String, port: Int, data: ByteArray)
    fun startListening(onReceive: (senderHost: String, data: ByteArray) -> Unit)
    fun close()
}
