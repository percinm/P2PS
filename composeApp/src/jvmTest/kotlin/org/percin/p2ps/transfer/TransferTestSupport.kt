package org.percin.p2ps.transfer

import okio.ByteString.Companion.toByteString
import okio.Path
import okio.Path.Companion.toPath
import org.percin.p2ps.model.FileMetadata
import kotlin.io.path.createTempDirectory

internal const val TEST_CHUNK = 16L * 1024

/** 3 parçalık (16 KB + 16 KB + kısa son parça) sahte dosya. */
internal fun testContent(size: Int = 40_000): ByteArray = ByteArray(size) { (it * 31 + 7).toByte() }

internal fun testMetadata(content: ByteArray, id: String = "abc123def456", name: String = "dosya.bin") = FileMetadata(
    id = id,
    name = name,
    totalSize = content.size.toLong(),
    chunkSize = TEST_CHUNK,
    totalChunks = chunkCountFor(content.size.toLong(), TEST_CHUNK),
    mimeType = "application/octet-stream"
)

internal fun chunkOf(content: ByteArray, index: Int): ByteArray {
    val off = (index * TEST_CHUNK).toInt()
    return content.copyOfRange(off, off + chunkLengthFor(index, content.size.toLong(), TEST_CHUNK))
}

internal fun sha(data: ByteArray): String = data.toByteString().sha256().hex()

internal fun newTempDir(): Path = createTempDirectory("p2ps-test").toFile().absolutePath.toPath()
