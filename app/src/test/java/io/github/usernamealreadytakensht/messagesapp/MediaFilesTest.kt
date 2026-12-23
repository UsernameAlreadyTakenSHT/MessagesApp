package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.Keys
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.random.Random

class MediaFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val key = ByteArray(SealedFile.KEY_BYTES) { it.toByte() }

    private fun sealed(bytes: ByteArray): File {
        val file = folder.newFile()
        SealedFile.Writer(file, key).use { writer ->
            // In pieces of no particular size: how it was written does not show in the file.
            var offset = 0
            while (offset < bytes.size) {
                val length = minOf(bytes.size - offset, 10_007)
                writer.write(bytes, offset, length)
                offset += length
            }
        }
        return file
    }

    @Test
    fun `any part of a sealed file reads back, whatever its length`() {
        val segment = SealedFile.SEGMENT_BYTES
        for (size in listOf(1, 100, segment - 1, segment, segment + 1, 3 * segment, 3 * segment + 4_321)) {
            val bytes = Random(size).nextBytes(size)
            val file = sealed(bytes)
            assertFalse(file.readBytes().asList().windowed(16).contains(bytes.take(16)) && size >= 16)
            SealedFile.Reader(file, key).use { reader ->
                assertEquals(size.toLong(), reader.size)
                assertArrayEquals(bytes, reader.read(0, size))
                // From the middle of a segment, across the next ones.
                val from = size / 3
                assertArrayEquals(bytes.copyOfRange(from, size), reader.read(from.toLong(), size - from))
                // Past the end: only what there is, then nothing.
                val into = ByteArray(64)
                assertEquals(minOf(64, size - from), reader.read(from.toLong(), into, 0, 64))
                assertEquals(-1, reader.read(size.toLong(), into, 0, 64))
            }
        }
    }

    @Test
    fun `a sealed file that was altered, reordered or opened with another key does not read`() {
        val segment = SealedFile.SEGMENT_BYTES
        val bytes = Random(7).nextBytes(2 * segment + 500)

        val altered = sealed(bytes)
        RandomAccessFile(altered, "rw").use {
            it.seek(segment + 40L)
            val byte = it.read()
            it.seek(segment + 40L)
            it.write(byte xor 1)
        }
        SealedFile.Reader(altered, key).use { reader ->
            // The segment before the one that was touched is as it was.
            assertArrayEquals(bytes.copyOfRange(0, 100), reader.read(0, 100))
            try {
                reader.read(segment.toLong() + 16, 100)
                fail("An altered segment was read")
            } catch (_: IOException) {
            }
        }

        // The first two segments, one in place of the other.
        val swapped = sealed(bytes)
        val sealedSegment = segment + 16
        val content = swapped.readBytes()
        swapped.writeBytes(
            content.copyOfRange(sealedSegment, 2 * sealedSegment) + content.copyOfRange(0, sealedSegment) +
                content.copyOfRange(2 * sealedSegment, content.size)
        )
        SealedFile.Reader(swapped, key).use { reader ->
            try {
                reader.read(0, 100)
                fail("A segment was read at a place that is not its own")
            } catch (_: IOException) {
            }
        }

        SealedFile.Reader(sealed(bytes), ByteArray(SealedFile.KEY_BYTES)).use { reader ->
            try {
                reader.read(0, 100)
                fail("Read with another key")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun `what is taken is kept sealed, and read back with what its message says`() {
        val dir = folder.newFolder()
        val files = MediaFiles(dir)
        val bytes = Random(3).nextBytes(150_000)
        val attachment = files.seal(bytes.inputStream(), Attachment.Kind.VIDEO, durationMs = 4_200, width = 640, height = 480)

        assertEquals(Attachment.Kind.VIDEO, attachment.kind)
        assertEquals(bytes.size.toLong(), attachment.size)
        assertEquals(Keys.encode(MessageDigest.getInstance("SHA-256").digest(bytes)), attachment.hash)
        assertEquals(4_200L, attachment.durationMs)
        assertEquals(listOf(attachment.file), dir.list()!!.toList())
        assertArrayEquals(bytes, files.bytes(attachment))
        assertArrayEquals(bytes.copyOfRange(100_000, 100_050), files.read(attachment, 100_000, 50))

        // Without its key, or under a name that is not one of its own, nothing is read.
        for (wrong in listOf(attachment.copy(key = ""), attachment.copy(key = Keys.encode(ByteArray(32))),
            attachment.copy(file = "../${attachment.file}"), attachment.copy(file = ""))) {
            try {
                files.bytes(wrong)
                fail("Read $wrong")
            } catch (_: IOException) {
            }
        }
    }

    @Test
    fun `nothing is kept of what is empty, or given up while it arrives`() {
        val dir = folder.newFolder()
        val files = MediaFiles(dir)
        try {
            files.seal(ByteArray(0).inputStream(), Attachment.Kind.IMAGE)
            fail("Kept nothing at all")
        } catch (_: IOException) {
        }
        val incoming = files.receive()
        incoming.append(ByteArray(1_000))
        incoming.discard()
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }

    @Test
    fun `files that no message speaks of are removed`() {
        val dir = folder.newFolder()
        val files = MediaFiles(dir)
        val kept = files.seal(ByteArray(10).inputStream(), Attachment.Kind.AUDIO)
        val orphan = files.seal(ByteArray(20).inputStream(), Attachment.Kind.AUDIO)
        val unfinished = files.receive().also { it.append(ByteArray(30)) }

        assertEquals(2, files.keepOnly(setOf(kept.file)))
        assertEquals(listOf(kept.file), dir.list()!!.toList())
        assertTrue(orphan.file != unfinished.file)

        files.delete(kept.file)
        files.delete("../elsewhere")
        assertEquals(emptyList<String>(), dir.list()!!.toList())
    }
}
