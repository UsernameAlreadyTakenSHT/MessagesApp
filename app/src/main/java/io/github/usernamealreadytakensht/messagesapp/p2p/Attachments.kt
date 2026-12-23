package io.github.usernamealreadytakensht.messagesapp.p2p

import java.io.IOException

/**
 * What a message carries besides words: a picture, a film or a voice, taken in the app.
 *
 * @property size how many bytes it is.
 * @property hash the SHA-256 of those bytes: what arrives is kept only if it is the same.
 * @property durationMs how long a film or a voice lasts, as its sender has it.
 * @property width as its sender has it, like [height]: the shape to leave for it on screen.
 * @property file where this device keeps it, see [AttachmentStore]. Never said to anyone.
 * @property key what it is encrypted with there. Never said to anyone.
 */
data class Attachment(
    val kind: Kind,
    val size: Long,
    val hash: String,
    val durationMs: Long = 0,
    val width: Int = 0,
    val height: Int = 0,
    val file: String = "",
    val key: String = "",
) {
    enum class Kind { IMAGE, VIDEO, AUDIO }

    companion object {
        /** The largest one sent or taken: about a minute of film as the app records it, with room. */
        const val MAX_BYTES = 48L * 1024 * 1024

        /** It travels in pieces of this size, the last one shorter: one fits in a record of a link. */
        const val CHUNK_BYTES = 48 * 1024

        const val MAX_DURATION_MS = 24L * 3_600_000
        const val MAX_SIDE = 20_000
    }
}

/**
 * Where attachments are kept on a device. The node only moves bytes: what a file looks like
 * on the device, and how it is protected there, is this one's business.
 */
interface AttachmentStore {
    /** [length] bytes of [attachment], from [offset]. */
    @Throws(IOException::class)
    fun read(attachment: Attachment, offset: Long, length: Int): ByteArray

    /** A place for an attachment that starts arriving. */
    @Throws(IOException::class)
    fun receive(): Incoming

    /** An attachment as it arrives, piece after piece. */
    interface Incoming {
        /** What goes in [Attachment.file] and [Attachment.key] once it is all there. */
        val file: String
        val key: String

        @Throws(IOException::class)
        fun append(bytes: ByteArray)

        /** Everything arrived: it is kept. */
        @Throws(IOException::class)
        fun finish()

        /** It will not be kept: nothing of it stays. */
        fun discard()
    }
}

/**
 * An attachment on its way, in one direction or the other: [done] bytes out of [size] have
 * left, or arrived.
 */
data class Transfer(
    val peerId: String,
    val msgId: String,
    val outgoing: Boolean,
    val kind: Attachment.Kind,
    val done: Long,
    val size: Long,
) {
    companion object {
        fun key(peerId: String, msgId: String, outgoing: Boolean) = "${if (outgoing) '>' else '<'}$peerId/$msgId"
    }
}

/**
 * A way a screen is captured while a conversation is on it, which the other side is told of.
 *
 * The device that was captured is the one that says so: an app that was changed, or a second
 * phone held in front of the first, says nothing.
 */
enum class Capture {
    /** A picture of the screen was taken. */
    SCREENSHOT,

    /** The screen started being recorded, or was already when the conversation was opened. */
    RECORDING,

    /** A picture of the screen was taken, in which the app kept itself from showing. */
    SCREENSHOT_BLOCKED,

    /** The screen started being recorded, and the app kept itself out of the recording. */
    RECORDING_BLOCKED,
}
