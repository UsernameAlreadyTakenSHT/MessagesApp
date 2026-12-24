package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class ScrubTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun bytes(vararg parts: Any): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) {
            when (part) {
                is Int -> out.write(part)
                is String -> out.write(part.toByteArray(Charsets.ISO_8859_1))
                is ByteArray -> out.write(part)
                else -> error("Not bytes: $part")
            }
        }
        return out.toByteArray()
    }

    private fun file(content: ByteArray): File = folder.newFile().apply { writeBytes(content) }

    private fun File.text() = readBytes().toString(Charsets.ISO_8859_1)

    private fun segment(code: Int, body: ByteArray) = bytes(0xFF, code, (body.size + 2) shr 8, (body.size + 2) and 0xFF, body)

    @Test
    fun `a photo keeps its picture and which way up it goes, and nothing of where and when`() {
        val exif = bytes(
            "Exif", 0, 0, "II", 0x2A, 0, 8, 0, 0, 0,
            2, 0,
            0x12, 0x01, 3, 0, 1, 0, 0, 0, 6, 0, 0, 0,
            0x0F, 0x01, 2, 0, 4, 0, 0, 0, "SEC", 0,
            0, 0, 0, 0, "SECRET place",
        )
        val tables = segment(0xDB, ByteArray(20) { 7 })
        val scan = bytes(segment(0xDA, ByteArray(6) { 1 }), 1, 2, 0xFF, 0x00, 3, 0xFF, 0xD0, 4, 5)
        val photo = file(
            bytes(
                0xFF, 0xD8,
                segment(0xE0, bytes("JFIF", 0, 1, 1, 0, 0, 1, 0, 1, 0, 0)),
                segment(0xE1, exif),
                segment(0xE1, bytes("http://ns.adobe.com/xap/1.0/", 0, "SECRET xmp")),
                segment(0xFE, bytes("SECRET comment")),
                tables, scan, 0xFF, 0xD9, "SECRET trailer",
            )
        )

        assertTrue(Scrub.clean(photo))

        val cleaned = photo.readBytes()
        assertFalse("SEC" in photo.text())
        assertEquals(0xD8.toByte(), cleaned[1])
        assertArrayEquals(bytes(0xFF, 0xD9), cleaned.copyOfRange(cleaned.size - 2, cleaned.size))
        // The picture itself, to the byte.
        assertTrue(bytes(tables, scan).toString(Charsets.ISO_8859_1) in photo.text())
        // Turned as it was: orientation 6, alone in what is left of the Exif.
        assertTrue(bytes(0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 6).toString(Charsets.ISO_8859_1) in photo.text())
        assertFalse(File(photo.path + ".clean").exists())
    }

    @Test
    fun `a photo that is upright is left with no Exif at all`() {
        val photo = file(
            bytes(
                0xFF, 0xD8,
                segment(0xE1, bytes("Exif", 0, 0, "MM", 0, 0x2A, 0, 0, 0, 8, 0, 1, 0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, 1, 0, 0, 0, 0, 0, 0)),
                segment(0xDA, ByteArray(2)), 9, 9, 0xFF, 0xD9,
            )
        )
        assertTrue(Scrub.clean(photo))
        assertFalse("Exif" in photo.text())
    }

    private fun chunk(name: String, body: ByteArray) =
        bytes(body.size ushr 24, body.size ushr 16, body.size ushr 8, body.size, name, body, 1, 2, 3, 4)

    @Test
    fun `a PNG keeps what draws it and loses its text and its date`() {
        val signature = bytes(0x89, "PNG", 0x0D, 0x0A, 0x1A, 0x0A)
        val header = chunk("IHDR", ByteArray(13) { 1 })
        val picture = chunk("IDAT", ByteArray(40) { 5 })
        val end = chunk("IEND", ByteArray(0))
        val image = file(
            bytes(
                signature, header,
                chunk("tEXt", bytes("Author", 0, "SECRET")),
                chunk("eXIf", bytes("SECRET")),
                picture,
                chunk("tIME", ByteArray(7)),
                end, "SECRET after the end",
            )
        )
        assertTrue(Scrub.clean(image))
        assertArrayEquals(bytes(signature, header, picture, end), image.readBytes())
    }

    @Test
    fun `a WebP loses its Exif and its XMP, and no longer says it has any`() {
        fun piece(name: String, body: ByteArray) =
            bytes(name, body.size, body.size shr 8, 0, 0, body, if (body.size % 2 == 1) byteArrayOf(0) else byteArrayOf())
        val flags = piece("VP8X", bytes(0x0C, 0, 0, 0, 1, 0, 0, 1, 0, 0))
        val picture = piece("VP8 ", ByteArray(31) { 3 })
        val content = bytes("WEBP", flags, picture, piece("EXIF", bytes("SECRET")), piece("XMP ", bytes("SECRET!")))
        val image = file(bytes("RIFF", content.size, content.size shr 8, 0, 0, content))

        assertTrue(Scrub.clean(image))

        val kept = bytes("WEBP", piece("VP8X", bytes(0, 0, 0, 0, 1, 0, 0, 1, 0, 0)), picture)
        assertArrayEquals(bytes("RIFF", kept.size, kept.size shr 8, 0, 0, kept), image.readBytes())
    }

    @Test
    fun `an MP3 is left with its sound only`() {
        val sound = bytes(0xFF, 0xFB, 0x90, 0x00, ByteArray(300) { (it % 200).toByte() })
        val song = file(
            bytes(
                "ID3", 3, 0, 0, 0, 0, 0, 16, "TIT2SECRET title",
                sound,
                "TAG", "SECRET artist", ByteArray(112),
            )
        )
        assertTrue(Scrub.clean(song))
        assertArrayEquals(sound, song.readBytes())
    }

    @Test
    fun `a FLAC keeps what it takes to play and loses its comments`() {
        val info = ByteArray(34) { 9 }
        val sound = ByteArray(200) { 4 }
        val song = file(bytes("fLaC", 0, 0, 0, 34, info, 4, 0, 0, 12, "SECRET title", 0x86, 0, 0, 6, "SECRET", sound))
        assertTrue(Scrub.clean(song))
        assertArrayEquals(bytes("fLaC", 0x80, 0, 0, 34, info, sound), song.readBytes())
    }

    private fun archive(vararg pieces: Pair<String, String>): File {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            for ((name, content) in pieces) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray())
                zip.closeEntry()
            }
        }
        return file
    }

    private fun File.piece(name: String) = ZipFile(this).use { zip -> zip.getInputStream(zip.getEntry(name)).use { it.readBytes().decodeToString() } }

    @Test
    fun `a Word document no longer says who wrote it, and still says what it said`() {
        val document = archive(
            "[Content_Types].xml" to "<Types/>",
            "docProps/core.xml" to "<cp:coreProperties><dc:creator>SECRET name</dc:creator></cp:coreProperties>",
            "docProps/app.xml" to "<Properties><Company>SECRET firm</Company></Properties>",
            "word/document.xml" to "<w:document>What it says</w:document>",
        )
        assertTrue(Scrub.clean(document))
        assertFalse("SECRET" in document.piece("docProps/core.xml"))
        assertTrue("coreProperties" in document.piece("docProps/core.xml"))
        assertFalse("SECRET" in document.piece("docProps/app.xml"))
        assertEquals("<w:document>What it says</w:document>", document.piece("word/document.xml"))
        ZipFile(document).use { zip -> assertEquals(1, zip.entries().toList().map { it.time }.distinct().size) }
    }

    @Test
    fun `an OpenDocument file no longer says who wrote it`() {
        val document = archive(
            "mimetype" to "application/vnd.oasis.opendocument.text",
            "meta.xml" to "<office:document-meta><dc:creator>SECRET name</dc:creator></office:document-meta>",
            "content.xml" to "<office:document-content>What it says</office:document-content>",
        )
        assertTrue(Scrub.clean(document))
        assertFalse("SECRET" in document.piece("meta.xml"))
        assertEquals("application/vnd.oasis.opendocument.text", document.piece("mimetype"))
        assertEquals("<office:document-content>What it says</office:document-content>", document.piece("content.xml"))
    }

    @Test
    fun `an archive that is no document is left as it is, and so is what this does not know`() {
        val archive = archive("notes.txt" to "SECRET or not")
        val before = archive.readBytes()
        assertFalse(Scrub.clean(archive))
        assertArrayEquals(before, archive.readBytes())

        val text = file("Just words, SECRET or not".toByteArray())
        assertFalse(Scrub.clean(text))
        assertEquals("Just words, SECRET or not", text.text())
        assertFalse(Scrub.clean(file(ByteArray(0))))
    }

    @Test
    fun `a PDF no longer says who made it nor when, and nothing in it moved`() {
        val content = "%PDF-1.4\n" +
            "1 0 obj\n<< /Title (SECRET \\(title\\)) /Author <534543524554> /CreationDate (D:20261224) >>\nendobj\n" +
            "11 0 obj\n<< /Type /Page /Note (Stays) >>\nendobj\n" +
            "3 0 obj\n<< /Type /Metadata >>\nstream\n<?xpacket begin=\"\" id=\"W5M0\"?><x:xmpmeta>SECRET creator</x:xmpmeta><?xpacket end=\"w\"?>\nendstream\nendobj\n" +
            "trailer\n<< /Info 1 0 R /Root 2 0 R >>\n%%EOF\n"
        val pdf = file(content.toByteArray(Charsets.ISO_8859_1))

        assertTrue(Scrub.clean(pdf))

        val cleaned = pdf.text()
        assertEquals(content.length, cleaned.length)
        assertFalse("SECRET" in cleaned)
        assertFalse("534543524554" in cleaned)
        assertFalse("20261224" in cleaned)
        assertTrue("/Title (" in cleaned && "/Author <000000000000>" in cleaned)
        assertTrue("11 0 obj\n<< /Type /Page /Note (Stays) >>\nendobj\n" in cleaned)
        assertTrue("<?xpacket end=\"w\"?>" in cleaned && cleaned.endsWith("trailer\n<< /Info 1 0 R /Root 2 0 R >>\n%%EOF\n"))
    }

    @Test
    fun `a name that says nothing keeps a plain ending, in small letters, and no other`() {
        val uuid = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
        assertTrue(Scrub.anonymousName("Holidays in Rome.JPG").matches(Regex("$uuid\\.jpg")))
        assertTrue(Scrub.anonymousName("archive.tar.gz").matches(Regex("$uuid\\.gz")))
        assertTrue(Scrub.anonymousName("no ending").matches(Regex(uuid)))
        assertTrue(Scrub.anonymousName("odd.my name!").matches(Regex(uuid)))
        assertTrue(Scrub.anonymousName("").matches(Regex(uuid)))
        assertFalse(Scrub.anonymousName("a.pdf") == Scrub.anonymousName("a.pdf"))
    }
}
