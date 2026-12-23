package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import org.json.JSONException
import org.json.JSONObject

/**
 * How a message is written down before it is encrypted for storage: all of it, so that who it
 * is with, when it was written and whether it arrived are hidden along with its text.
 */
internal object MessageRecord {
    fun encode(message: ChatMessage): String {
        val json = JSONObject()
            .put("p", message.peerId)
            .put("i", message.id)
            .put("o", message.outgoing)
            .put("x", message.text)
            .put("t", message.timestamp)
            .put("s", message.status.name)
        message.encrypted?.let { json.put("e", it) }
        return json.toString()
    }

    /** Fails with [JSONException] or [IllegalArgumentException] on what [encode] did not make. */
    fun decode(record: String): ChatMessage {
        val json = JSONObject(record)
        return ChatMessage(
            id = json.getString("i"),
            peerId = json.getString("p"),
            text = json.getString("x"),
            timestamp = json.getLong("t"),
            outgoing = json.getBoolean("o"),
            status = ChatMessage.Status.valueOf(json.getString("s")),
            encrypted = if (json.has("e")) json.getBoolean("e") else null,
        )
    }
}
