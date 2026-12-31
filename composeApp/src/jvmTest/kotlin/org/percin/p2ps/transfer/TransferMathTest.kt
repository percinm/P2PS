package org.percin.p2ps.transfer

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class TransferMathTest {

    @Test
    fun chunkCountAndLength() {
        assertEquals(0, chunkCountFor(0, TEST_CHUNK))
        assertEquals(1, chunkCountFor(1, TEST_CHUNK))
        assertEquals(1, chunkCountFor(TEST_CHUNK, TEST_CHUNK))
        assertEquals(2, chunkCountFor(TEST_CHUNK + 1, TEST_CHUNK))
        assertEquals(3, chunkCountFor(40_000, TEST_CHUNK))
        assertEquals(16384, chunkLengthFor(0, 40_000, TEST_CHUNK))
        assertEquals(7232, chunkLengthFor(2, 40_000, TEST_CHUNK))
    }

    @Test
    fun sanitizerRejectsTraversalAndAbsolutePaths() {
        assertNull(PathSanitizer.safeRelativePath("../x", null))
        assertNull(PathSanitizer.safeRelativePath("x", "a/../../b"))
        assertNull(PathSanitizer.safeRelativePath("x", "/etc/passwd"))
        assertNull(PathSanitizer.safeRelativePath("..", null))
        assertNull(PathSanitizer.safeRelativePath("...", null))
        assertNull(PathSanitizer.safeRelativePath("   ", null))
        assertNull(PathSanitizer.safeRelativePath("x", "..\\..\\windows\\system32"))
    }

    @Test
    fun sanitizerCleansNamesAndKeepsSubfolders() {
        assertEquals("a_b.txt", PathSanitizer.safeRelativePath("a:b.txt", null))
        assertEquals("klasor/alt/dosya.png", PathSanitizer.safeRelativePath("dosya.png", "klasor\\alt\\dosya.png"))
        assertEquals("C_/Windows/x", PathSanitizer.safeRelativePath("x", "C:/Windows/x"))
        assertNotNull(PathSanitizer.safeRelativePath("foto (1).jpg", null))
    }

    @Test
    fun sanitizerRenamesOwnHelperFiles() {
        assertEquals("a.pdf.p2p.meta_", PathSanitizer.safeRelativePath("a.pdf.p2p.meta", null))
        assertEquals("x/a.P2P.Meta_", PathSanitizer.safeRelativePath("a", "x/a.P2P.Meta. "))
        assertEquals("a.p2ppart_/b", PathSanitizer.safeRelativePath("b", "a.p2ppart/b"))
        assertEquals("a.meta", PathSanitizer.safeRelativePath("a.meta", null))
    }

    @Test
    fun sanitizerDefusesDeviceNamesSystemFilesAndInvisibleCharacters() {
        for (n in listOf("NUL", "con", "nul.txt", "COM1", "lpt¹.log", "CONOUT$", "aux .txt", "desktop.ini", "Autorun.inf"))
            assertEquals("_$n", PathSanitizer.safeRelativePath(n, null))
        assertEquals("klasor/_nul/a", PathSanitizer.safeRelativePath("a", "klasor/nul/a"))
        assertEquals("_nul.p2p.meta_", PathSanitizer.safeRelativePath("nul.p2p.meta", null))   // iki kural birlikte
        for (n in listOf("console.txt", "nuls", "com10.txt", "aux-kablo.jpg", "desktop.ini.txt", "a.nul"))
            assertEquals(n, PathSanitizer.safeRelativePath(n, null))
        for (c in listOf('\u00AD', '\u2060', '\u206A', '\u180E', '\u3164', '\u202E'))
            assertEquals("a_b", PathSanitizer.safeRelativePath("a${c}b", null))
    }

    @Test
    fun metadataValidation() {
        val ok = testMetadata(testContent())
        assertNull(validateMetadata(ok))
        assertNotNull(validateMetadata(ok.copy(chunkSize = 10)))
        assertNotNull(validateMetadata(ok.copy(totalChunks = 99)))
        assertNotNull(validateMetadata(ok.copy(totalSize = -1)))
        assertNotNull(validateMetadata(ok.copy(id = "../../x")))
        assertNotNull(validateMetadata(ok.copy(id = "")))
    }

    @Test
    fun pairingTokenDependsOnAllInputs() {
        val t = pairingAuthToken("1234", "dev1", "file1")
        assertEquals(t, pairingAuthToken("1234", "dev1", "file1"))
        assertNotEquals(t, pairingAuthToken("1235", "dev1", "file1"))
        assertNotEquals(t, pairingAuthToken("1234", "dev2", "file1"))
        assertNotEquals(t, pairingAuthToken("1234", "dev1", "file2"))
    }

    @Test
    fun savedPathIsTheNameShownToTheUser() {
        val meta = testMetadata(testContent(), name = "foto.jpg")
        fun req(rel: String?) = org.percin.p2ps.model.TransferStartRequest("r", meta, relativePath = rel)
        assertEquals("foto.jpg", req(null).savedPath())
        assertEquals("kurulum.exe", req("kurulum.exe").savedPath())
        assertEquals("foto_gpj.exe", req("foto\u202Egpj.exe").savedPath())   // yazı yönü hilesi
    }
}
