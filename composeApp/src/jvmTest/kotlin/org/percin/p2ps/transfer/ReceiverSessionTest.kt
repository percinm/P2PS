package org.percin.p2ps.transfer

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import okio.FileSystem
import java.io.RandomAccessFile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ReceiverSessionTest {
    private val fs = FileSystem.SYSTEM

    private fun session(dir: okio.Path, content: ByteArray, id: String = "abc123def456") =
        ReceiverSession("s", testMetadata(content, id), dir / "dosya.bin", fs)

    @Test
    fun resumesAfterRestartAndProducesIdenticalFile() = runBlocking {
        val dir = newTempDir()
        val content = testContent()

        // 1. deneme: sırayla bozuk (0, 2) parça gelir, sonra "uygulama kapanır"
        val s1 = session(dir, content)
        s1.open()
        assertFalse(s1.write(0, chunkOf(content, 0), sha(chunkOf(content, 0))).complete)
        assertFalse(s1.write(2, chunkOf(content, 2), sha(chunkOf(content, 2))).complete)
        s1.close()

        // 2. deneme: aynı dosya, yeni oturum — yalnızca 1. parça eksik olmalı
        val s2 = session(dir, content)
        s2.open()
        assertEquals(listOf(0, 2), s2.snapshot())
        assertEquals(16384L + 7232L, s2.receivedBytes)
        val last = s2.write(1, chunkOf(content, 1), sha(chunkOf(content, 1)))
        assertTrue(last.complete)
        assertFalse(fs.exists(dir / "dosya.bin"))   // bitmeden gerçek adını almaz
        s2.finish()

        assertContentEquals(content, fs.read(dir / "dosya.bin") { readByteArray() })
        assertFalse(fs.exists(dir / "dosya.bin.p2p.meta"))
    }

    @Test
    fun rejectsCorruptWrongSizedAndOutOfRangeChunks() = runBlocking {
        val dir = newTempDir()
        val content = testContent()
        val s = session(dir, content)
        s.open()
        val c0 = chunkOf(content, 0)

        assertFailsWith<ChunkRejectedException> { s.write(0, c0, sha(c0.reversedArray())) }   // hash tutmuyor
        assertFailsWith<ChunkRejectedException> { s.write(0, c0, null) }                       // hash yok
        assertFailsWith<ChunkRejectedException> { s.write(0, c0.copyOf(10), sha(c0.copyOf(10))) } // boyut yanlış
        assertFailsWith<ChunkRejectedException> { s.write(7, c0, sha(c0)) }                    // aralık dışı
        assertEquals(emptyList(), s.snapshot())
        s.close()
    }

    @Test
    fun resumeDropsChunksWhoseDataIsMissingOrCorrupted() = runBlocking {
        val dir = newTempDir()
        val content = testContent()

        val s1 = session(dir, content)
        s1.open()
        for (i in 0..1) s1.write(i, chunkOf(content, i), sha(chunkOf(content, i)))
        s1.close()

        // Diskteki 1. parçayı bozalım (çökme sonrası yazılmamış/bozuk veri benzetimi)
        RandomAccessFile((dir / "dosya.bin.p2ppart").toFile(), "rw").use {
            it.seek(TEST_CHUNK + 5); it.write(byteArrayOf(1, 2, 3, 4))
        }
        val s2 = session(dir, content)
        s2.open()
        assertEquals(listOf(0), s2.snapshot())   // 1. parça listeden düştü, 0 kaldı
        s2.close()
    }

    @Test
    fun resumeDropsEverythingIfFileWasDeleted() = runBlocking {
        val dir = newTempDir()
        val content = testContent()
        val s1 = session(dir, content)
        s1.open()
        s1.write(0, chunkOf(content, 0), sha(chunkOf(content, 0)))
        s1.close()
        fs.delete(dir / "dosya.bin.p2ppart")

        val s2 = session(dir, content)
        s2.open()
        assertEquals(emptyList(), s2.snapshot())
        s2.close()
    }

    /** Dosya kısalmışsa yalnızca dışarıda kalan parçalar düşer ve aktarım doğru tamamlanır. */
    @Test
    fun resumeDropsOnlyChunksBeyondTruncatedEnd() = runBlocking {
        val dir = newTempDir()
        val content = testContent(5 * 1024 * 1024)       // 320 parça
        val s1 = session(dir, content)
        s1.open()
        for (i in (0 until 300).reversed()) s1.write(i, chunkOf(content, i), sha(chunkOf(content, i)))
        s1.close()
        RandomAccessFile((dir / "dosya.bin.p2ppart").toFile(), "rw").use { it.setLength(100 * TEST_CHUNK + 1) }

        val s2 = session(dir, content)
        s2.open()
        assertEquals((0 until 100).toList(), s2.snapshot())
        assertEquals(100 * TEST_CHUNK, s2.receivedBytes)
        for (i in 100 until 320) s2.write(i, chunkOf(content, i), sha(chunkOf(content, i)))
        s2.finish()
        assertContentEquals(content, fs.read(dir / "dosya.bin") { readByteArray() })
    }

    @Test
    fun rememberedIdsAreBounded() {
        var ids = emptySet<String>()
        for (i in 1..5) ids = ids.plusRecent("$i", 3)
        assertEquals(listOf("3", "4", "5"), ids.toList())
    }

    @Test
    fun metaOfDifferentFileIsIgnored() = runBlocking {
        val dir = newTempDir()
        val content = testContent()
        val s1 = session(dir, content, id = "aaaa1111")
        s1.open()
        s1.write(0, chunkOf(content, 0), sha(chunkOf(content, 0)))
        s1.close()

        val s2 = session(dir, content, id = "bbbb2222")   // farklı parmak izi
        s2.open()
        assertEquals(emptyList(), s2.snapshot())
        s2.close()
    }

    /** Kayıtsız kapanan küçük dosya artık bırakmaz; başka dosyadan kalan kayıt da yeni veriyle eşleşmez. */
    @Test
    fun smallFileLeavesNoStrayFiles() = runBlocking {
        val dir = newTempDir()
        val content = testContent()
        val old = session(dir, content, id = "aaaa1111")
        old.open()
        old.write(0, chunkOf(content, 0), sha(chunkOf(content, 0)))
        old.close()
        assertTrue(fs.exists(dir / "dosya.bin.p2p.meta"))

        val s = session(dir, content, id = "bbbb2222")
        s.open()
        assertFalse(fs.exists(dir / "dosya.bin.p2p.meta"))
        s.close()
        assertEquals(emptyList(), fs.list(dir))
    }

    @Test
    fun metaIsWrittenInBatchesAndParallelWritesAreIntact() = runBlocking {
        val dir = newTempDir()
        val content = testContent(17 * 1024 * 1024)      // 1088 parça; toplu yazma sınırı 16 MB = 1024 parça
        fun recorded() = fs.read(dir / "dosya.bin.p2p.meta") { readUtf8() }.trim().lines().size - 4
        val s = session(dir, content)
        s.open()
        for (i in 0 until 1023) s.write(i, chunkOf(content, i), sha(chunkOf(content, i)))
        assertEquals(0, recorded())
        s.write(1023, chunkOf(content, 1023), sha(chunkOf(content, 1023)))
        assertEquals(1024, recorded())

        val done = (1024 until 1088).map { i ->
            async(Dispatchers.Default) { s.write(i, chunkOf(content, i), sha(chunkOf(content, i))).complete }
        }.awaitAll()
        assertEquals(1, done.count { it })
        s.finish()
        assertContentEquals(content, fs.read(dir / "dosya.bin") { readByteArray() })
    }
}
