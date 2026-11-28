package app.margent.core.media

import app.margent.core.export.ExportOptions
import app.margent.core.export.Exporter
import app.margent.core.export.Importer
import app.margent.core.model.BlockKind
import app.margent.core.parse.MarkdownParser
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MediaTest {
    private fun zip(vararg entries: Pair<String, String>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in entries) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray())
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun tempDir(): File = Files.createTempDirectory("margent").toFile().also { it.deleteOnExit() }

    @Test
    fun imageReferences() {
        assertEquals(ImageRef.Local("figures/a b.svg"), ImageRef.parse("./figures/a%20b.svg?v=2#top"))
        assertEquals(ImageRef.Local("b.png"), ImageRef.parse("figures/../b.png"))
        assertEquals(ImageRef.Unusable, ImageRef.parse("../outside.png"))
        assertEquals(ImageRef.Unusable, ImageRef.parse("/etc/passwd"))
        assertEquals(ImageRef.Unusable, ImageRef.parse("file:///sdcard/x.png"))
        assertIs<ImageRef.Remote>(ImageRef.parse("https://example.org/x.png"))
        val svg = assertIs<ImageRef.Embedded>(ImageRef.parse("<svg xmlns='http://www.w3.org/2000/svg'/>"))
        assertEquals("image/svg+xml", svg.mime)
        val b64 = assertIs<ImageRef.Embedded>(ImageRef.parse("data:image/svg+xml;base64,PHN2Zy8+"))
        assertEquals("<svg/>", String(b64.bytes))
        val pct = assertIs<ImageRef.Embedded>(ImageRef.parse("data:image/svg+xml,%3Csvg%2F%3E"))
        assertEquals("<svg/>", String(pct.bytes))
    }

    @Test
    fun theMainDocumentOfAZip() {
        assertEquals("doc.md", DocumentBundle.mainDocument(listOf("images/a.svg", "doc.md")))
        assertEquals("README.md", DocumentBundle.mainDocument(listOf("a.md", "README.md", "sub/b.md")))
        assertEquals("x/doc.md", DocumentBundle.mainDocument(listOf("__MACOSX/._doc.md", "x/doc.md")))
        assertNull(DocumentBundle.mainDocument(listOf("a.svg")))
    }

    @Test
    fun unpackSkipsPathsLeavingTheFolderAndPackRoundTrips() {
        val dir = tempDir()
        val main = DocumentBundle.unpack(
            ByteArrayInputStream(zip("doc.md" to "# T\n\n![](img/a.svg)\n", "img/a.svg" to "<svg/>", "../evil.txt" to "x")),
            dir,
        )
        assertEquals("doc.md", main)
        assertTrue(File(dir, "img/a.svg").isFile)
        assertTrue(!File(dir.parentFile, "evil.txt").exists())
        assertEquals(File(dir, "img/a.svg").canonicalFile, DocumentBundle.resolve(dir, main, "img/a.svg"))
        assertNull(DocumentBundle.resolve(dir, main, "../evil.txt"))
        assertNull(DocumentBundle.resolve(dir, main, "img/missing.svg"))

        val out = ByteArrayOutputStream()
        DocumentBundle.pack(dir, out, mapOf("doc.md" to "edited".toByteArray()))
        val again = tempDir()
        assertEquals("doc.md", DocumentBundle.unpack(ByteArrayInputStream(out.toByteArray()), again))
        assertEquals("edited", File(again, "doc.md").readText())
        assertEquals("<svg/>", File(again, "img/a.svg").readText())
    }

    @Test
    fun aZipWithoutMarkdownFails() {
        assertFailsWith<java.io.IOException> { DocumentBundle.unpack(ByteArrayInputStream(zip("a.svg" to "<svg/>")), tempDir()) }
        assertTrue(DocumentBundle.isZip(zip("a" to "b")))
        assertTrue(!DocumentBundle.isZip("# Title".toByteArray()))
    }

    @Test
    fun theParserCollectsImageSources() {
        val src = """
            # T

            ![Figure 1](images/f1.svg)

            Inline ![i](icon.png) here, and a ![ref][r].

            <svg viewBox="0 0 10 10"><title>Inline figure</title><rect width="5" height="5"/></svg>

            <img src="photo.jpg" alt="A photo">

            [r]: <images/ref.svg>
        """.trimIndent() + "\n"
        val parsed = MarkdownParser.parse(src)
        assertEquals(listOf("images/f1.svg", "icon.png", "images/ref.svg", "photo.jpg"), parsed.images)
        val images = parsed.blocks.filter { it.kind == BlockKind.IMAGE }
        assertEquals(listOf("Figure 1", "Inline figure", "A photo"), images.map { it.context.alt })
        assertEquals("images/f1.svg", images[0].context.src)
        assertTrue(images[1].context.src!!.startsWith("<svg"))
        assertEquals("photo.jpg", images[2].context.src)
    }

    @Test
    fun exportCarriesImagesAndImportReturnsThem() {
        val src = "# T\n\n![](images/f.svg)\n"
        val collection = Exporter.collection(src, "doc.md", "en", "1.0", emptyList(), emptyList(), ExportOptions(), 0)
        val out = ByteArrayOutputStream()
        val images = mapOf("images/f.svg" to "<svg/>".toByteArray(), "../escape.svg" to "x".toByteArray())
        Exporter.writeZip(out, collection, src, emptyList(), ExportOptions(), images) { null }
        val bundle = Importer.read(ByteArrayInputStream(out.toByteArray()))
        assertEquals(src, bundle.snapshot)
        assertEquals(setOf("images/f.svg"), bundle.files.keys)

        val without = ByteArrayOutputStream()
        Exporter.writeZip(without, collection, src, emptyList(), ExportOptions(includeImages = false), images) { null }
        assertTrue(Importer.read(ByteArrayInputStream(without.toByteArray())).files.isEmpty())
    }
}
