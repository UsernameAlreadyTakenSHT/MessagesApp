package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.Call
import io.github.usernamealreadytakensht.messagesapp.p2p.CallNote
import org.json.JSONArray
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.Capture
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Once
import io.github.usernamealreadytakensht.messagesapp.p2p.Reaction
import io.github.usernamealreadytakensht.messagesapp.p2p.Reply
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
        message.timer?.sentMs?.let { json.put("l", it) }
        message.timer?.seenMs?.let { json.put("n", it) }
        message.expiresAt?.let { json.put("d", it) }
        if (!message.seen) json.put("r", false)
        message.capture?.let { json.put("c", it.name) }
        message.once?.let { json.put("v", JSONObject().put("s", it.visibleMs ?: 0).put("o", it.opened)) }
        message.reply?.let { json.put("q", JSONObject().put("i", it.msgId).put("o", it.outgoing)) }
        message.reaction?.let { json.put("j", it) }
        message.peerReaction?.let { json.put("k", it) }
        if (message.reactionOwed) json.put("b", true)
        if (message.timerNote) json.put("tn", true)
        if (message.deleted) json.put("dl", true)
        if (message.movedNote) json.put("mv", true)
        message.call?.let { call -> json.put("cl", JSONObject().put("e", call.end.name).also { if (call.lastedMs != null) it.put("ms", call.lastedMs) }) }
        message.author?.let { json.put("au", it) }
        if (message.waiting.isNotEmpty()) json.put("wt", JSONArray(message.waiting))
        if (message.reactions.isNotEmpty()) json.put("rs", JSONObject(message.reactions))
        if (message.reactionWaiting.isNotEmpty()) json.put("rw", JSONArray(message.reactionWaiting)).put("ra", message.reactedAt)
        if (message.editWaiting.isNotEmpty()) json.put("ew", JSONArray(message.editWaiting))
        if (message.edited) json.put("ed", true)
        message.unedited?.let { json.put("ue", it) }
        message.attachment?.let {
            json.put(
                "m",
                JSONObject().put("k", it.kind.name).put("z", it.size).put("h", it.hash).put("u", it.durationMs)
                    .put("w", it.width).put("g", it.height).put("f", it.file).put("y", it.key)
                    .put("n", it.name).put("i", it.imported),
            )
        }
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
            // "a" is from when a timer was one time and what started it: true, counted from seen.
            timer = if (json.optBoolean("a")) MessageTimer.of(null, json.optLong("l"))
            else MessageTimer.of(json.optLong("l"), json.optLong("n")),
            expiresAt = if (json.has("d")) json.getLong("d") else null,
            // Not said of a message from before this was kept: those count as seen.
            seen = json.optBoolean("r", true),
            capture = if (json.has("c")) Capture.valueOf(json.getString("c")) else null,
            once = json.optJSONObject("v")?.let { Once.of(it.optLong("s")).copy(opened = it.optBoolean("o")) },
            reply = json.optJSONObject("q")?.let { Reply(it.getString("i"), it.getBoolean("o")) },
            reaction = Reaction.clean(json.optString("j")),
            peerReaction = Reaction.clean(json.optString("k")),
            reactionOwed = json.optBoolean("b"),
            timerNote = json.optBoolean("tn"),
            deleted = json.optBoolean("dl"),
            movedNote = json.optBoolean("mv"),
            call = json.optJSONObject("cl")?.let { call ->
                // An end this version has no word for is an end all the same.
                CallNote(
                    Call.End.entries.firstOrNull { it.name == call.optString("e") } ?: Call.End.HUNG_UP,
                    if (call.has("ms")) call.getLong("ms") else null,
                )
            },
            author = json.optString("au").ifEmpty { null },
            waiting = json.optJSONArray("wt")?.let { list -> List(list.length()) { list.getString(it) }.toSet() }.orEmpty(),
            reactions = json.optJSONObject("rs")?.let { put ->
                put.keys().asSequence().mapNotNull { who -> Reaction.clean(put.optString(who))?.let { who to it } }.toMap()
            }.orEmpty(),
            reactionWaiting = json.optJSONArray("rw")?.let { list -> List(list.length()) { list.getString(it) }.toSet() }.orEmpty(),
            reactedAt = json.optLong("ra"),
            editWaiting = json.optJSONArray("ew")?.let { list -> List(list.length()) { list.getString(it) }.toSet() }.orEmpty(),
            edited = json.optBoolean("ed"),
            unedited = if (json.has("ue")) json.getString("ue") else null,
            attachment = json.optJSONObject("m")?.let {
                Attachment(
                    Attachment.Kind.valueOf(it.getString("k")), it.getLong("z"), it.getString("h"), it.optLong("u"),
                    it.optInt("w"), it.optInt("g"), it.getString("f"), it.getString("y"),
                    Attachment.cleanName(it.optString("n")), it.optBoolean("i"),
                )
            },
        )
    }
}
