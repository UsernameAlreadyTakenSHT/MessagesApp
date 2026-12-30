package io.github.usernamealreadytakensht.messagesapp

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Takes out of a film what the recorder writes beside the pictures and the sound: when it was
 * recorded, which version of Android made it, and whatever else it may note about the phone.
 * A picture is sent as its pixels alone; this is the same for an MP4 file.
 *
 * Nothing moves: the dates are set to zero and the notes are turned into empty space of the same
 * size, so the file plays exactly as before.
 */
object Film {
    /** Cleans [file] in place. False if it is not an MP4 file that could be read through. */
    fun clean(file: File): Boolean = try {
        RandomAccessFile(file, "rw").use { walk(it, 0, it.length(), inside = "") }
        true
    } catch (_: IOException) {
        false
    }

    /** Goes through the boxes between [start] and [end], which are those of the box [inside]. */
    private fun walk(file: RandomAccessFile, start: Long, end: Long, inside: String) {
        var at = start
        while (at + HEADER <= end) {
            file.seek(at)
            var size = file.readInt().toLong() and 0xFFFFFFFFL
            val type = ByteArray(4).also(file::readFully).toString(Charsets.ISO_8859_1)
            var header = HEADER
            when (size) {
                // The size did not fit in four bytes: it follows in eight.
                1L -> {
                    size = file.readLong()
                    header += 8
                }
                // The last box, which goes on to the end.
                0L -> size = end - at
            }
            if (size < header || at + size > end) throw IOException("Not an MP4 file")
            val body = at + header
            val next = at + size
            when (type) {
                // Each only where it belongs: boxes put one in the other without end lead nowhere.
                "moov" -> if (inside == "") walk(file, body, next, type)
                "trak" -> if (inside == "moov") walk(file, body, next, type)
                "mdia" -> if (inside == "trak") walk(file, body, next, type)
                "mvhd", "tkhd", "mdhd" -> forgetDates(file, body, next)
                // What the recorder says about itself, and where the film was taken if it knew;
                // "uuid" is where a phone puts notes of a kind of its own.
                "meta", "udta", "uuid" -> if (inside == "" || inside == "moov" || inside == "trak") empty(file, at, body, next)
            }
            at = next
        }
    }

    /** Sets to zero when a header says it was made and changed: they come first, after its version. */
    private fun forgetDates(file: RandomAccessFile, body: Long, end: Long) {
        file.seek(body)
        if (body + 4 > end) throw IOException("Not an MP4 file")
        val version = file.readUnsignedByte()
        // Eight bytes each from version 1 on, four before.
        val dates = if (version == 0) 8 else 16
        if (body + 4 + dates > end) throw IOException("Not an MP4 file")
        file.seek(body + 4)
        file.write(ByteArray(dates))
    }

    /** Turns the box at [at] into free space: players skip it, and nothing of what it said is left. */
    private fun empty(file: RandomAccessFile, at: Long, body: Long, end: Long) {
        file.seek(at + 4)
        file.write("free".toByteArray(Charsets.ISO_8859_1))
        file.seek(body)
        val zeros = ByteArray(8192)
        var left = end - body
        while (left > 0) {
            val count = minOf(left, zeros.size.toLong()).toInt()
            file.write(zeros, 0, count)
            left -= count
        }
    }

    private const val HEADER = 8L
}
