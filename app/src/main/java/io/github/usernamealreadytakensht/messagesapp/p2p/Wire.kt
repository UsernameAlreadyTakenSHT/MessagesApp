package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONException
import org.json.JSONObject
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

/** What two peers say to each other. New features add new frames; unknown ones are ignored. */
sealed interface Frame {
    /**
     * First frame in each direction: who is speaking. [key] is the sender's public key and
     * [nonce] a random challenge for the other side to sign, both in base64.
     */
    data class Hello(val key: String, val name: String, val nonce: String, val version: Int) : Frame

    /** Second frame in each direction: the sender's signature over the other side's nonce. */
    data class Auth(val signature: String) : Frame

    data class Text(val msgId: String, val text: String, val timestamp: Long) : Frame

    /** The peer received the message [msgId]. */
    data class Ack(val msgId: String) : Frame

    /** Where the sender can be reached through Tor from now on, or null for nowhere. */
    data class Address(val onion: String?) : Frame

    data object Ping : Frame

    data object Pong : Frame

    /** A frame from a newer version of the app. */
    data class Unknown(val type: String) : Frame
}

/**
 * Wire format: a 4-byte big-endian length, then that many bytes of UTF-8 JSON with a "t" field
 * naming the frame type.
 */
object Wire {
    const val PROTOCOL_VERSION = 2

    /** Largest frame accepted from a peer, so that a bad length cannot exhaust memory. */
    const val MAX_FRAME_BYTES = 1 shl 20

    fun encode(frame: Frame): ByteArray {
        val json = JSONObject()
        when (frame) {
            is Frame.Hello -> json.put("t", "hello").put("key", frame.key).put("name", frame.name)
                .put("nonce", frame.nonce).put("v", frame.version)

            is Frame.Auth -> json.put("t", "auth").put("sig", frame.signature)

            is Frame.Text -> json.put("t", "text").put("id", frame.msgId).put("text", frame.text)
                .put("ts", frame.timestamp)

            is Frame.Ack -> json.put("t", "ack").put("id", frame.msgId)
            is Frame.Address -> json.put("t", "addr").put("onion", frame.onion ?: "")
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
                "hello" -> Frame.Hello(
                    json.getString("key"), json.getString("name"), json.getString("nonce"), json.getInt("v"),
                )

                "auth" -> Frame.Auth(json.getString("sig"))
                "text" -> Frame.Text(json.getString("id"), json.getString("text"), json.getLong("ts"))
                "ack" -> Frame.Ack(json.getString("id"))
                "addr" -> Frame.Address(json.optString("onion").ifEmpty { null })
                "ping" -> Frame.Ping
                "pong" -> Frame.Pong
                else -> Frame.Unknown(type)
            }
        } catch (e: JSONException) {
            throw IOException("Malformed frame", e)
        }
    }

    @Throws(IOException::class)
    fun write(out: DataOutputStream, frame: Frame) {
        val bytes = encode(frame)
        if (bytes.size > MAX_FRAME_BYTES) throw IOException("Frame too large: ${bytes.size} bytes")
        out.writeInt(bytes.size)
        out.write(bytes)
        out.flush()
    }

    @Throws(IOException::class)
    fun read(input: DataInputStream): Frame {
        val length = input.readInt()
        if (length !in 1..MAX_FRAME_BYTES) throw IOException("Bad frame length: $length")
        val bytes = ByteArray(length)
        input.readFully(bytes)
        return decode(bytes)
    }
}
