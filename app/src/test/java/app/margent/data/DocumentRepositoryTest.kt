package app.margent.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DocumentRepositoryTest {
    @Test
    fun acceptsTextTypesAndOctetStreamOnlyWithATextExtension() {
        assertTrue(DocumentRepository.acceptable("notes", "text/markdown"))
        assertTrue(DocumentRepository.acceptable("notes", "text/plain"))
        assertTrue(DocumentRepository.acceptable("plan.md", "application/octet-stream"))
        assertTrue(DocumentRepository.acceptable("Plan.MARKDOWN", "application/octet-stream"))
        assertFalse(DocumentRepository.acceptable("photo.jpg", "application/octet-stream"))
        assertFalse(DocumentRepository.acceptable("archive.zip", "application/zip"))
    }

    @Test
    fun sharedTextIsNamedAfterItsFirstHeading() {
        assertEquals("Rollout plan.md", DocumentRepository.nameFor("Intro\n\n# Rollout plan\n\nText"))
        assertTrue(DocumentRepository.nameFor("no heading here").startsWith("Shared text "))
        assertEquals("a_b.md", DocumentRepository.nameFor("# a/b"))
    }

    @Test
    fun decodeDropsTheByteOrderMark() {
        assertEquals("# x", DocumentRepository.decode(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "# x".toByteArray()))
    }

    @Test
    fun sha256IsHex() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", DocumentRepository.sha256(ByteArray(0)))
    }
}
