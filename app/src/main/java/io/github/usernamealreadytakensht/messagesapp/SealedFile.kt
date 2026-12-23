package io.github.usernamealreadytakensht.messagesapp

import java.io.BufferedOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * A file encrypted in segments with AES-256-GCM, under a key that serves for this file alone.
 *
 * Cut in segments, any part of it can be read without decrypting what comes before: a film is
 * played from the encrypted file, and nothing of it is ever written in the clear. A segment is
 * encrypted under its number: one that was altered, or moved to another place in the file, does
 * not open. Each number serves once, since the key is the file's own and a segment is written
 * once.
 *
 * What still shows to whoever can read the file is how long it is.
 */
internal object SealedFile {
    const val KEY_BYTES = 32
    const val SEGMENT_BYTES = 48 * 1024
    private const val TAG_BYTES = 16
    private const val SEALED_SEGMENT_BYTES = SEGMENT_BYTES + TAG_BYTES
    private const val ALGORITHM = "AES/GCM/NoPadding"

    private fun cipher(mode: Int, key: SecretKeySpec, index: Long): Cipher {
        val nonce = ByteBuffer.allocate(12).putInt(0).putLong(index).array()
        return Cipher.getInstance(ALGORITHM).apply { init(mode, key, GCMParameterSpec(TAG_BYTES * 8, nonce)) }
    }

    /** Writes a file from its start to its end; what is written is on the device once closed. */
    class Writer(file: File, key: ByteArray) : Closeable {
        init {
            require(key.size == KEY_BYTES) { "The key must be $KEY_BYTES bytes" }
        }

        private val key = SecretKeySpec(key, "AES")
        private val stream = FileOutputStream(file)
        private val out = BufferedOutputStream(stream)
        private val segment = ByteArray(SEGMENT_BYTES)
        private var filled = 0
        private var index = 0L
        private var closed = false

        @Throws(IOException::class)
        fun write(bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
            if (closed) throw IOException("Closed")
            var from = offset
            var left = length
            while (left > 0) {
                val taken = minOf(left, SEGMENT_BYTES - filled)
                bytes.copyInto(segment, filled, from, from + taken)
                filled += taken
                from += taken
                left -= taken
                if (filled == SEGMENT_BYTES) seal()
            }
        }

        private fun seal() {
            try {
                out.write(cipher(Cipher.ENCRYPT_MODE, key, index).doFinal(segment, 0, filled))
            } catch (e: GeneralSecurityException) {
                throw IOException("Cannot encrypt", e)
            }
            index++
            filled = 0
        }

        /** Writes what is left as the last segment, shorter than the others. */
        @Throws(IOException::class)
        override fun close() {
            if (closed) return
            closed = true
            try {
                if (filled > 0) seal()
                out.flush()
                stream.fd.sync()
            } finally {
                segment.fill(0)
                out.close()
            }
        }
    }

    /** Reads any part of a file that [Writer] made. */
    class Reader(file: File, key: ByteArray) : Closeable {
        init {
            require(key.size == KEY_BYTES) { "The key must be $KEY_BYTES bytes" }
        }

        private val key = SecretKeySpec(key, "AES")
        private val source = RandomAccessFile(file, "r")

        /** How many bytes the file holds once decrypted. */
        val size: Long

        /** The segment read last: reading goes on from where it was, more often than not. */
        private var held = ByteArray(0)
        private var heldIndex = -1L

        init {
            val length = source.length()
            val last = length % SEALED_SEGMENT_BYTES
            if (last in 1..TAG_BYTES) {
                source.close()
                throw IOException("Cut short")
            }
            size = length / SEALED_SEGMENT_BYTES * SEGMENT_BYTES + maxOf(last - TAG_BYTES, 0)
        }

        private fun segment(index: Long): ByteArray {
            if (index == heldIndex) return held
            val start = index * SEALED_SEGMENT_BYTES
            val sealed = ByteArray(minOf(SEALED_SEGMENT_BYTES.toLong(), source.length() - start).toInt())
            source.seek(start)
            source.readFully(sealed)
            held = try {
                cipher(Cipher.DECRYPT_MODE, key, index).doFinal(sealed)
            } catch (e: GeneralSecurityException) {
                throw IOException("Altered, or not encrypted with this key", e)
            }
            heldIndex = index
            return held
        }

        /**
         * Reads up to [length] bytes from [position] into [into] at [offset]. Returns how many
         * were read, less than asked only at the end of the file, and -1 past it.
         */
        @Synchronized
        @Throws(IOException::class)
        fun read(position: Long, into: ByteArray, offset: Int, length: Int): Int {
            if (position < 0) throw IOException("Before the start")
            if (position >= size) return -1
            var read = 0
            while (read < length && position + read < size) {
                val at = position + read
                val bytes = segment(at / SEGMENT_BYTES)
                val from = (at % SEGMENT_BYTES).toInt()
                val taken = minOf(length - read, bytes.size - from)
                if (taken <= 0) throw IOException("Cut short")
                bytes.copyInto(into, offset + read, from, from + taken)
                read += taken
            }
            return read
        }

        /** Exactly [length] bytes from [position]; fails if the file ends before. */
        @Throws(IOException::class)
        fun read(position: Long, length: Int): ByteArray {
            val bytes = ByteArray(length)
            if (read(position, bytes, 0, length) != length) throw IOException("Ends before ${position + length}")
            return bytes
        }

        @Synchronized
        override fun close() {
            held.fill(0)
            held = ByteArray(0)
            heldIndex = -1
            source.close()
        }
    }
}
