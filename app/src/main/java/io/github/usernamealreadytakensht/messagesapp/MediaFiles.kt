package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.AttachmentStore
import io.github.usernamealreadytakensht.messagesapp.p2p.Keys
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * The pictures, films and voices of a profile's conversations, in [dir].
 *
 * Each is a [SealedFile] under a key of its own, and that key is kept in the message it came
 * with: deleting the message leaves nothing that opens the file, even before the file itself
 * is gone. A file no message speaks of is of no use to anyone and is removed, see [keepOnly].
 */
class MediaFiles(private val dir: File) : AttachmentStore {
    private val random = SecureRandom()

    /** The file called [name]; a name is only ever one that [receive] made up. */
    @Throws(IOException::class)
    private fun file(name: String): File {
        if (!NAME.matches(name)) throw IOException("Not the name of a kept file")
        return File(dir, name)
    }

    private fun key(attachment: Attachment): ByteArray =
        Keys.decode(attachment.key)?.takeIf { it.size == SealedFile.KEY_BYTES } ?: throw IOException("No key to open it with")

    /** Opens [attachment] to read any part of it; to be closed after use. */
    @Throws(IOException::class)
    internal fun open(attachment: Attachment): SealedFile.Reader {
        val key = key(attachment)
        try {
            return SealedFile.Reader(file(attachment.file), key)
        } finally {
            key.fill(0)
        }
    }

    override fun read(attachment: Attachment, offset: Long, length: Int): ByteArray =
        open(attachment).use { it.read(offset, length) }

    /** The whole of [attachment], for what is small enough to be held at once: a picture. */
    @Throws(IOException::class)
    fun bytes(attachment: Attachment): ByteArray = open(attachment).use { reader ->
        if (reader.size > MAX_HELD_BYTES) throw IOException("Too large to hold at once")
        reader.read(0, reader.size.toInt())
    }

    /**
     * Keeps what [source] holds, which was just taken or chosen on this device, and returns what a
     * message says of it. Fails, keeping nothing, on what is empty or larger than can be sent.
     */
    @Throws(IOException::class)
    fun seal(
        source: InputStream,
        kind: Attachment.Kind,
        durationMs: Long = 0,
        width: Int = 0,
        height: Int = 0,
        name: String = "",
        imported: Boolean = false,
    ): Attachment {
        val incoming = receive()
        try {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(Attachment.CHUNK_BYTES)
            var size = 0L
            while (true) {
                val read = source.read(buffer)
                if (read < 0) break
                size += read
                if (size > Attachment.MAX_BYTES) throw IOException("Too large to be sent")
                digest.update(buffer, 0, read)
                incoming.append(if (read == buffer.size) buffer else buffer.copyOf(read))
            }
            if (size == 0L) throw IOException("Nothing to keep")
            incoming.finish()
            return Attachment(
                kind, size, Keys.encode(digest.digest()), durationMs, width, height, incoming.file, incoming.key,
                Attachment.cleanName(name), imported,
            )
        } catch (e: IOException) {
            incoming.discard()
            throw e
        }
    }

    override fun receive(): AttachmentStore.Incoming {
        if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Nowhere to keep it")
        val name = ByteArray(NAME_BYTES).also(random::nextBytes).joinToString("") { "%02x".format(it) }
        val key = ByteArray(SealedFile.KEY_BYTES).also(random::nextBytes)
        val file = File(dir, name)
        val writer = SealedFile.Writer(file, key)
        val said = Keys.encode(key)
        key.fill(0)
        return object : AttachmentStore.Incoming {
            override val file = name
            override val key = said

            override fun append(bytes: ByteArray) = writer.write(bytes)

            override fun finish() = writer.close()

            override fun discard() {
                try {
                    writer.close()
                } catch (_: IOException) {
                }
                file.delete()
            }
        }
    }

    /** Removes the file called [name], if it is there. */
    fun delete(name: String) {
        try {
            file(name).delete()
        } catch (_: IOException) {
        }
    }

    /**
     * Removes every file but those called [names]: what was arriving when the app last stopped,
     * what belonged to messages that can no longer be read. Returns how many went. Only for when
     * nothing is being taken or received.
     */
    fun keepOnly(names: Set<String>): Int =
        dir.listFiles().orEmpty().count { it.isFile && it.name !in names && it.delete() }

    private companion object {
        const val NAME_BYTES = 16
        val NAME = Regex("[0-9a-f]{${NAME_BYTES * 2}}")

        /** A picture is far below this; a film is never held whole. */
        const val MAX_HELD_BYTES = 24L * 1024 * 1024
    }
}
