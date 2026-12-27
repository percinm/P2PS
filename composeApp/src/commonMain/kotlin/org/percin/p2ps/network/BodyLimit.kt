package org.percin.p2ps.network

import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray

/**
 * Gövdeyi en fazla [max] bayta kadar belleğe alır; daha uzunsa null döner. Content-Length
 * başlığına güvenmez, bu yüzden parçalı (chunked) gövdelerde de geçerlidir.
 */
suspend fun ByteReadChannel.readAtMost(max: Long): ByteArray? {
    val bytes = readBuffer(max + 1).readByteArray()
    return if (bytes.size > max) null else bytes
}
