package io.github.usernamealreadytakensht.messagesapp

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer

class FilmTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun box(type: String, vararg parts: ByteArray): ByteArray {
        val body = parts.fold(ByteArray(0)) { all, part -> all + part }
        return ByteBuffer.allocate(8 + body.size).putInt(8 + body.size).put(type.toByteArray(Charsets.ISO_8859_1)).put(body).array()
    }

    private fun bytes(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

    /** A header as version 0 writes it: version and flags, made, changed, then [rest]. */
    private fun dated(type: String, rest: ByteArray) = box(type, bytes {
        writeInt(0)
        writeInt(MADE)
        writeInt(MADE + 7)
        write(rest)
    })

    /** The same as version 1 writes it, with dates of eight bytes. */
    private fun datedLong(type: String, rest: ByteArray) = box(type, bytes {
        writeInt(1 shl 24)
        writeLong(MADE.toLong())
        writeLong(MADE.toLong() + 7)
        write(rest)
    })

    private val rest = ByteArray(40) { (it + 1).toByte() }
    private val sound = ByteArray(5000) { (it * 31).toByte() }
    private val note = box("meta", "mdta com.android.version 16 com.android.model Phone".toByteArray())
    private val place = box("udta", box("\u00A9xyz", "+48.8566+002.3522/".toByteArray()))

    /** Where a phone puts notes of a kind of its own, as on a film that was not taken in the app. */
    private val own = box("uuid", "xmp GPano Pixel9a 2026-12-24".toByteArray())

    private fun film() = box("ftyp", "mp42".toByteArray()) + own + box("mdat", sound) + box(
        "moov",
        dated("mvhd", rest),
        note,
        place,
        own,
        box("trak", dated("tkhd", rest), box("mdia", datedLong("mdhd", rest), box("hdlr", rest)), box("udta", "name".toByteArray())),
    )

    private fun find(all: ByteArray, what: ByteArray): Int =
        (0..all.size - what.size).firstOrNull { at -> what.indices.all { all[at + it] == what[it] } } ?: -1

    @Test
    fun `a film keeps its pictures and sound and loses its dates and what was noted about the phone`() {
        val before = film()
        val file = folder.newFile("film.mp4").apply { writeBytes(before) }

        assertTrue(Film.clean(file))
        val after = file.readBytes()

        // Nothing moved, and what plays is untouched.
        assertEquals(before.size, after.size)
        assertTrue(find(after, sound) > 0)
        for (text in listOf("com.android", "Phone", "+48.8566", "name", "meta", "udta", "uuid", "GPano", "Pixel9a")) {
            assertEquals(text, -1, find(after, text.toByteArray()))
        }
        // The dates are gone from the three headers, what follows them is not.
        val made = ByteBuffer.allocate(4).putInt(MADE).array()
        assertEquals(-1, find(after, made))
        for (type in listOf("mvhd", "tkhd")) {
            val at = find(after, type.toByteArray())
            assertArrayEquals(ByteArray(12), after.copyOfRange(at + 4, at + 16))
            assertArrayEquals(rest, after.copyOfRange(at + 16, at + 16 + rest.size))
        }
        val long = find(after, "mdhd".toByteArray())
        assertEquals(1, after[long + 4].toInt())
        assertArrayEquals(ByteArray(16), after.copyOfRange(long + 8, long + 24))
        assertArrayEquals(rest, after.copyOfRange(long + 24, long + 24 + rest.size))
        // Still the same boxes, the notes now free space: cleaning again changes nothing.
        // The two notes and the name of the track, and the phone's own notes in both places.
        assertEquals(5, Regex("free").findAll(String(after, Charsets.ISO_8859_1)).count())
        assertTrue(Film.clean(file))
        assertArrayEquals(after, file.readBytes())
    }

    @Test
    fun `boxes put one in the other without end are not followed`() {
        // A hundred thousand of them, each holding the next and nothing else.
        val count = 100_000
        val nested = ByteBuffer.allocate(8 * count)
        for (i in 0 until count) nested.putInt(8 * (count - i)).put("moov".toByteArray(Charsets.ISO_8859_1))
        val file = java.io.File.createTempFile("film", ".mp4").apply { deleteOnExit() }
        file.writeBytes(box("ftyp", "mp42".toByteArray()) + nested.array())
        // Read through without going down: nothing in there is where a film keeps anything.
        assertTrue(Film.clean(file))
    }

    @Test
    fun `what is not a film is said not to be`() {
        val file = folder.newFile("voice.ogg").apply { writeBytes("OggS".toByteArray() + ByteArray(300) { 0x7f }) }
        assertFalse(Film.clean(file))
        assertFalse(Film.clean(folder.newFile("cut.mp4").apply { writeBytes(film().copyOf(5100)) }))
    }

    private companion object {
        const val MADE = 0x7A2B3C4D
    }
}
