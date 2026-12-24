package io.github.usernamealreadytakensht.messagesapp

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Takes out of a file what it says about who made it, with what, when and where, for the sorts
 * of files it knows: pictures (JPEG, PNG, WebP), films and sound in an MP4 or QuickTime file,
 * MP3 and FLAC, documents of Word, Excel, PowerPoint and OpenDocument, and PDF.
 *
 * It is a best effort, not a promise. What a document says in its own pages stays, as do the
 * names on its comments and tracked changes; a PDF only gives up what it does not keep
 * compressed. A file of a sort it does not know is left as it is.
 */
object Scrub {
    /** A name that says nothing: random, with the ending of [name] when it is a plain one. */
    fun anonymousName(name: String): String {
        val ending = name.substringAfterLast('.', "").lowercase()
            .takeIf { it.length in 1..8 && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }
        return UUID.randomUUID().toString() + (ending?.let { ".$it" } ?: "")
    }

    /** Cleans [file] in place. False if it is of no sort this knows, or could not be gone through: it is then as it was. */
    fun clean(file: File): Boolean = try {
        when (sort(file)) {
            Sort.JPEG -> rewrite(file, ::jpeg)
            Sort.PNG -> rewrite(file, ::png)
            Sort.WEBP -> rewrite(file, ::webp)
            Sort.FILM -> Film.clean(file)
            Sort.ZIP -> rewrite(file, ::zip)
            Sort.PDF -> pdf(file)
            // A FLAC file may hide behind the tags of an MP3.
            Sort.MP3 -> rewrite(file, ::mp3) && (sort(file) != Sort.FLAC || rewrite(file, ::flac))
            Sort.FLAC -> rewrite(file, ::flac)
            null -> false
        }
    } catch (_: IOException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    private enum class Sort { JPEG, PNG, WEBP, FILM, ZIP, PDF, MP3, FLAC }

    /** Pictures kept in the boxes of a film file: what [Film] empties is what holds them together. */
    private val STILL_BRANDS = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1", "avif", "avis")

    private fun sort(file: File): Sort? {
        val head = ByteArray(16)
        val read = file.inputStream().use { it.read(head) }
        if (read < 12) return null
        fun text(from: Int, length: Int) = String(head, from, length, Charsets.ISO_8859_1)
        val first = head[0].toInt() and 0xFF
        val second = head[1].toInt() and 0xFF
        return when {
            first == 0xFF && second == 0xD8 -> Sort.JPEG
            text(1, 3) == "PNG" && first == 0x89 -> Sort.PNG
            text(0, 4) == "RIFF" && text(8, 4) == "WEBP" -> Sort.WEBP
            text(4, 4) == "ftyp" -> if (text(8, 4) in STILL_BRANDS) null else Sort.FILM
            text(0, 4) == "PK\u0003\u0004" -> Sort.ZIP
            text(0, 5) == "%PDF-" -> Sort.PDF
            text(0, 4) == "fLaC" -> Sort.FLAC
            text(0, 3) == "ID3" || (first == 0xFF && second and 0xE0 == 0xE0) -> Sort.MP3
            else -> null
        }
    }

    /**
     * Has [how] write a clean copy of [file], which takes its place if all went well. If not,
     * the file is as it was.
     */
    private fun rewrite(file: File, how: (File, OutputStream) -> Boolean): Boolean {
        val copy = File(file.path + ".clean")
        try {
            val done = BufferedOutputStream(copy.outputStream()).use { how(file, it) }
            if (!done) return false
            if (!file.delete() || !copy.renameTo(file)) throw IOException("The clean copy cannot take its place")
            return true
        } finally {
            copy.delete()
        }
    }

    private fun InputStream.copyTo(out: OutputStream, count: Long) {
        val buffer = ByteArray(64 * 1024)
        var left = count
        while (left > 0) {
            val read = read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
            if (read < 0) throw EOFException()
            out.write(buffer, 0, read)
            left -= read
        }
    }

    private fun InputStream.pass(count: Long) {
        var left = count
        while (left > 0) {
            val skipped = skip(left)
            if (skipped > 0) left -= skipped else if (read() < 0) throw EOFException() else left--
        }
    }

    private fun ByteArray.startsWith(text: String) =
        size >= text.length && text.indices.all { this[it] == text[it].code.toByte() }

    // ---- JPEG

    /**
     * Keeps what draws the picture and drops the rest: where and when it was taken and with
     * what (Exif), what an editor wrote (XMP, IPTC), comments, and whatever follows the
     * picture in the file. Which way up it goes is all that is kept of the Exif.
     */
    private fun jpeg(file: File, out: OutputStream): Boolean {
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            if (input.readUnsignedShort() != 0xFFD8) return false
            out.write(0xFF)
            out.write(0xD8)
            fun segment(code: Int, body: ByteArray) {
                out.write(0xFF)
                out.write(code)
                out.write((body.size + 2) shr 8)
                out.write((body.size + 2) and 0xFF)
                out.write(body)
            }
            fun kept(code: Int, body: ByteArray) = when {
                code == 0xE0 || code == 0xEE -> true
                code == 0xE2 -> body.startsWith("ICC_PROFILE\u0000")
                code in 0xE1..0xEF || code == 0xFE -> false
                else -> true
            }
            // Up to where the picture itself starts.
            while (true) {
                if (input.readUnsignedByte() != 0xFF) return false
                var code = input.readUnsignedByte()
                while (code == 0xFF) code = input.readUnsignedByte()
                if (code == 0xD9) {
                    out.write(0xFF)
                    out.write(0xD9)
                    return true
                }
                if (code in 0xD0..0xD7 || code == 0x01) {
                    out.write(0xFF)
                    out.write(code)
                    continue
                }
                val length = input.readUnsignedShort()
                if (length < 2) return false
                val body = ByteArray(length - 2).also(input::readFully)
                if (code == 0xE1 && body.startsWith("Exif\u0000\u0000")) {
                    orientation(body)?.takeIf { it in 2..8 }?.let { segment(0xE1, onlyOrientation(it)) }
                } else if (kept(code, body)) {
                    segment(code, body)
                }
                if (code == 0xDA) break
            }
            // The picture, in one pass or several, up to where it ends.
            while (true) {
                val byte = input.read()
                if (byte < 0) return false
                if (byte != 0xFF) {
                    out.write(byte)
                    continue
                }
                var code = input.read()
                while (code == 0xFF) code = input.read()
                when {
                    code < 0 -> return false
                    code == 0x00 || code in 0xD0..0xD7 -> {
                        out.write(0xFF)
                        out.write(code)
                    }
                    code == 0xD9 -> {
                        out.write(0xFF)
                        out.write(0xD9)
                        return true
                    }
                    else -> {
                        val length = input.readUnsignedShort()
                        if (length < 2) return false
                        val body = ByteArray(length - 2).also(input::readFully)
                        if (kept(code, body)) segment(code, body)
                    }
                }
            }
        }
    }

    /** Which way up the Exif in [body] says the picture goes, 1 to 8, if it says. */
    private fun orientation(body: ByteArray): Int? {
        val base = 6
        if (body.size < base + 8) return null
        val little = when (String(body, base, 2, Charsets.ISO_8859_1)) {
            "II" -> true
            "MM" -> false
            else -> return null
        }
        fun short(at: Int): Int? {
            if (at < 0 || at + 2 > body.size) return null
            val a = body[at].toInt() and 0xFF
            val b = body[at + 1].toInt() and 0xFF
            return if (little) a or (b shl 8) else (a shl 8) or b
        }
        fun long(at: Int): Int? {
            val a = short(at) ?: return null
            val b = short(at + 2) ?: return null
            return if (little) a or (b shl 16) else (a shl 16) or b
        }
        val directory = base + (long(base + 4) ?: return null)
        val entries = short(directory) ?: return null
        for (entry in 0 until entries.coerceAtMost(512)) {
            val at = directory + 2 + entry * 12
            if (short(at) == 0x0112) return short(at + 8)
        }
        return null
    }

    /** An Exif that says which way up the picture goes, and nothing else. */
    private fun onlyOrientation(orientation: Int): ByteArray = "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(
        'M'.code.toByte(), 'M'.code.toByte(), 0, 42, 0, 0, 0, 8,
        0, 1,
        0x01, 0x12, 0, 3, 0, 0, 0, 1, 0, orientation.toByte(), 0, 0,
        0, 0, 0, 0,
    )

    // ---- PNG

    /** The pieces of a PNG that draw it: every other one is dropped, text and dates among them. */
    private val PNG_KEPT = setOf(
        "IHDR", "PLTE", "IDAT", "IEND", "tRNS", "gAMA", "cHRM", "sRGB", "iCCP", "sBIT", "bKGD", "pHYs", "sPLT", "hIST",
        "acTL", "fcTL", "fdAT", "cICP", "mDCV", "cLLI",
    )

    private fun png(file: File, out: OutputStream): Boolean {
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            val signature = ByteArray(8).also(input::readFully)
            out.write(signature)
            while (true) {
                val length = input.readInt()
                if (length < 0) return false
                val type = ByteArray(4).also(input::readFully)
                val name = String(type, Charsets.ISO_8859_1)
                // What it holds, then the sum that checks it.
                if (name in PNG_KEPT) {
                    out.write(length ushr 24)
                    out.write(length ushr 16)
                    out.write(length ushr 8)
                    out.write(length)
                    out.write(type)
                    input.copyTo(out, length.toLong() + 4)
                } else {
                    input.pass(length.toLong() + 4)
                }
                if (name == "IEND") return true
            }
        }
    }

    // ---- WebP

    private fun webp(file: File, out: OutputStream): Boolean {
        RandomAccessFile(file, "r").use { source ->
            val size = source.length()
            class Piece(val name: String, val at: Long, val length: Long)
            val pieces = ArrayList<Piece>()
            var at = 12L
            val header = ByteArray(8)
            while (at + 8 <= size) {
                source.seek(at)
                source.readFully(header)
                val length = (header[4].toLong() and 0xFF) or ((header[5].toLong() and 0xFF) shl 8) or
                    ((header[6].toLong() and 0xFF) shl 16) or ((header[7].toLong() and 0xFF) shl 24)
                if (at + 8 + length > size) return false
                pieces += Piece(String(header, 0, 4, Charsets.ISO_8859_1), at, length)
                at += 8 + length + (length and 1)
            }
            val kept = pieces.filterNot { it.name == "EXIF" || it.name == "XMP " }
            if (kept.isEmpty()) return false
            fun little(value: Long) = byteArrayOf(value.toByte(), (value shr 8).toByte(), (value shr 16).toByte(), (value shr 24).toByte())
            out.write("RIFF".toByteArray(Charsets.ISO_8859_1))
            out.write(little(4 + kept.sumOf { 8 + it.length + (it.length and 1) }))
            out.write("WEBP".toByteArray(Charsets.ISO_8859_1))
            for (piece in kept) {
                val body = ByteArray(piece.length.toInt())
                source.seek(piece.at + 8)
                source.readFully(body)
                // What says that an Exif and an XMP follow no longer holds.
                if (piece.name == "VP8X" && body.isNotEmpty()) body[0] = (body[0].toInt() and 0x0C.inv()).toByte()
                out.write(piece.name.toByteArray(Charsets.ISO_8859_1))
                out.write(little(piece.length))
                out.write(body)
                if (piece.length and 1 == 1L) out.write(0)
            }
            return true
        }
    }

    // ---- MP3 and FLAC

    /** Drops the tags before and after the sound: titles, names, pictures, comments. */
    private fun mp3(file: File, out: OutputStream): Boolean {
        RandomAccessFile(file, "r").use { source ->
            val size = source.length()
            fun text(at: Long, length: Int): String {
                if (at < 0 || at + length > size) return ""
                val bytes = ByteArray(length)
                source.seek(at)
                source.readFully(bytes)
                return String(bytes, Charsets.ISO_8859_1)
            }
            var start = 0L
            while (text(start, 3) == "ID3") {
                val head = ByteArray(10)
                source.seek(start)
                source.readFully(head)
                val length = ((head[6].toInt() and 0x7F) shl 21) or ((head[7].toInt() and 0x7F) shl 14) or
                    ((head[8].toInt() and 0x7F) shl 7) or (head[9].toInt() and 0x7F)
                start += 10 + length + if (head[5].toInt() and 0x10 != 0) 10 else 0
            }
            var end = size
            if (text(end - 128, 3) == "TAG") end -= 128
            if (text(end - 227, 4) == "TAG+") end -= 227
            if (text(end - 32, 8) == "APETAGEX") {
                val foot = ByteArray(32)
                source.seek(end - 32)
                source.readFully(foot)
                fun little(at: Int) = (foot[at].toLong() and 0xFF) or ((foot[at + 1].toLong() and 0xFF) shl 8) or
                    ((foot[at + 2].toLong() and 0xFF) shl 16) or ((foot[at + 3].toLong() and 0xFF) shl 24)
                val whole = little(12) + if (little(20) and 0x80000000L != 0L) 32 else 0
                if (whole in 32..(end - start)) end -= whole
            }
            if (start >= end) return false
            source.seek(start)
            val buffer = ByteArray(64 * 1024)
            var left = end - start
            while (left > 0) {
                val read = source.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                if (read < 0) return false
                out.write(buffer, 0, read)
                left -= read
            }
            return true
        }
    }

    /** Keeps what a FLAC file needs to play, and drops its comments, its pictures and the rest. */
    private fun flac(file: File, out: OutputStream): Boolean {
        DataInputStream(BufferedInputStream(file.inputStream())).use { input ->
            val mark = ByteArray(4).also(input::readFully)
            if (!mark.startsWith("fLaC")) return false
            val kept = ArrayList<Pair<Int, ByteArray>>()
            while (true) {
                val head = input.readUnsignedByte()
                val length = (input.readUnsignedByte() shl 16) or (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
                val type = head and 0x7F
                // What the sound is made of, and where to jump in it.
                if (type == 0 || type == 3) kept += type to ByteArray(length).also(input::readFully) else input.pass(length.toLong())
                if (head and 0x80 != 0) break
            }
            if (kept.none { it.first == 0 }) return false
            out.write(mark)
            for ((index, block) in kept.withIndex()) {
                val (type, body) = block
                out.write(if (index == kept.lastIndex) type or 0x80 else type)
                out.write(body.size shr 16)
                out.write(body.size shr 8)
                out.write(body.size)
                out.write(body)
            }
            input.copyTo(out)
            return true
        }
    }

    // ---- Word, Excel, PowerPoint, OpenDocument

    private const val OFFICE_CORE = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
        "<cp:coreProperties xmlns:cp=\"http://schemas.openxmlformats.org/package/2006/metadata/core-properties\" " +
        "xmlns:dc=\"http://purl.org/dc/elements/1.1/\" xmlns:dcterms=\"http://purl.org/dc/terms/\" " +
        "xmlns:dcmitype=\"http://purl.org/dc/dcmitype/\" xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\"/>"
    private const val OFFICE_APP = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
        "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/extended-properties\" " +
        "xmlns:vt=\"http://schemas.openxmlformats.org/officeDocument/2006/docPropsVTypes\"/>"
    private const val OFFICE_CUSTOM = "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n" +
        "<Properties xmlns=\"http://schemas.openxmlformats.org/officeDocument/2006/custom-properties\" " +
        "xmlns:vt=\"http://schemas.openxmlformats.org/officeDocument/2006/docPropsVTypes\"/>"
    private const val OPEN_META = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n" +
        "<office:document-meta xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" office:version=\"1.2\">" +
        "<office:meta/></office:document-meta>"

    /** The day every piece of a cleaned document is said to be from. */
    private const val NO_DATE = 946_771_200_000L

    /**
     * A document of Word, Excel, PowerPoint or OpenDocument is an archive: the pieces that say
     * who wrote it, with what and when are emptied, and every piece gets the same date.
     * Another archive is none of this one's business.
     */
    private fun zip(file: File, out: OutputStream): Boolean {
        ZipFile(file).use { archive ->
            val entries = archive.entries().toList()
            val names = entries.map { it.name }.toSet()
            val office = "[Content_Types].xml" in names
            val open = !office && "meta.xml" in names && archive.getEntry("mimetype")
                ?.takeIf { it.size in 1..200 }
                ?.let { entry -> archive.getInputStream(entry).use { it.readBytes() } }
                ?.startsWith("application/vnd.oasis.opendocument") == true
            if (!office && !open) return false
            val emptied = if (office) {
                mapOf("docProps/core.xml" to OFFICE_CORE, "docProps/app.xml" to OFFICE_APP, "docProps/custom.xml" to OFFICE_CUSTOM)
            } else {
                mapOf("meta.xml" to OPEN_META)
            }
            ZipOutputStream(out).use { written ->
                for (entry in entries) {
                    val fresh = ZipEntry(entry.name)
                    fresh.time = NO_DATE
                    val replaced = emptied[entry.name]?.toByteArray()
                    if (replaced == null && entry.method == ZipEntry.STORED) {
                        // Kept as it is, uncompressed: some readers want it so, and first.
                        fresh.method = ZipEntry.STORED
                        fresh.size = entry.size
                        fresh.compressedSize = entry.size
                        fresh.crc = entry.crc
                    }
                    written.putNextEntry(fresh)
                    if (replaced != null) written.write(replaced) else if (!entry.isDirectory) archive.getInputStream(entry).use { it.copyTo(written) }
                    written.closeEntry()
                }
            }
            return true
        }
    }

    // ---- PDF

    /** A file read and written here and there, a piece at a time: it can be larger than what fits in memory. */
    private class Paged(private val file: RandomAccessFile) {
        val size = file.length()
        private val page = ByteArray(64 * 1024)
        private var pageAt = -1L
        private var pageLength = 0

        operator fun get(at: Long): Int {
            if (pageAt < 0 || at < pageAt || at >= pageAt + pageLength) {
                file.seek(at)
                pageLength = file.read(page).coerceAtLeast(0)
                pageAt = at
                if (pageLength == 0) return -1
            }
            return page[(at - pageAt).toInt()].toInt() and 0xFF
        }

        fun fill(from: Long, until: Long, with: Char) {
            if (until <= from) return
            val blank = ByteArray(minOf(until - from, 64 * 1024L).toInt()) { with.code.toByte() }
            file.seek(from)
            var left = until - from
            while (left > 0) {
                val count = minOf(left, blank.size.toLong()).toInt()
                file.write(blank, 0, count)
                left -= count
            }
            pageAt = -1
        }

        fun matches(text: String, at: Long): Boolean {
            if (at < 0 || at + text.length > size) return false
            for (index in text.indices) if (this[at + index] != text[index].code) return false
            return true
        }

        /** Where [text] next is from [from] on and before [until]; -1 if nowhere. */
        fun find(text: String, from: Long, until: Long = size): Long {
            var at = from
            val first = text[0].code
            while (at + text.length <= until) {
                if (this[at] == first && matches(text, at)) return at
                at++
            }
            return -1
        }
    }

    private fun isSpace(byte: Int) = byte == 0x20 || byte == 0x0A || byte == 0x0D || byte == 0x09 || byte == 0x0C || byte == 0x00

    /**
     * Blanks, where they stand and without moving anything else, the title, author, software
     * and dates a PDF gives about itself, and the description some carry besides (XMP). Only
     * what the file does not keep compressed can be found.
     */
    private fun pdf(file: File): Boolean {
        RandomAccessFile(file, "rw").use { opened ->
            val pdf = Paged(opened)
            // The description: everything between what opens it and what closes it.
            var at = pdf.find("<?xpacket begin", 0)
            while (at >= 0) {
                val from = pdf.find("?>", at)
                val until = if (from < 0) -1 else pdf.find("<?xpacket end", from)
                if (until < 0) break
                pdf.fill(from + 2, until, ' ')
                at = pdf.find("<?xpacket begin", until)
            }
            // What the file points to as being about itself: "/Info 12 0 R".
            val about = HashSet<Pair<Long, Long>>()
            at = pdf.find("/Info", 0)
            while (at >= 0) {
                var next = at + 5
                fun number(): Long? {
                    while (isSpace(pdf[next])) next++
                    var value = 0L
                    var digits = 0
                    while (pdf[next] in '0'.code..'9'.code && digits < 10) {
                        value = value * 10 + (pdf[next] - '0'.code)
                        next++
                        digits++
                    }
                    return value.takeIf { digits > 0 }
                }
                val number = number()
                val generation = if (number == null) null else number()
                if (number != null && generation != null) {
                    while (isSpace(pdf[next])) next++
                    if (pdf[next] == 'R'.code) about += number to generation
                }
                at = pdf.find("/Info", at + 5)
            }
            for ((number, generation) in about) {
                val opening = "$number $generation obj"
                at = pdf.find(opening, 0)
                while (at >= 0) {
                    val alone = at == 0L || pdf[at - 1] !in '0'.code..'9'.code
                    val end = pdf.find("endobj", at).let { if (it < 0) pdf.size else it }
                    if (alone) blankStrings(pdf, at + opening.length, end)
                    at = pdf.find(opening, at + opening.length)
                }
            }
            return true
        }
    }

    /** Blanks every string written between [from] and [until]: "(like this)" or "<in hexadecimal>". */
    private fun blankStrings(pdf: Paged, from: Long, until: Long) {
        var at = from
        while (at < until) {
            when (pdf[at]) {
                '('.code -> {
                    var depth = 1
                    var end = at + 1
                    while (end < until && depth > 0) {
                        when (pdf[end]) {
                            '\\'.code -> end++
                            '('.code -> depth++
                            ')'.code -> depth--
                        }
                        end++
                    }
                    // Up to the bracket that closes it, which stays.
                    val closing = if (depth == 0) end - 1 else until
                    pdf.fill(at + 1, closing, ' ')
                    at = closing + 1
                }
                '<'.code -> {
                    if (pdf[at + 1] == '<'.code) {
                        at += 2
                    } else {
                        val closing = pdf.find(">", at + 1, until).let { if (it < 0) until else it }
                        pdf.fill(at + 1, closing, '0')
                        at = closing + 1
                    }
                }
                else -> at++
            }
        }
    }
}
