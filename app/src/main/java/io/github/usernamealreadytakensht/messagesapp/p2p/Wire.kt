package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** What two peers say to each other. New features add new frames; unknown ones are ignored. */
sealed interface Frame {
    /** A message. With a [timer], one that both sides delete in time, see [MessageTimer]. */
    data class Text(val msgId: String, val text: String, val timestamp: Long, val timer: MessageTimer? = null) : Frame

    /** The peer received the message [msgId]. */
    data class Ack(val msgId: String) : Frame

    /**
     * The message [msgId] is to be deleted on both sides. [mine] tells which of the two
     * directions it belongs to: true if whoever sends this frame wrote the message.
     */
    data class Delete(val msgId: String, val mine: Boolean) : Frame

    /** The peer did what a [Delete] with the same fields asked, or had nothing to delete. */
    data class Deleted(val msgId: String, val mine: Boolean) : Frame

    /** Where the sender can be reached through Tor from now on, or null for nowhere. */
    /**
     * Where the sender can be dialed through Tor: [onion] is for its contacts only, [invite]
     * is the address of its link and QR code, there for whoever it gave them to.
     */
    data class Address(val onion: String?, val invite: String? = null) : Frame

    /**
     * How long the messages of this conversation stay from now on, see [PeerInfo.timer]; null
     * for no limit. [setAt] is when it was chosen: of two choices, the later one stands.
     */
    data class Timer(val timer: MessageTimer?, val setAt: Long) : Frame

    data object Ping : Frame

    data object Pong : Frame

    /** A frame from a newer version of the app. */
    data class Unknown(val type: String) : Frame
}

/**
 * A frame is UTF-8 JSON with a "t" field naming its type. Frames only travel inside a
 * [PeerLink], which encrypts them: none is ever sent in the clear.
 */
object Wire {
    /**
     * 3: links are encrypted (Noise XX). 4: inside the link, a Double Ratchet gives every
     * message its own key. Versions that differ cannot link with each other.
     */
    const val PROTOCOL_VERSION = 4

    /** Largest frame accepted from a peer, so that an endless one cannot exhaust memory. */
    const val MAX_FRAME_BYTES = 1 shl 20

    fun encode(frame: Frame): ByteArray {
        val json = JSONObject()
        when (frame) {
            is Frame.Text -> {
                json.put("t", "text").put("id", frame.msgId).put("text", frame.text).put("ts", frame.timestamp)
                frame.timer?.sentMs?.let { json.put("ttl", it) }
                frame.timer?.seenMs?.let { json.put("ttl_seen", it) }
            }
            is Frame.Timer -> json.put("t", "timer").put("ttl", frame.timer?.sentMs ?: 0)
                .put("ttl_seen", frame.timer?.seenMs ?: 0).put("at", frame.setAt)

            is Frame.Ack -> json.put("t", "ack").put("id", frame.msgId)
            is Frame.Delete -> json.put("t", "del").put("id", frame.msgId).put("mine", frame.mine)
            is Frame.Deleted -> json.put("t", "deleted").put("id", frame.msgId).put("mine", frame.mine)
            is Frame.Address -> json.put("t", "addr").put("onion", frame.onion ?: "").put("invite", frame.invite ?: "")
            Frame.Ping -> json.put("t", "ping")
            Frame.Pong -> json.put("t", "pong")
            is Frame.Unknown -> json.put("t", frame.type)
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    @Throws(IOException::class)
    fun decode(bytes: ByteArray): Frame {
        try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            return when (val type = json.getString("t")) {
                "text" -> Frame.Text(json.getString("id"), json.getString("text"), json.getLong("ts"), timer(json))
                "timer" -> Frame.Timer(timer(json), json.getLong("at"))
                "ack" -> Frame.Ack(json.getString("id"))
                "del" -> Frame.Delete(json.getString("id"), json.getBoolean("mine"))
                "deleted" -> Frame.Deleted(json.getString("id"), json.getBoolean("mine"))
                "addr" -> Frame.Address(json.optString("onion").ifEmpty { null }, json.optString("invite").ifEmpty { null })
                "ping" -> Frame.Ping
                "pong" -> Frame.Pong
                else -> Frame.Unknown(type)
            }
        } catch (e: JSONException) {
            throw IOException("Malformed frame", e)
        }
    }

    /** The timer a frame carries, brought within what is accepted; null when it has none. */
    private fun timer(json: JSONObject) = MessageTimer.of(json.optLong("ttl"), json.optLong("ttl_seen"))
}
