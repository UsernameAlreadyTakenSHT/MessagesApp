package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.nio.ByteBuffer

/** What two peers say to each other. New features add new frames; unknown ones are ignored. */
sealed interface Frame {
    /**
     * A message. With a [timer], one that both sides delete in time, see [MessageTimer]; with
     * [once], one that is looked at once. [reply] is the message it answers, as whoever sends
     * the frame has it: theirs or not.
     */
    data class Text(
        val msgId: String,
        val text: String,
        val timestamp: Long,
        val timer: MessageTimer? = null,
        val once: Once? = null,
        val reply: Reply? = null,
    ) : Frame

    /**
     * A message that carries an attachment, announced: what it is, how large, and what its
     * bytes must add up to. The bytes follow in [Chunk]s once the peer says from where it
     * [Want]s them, and the message is received when the last one is.
     */
    data class Media(
        val msgId: String,
        val timestamp: Long,
        val timer: MessageTimer?,
        val kind: Attachment.Kind,
        val size: Long,
        val hash: String,
        val durationMs: Long = 0,
        val width: Int = 0,
        val height: Int = 0,
        val once: Once? = null,
        val reply: Reply? = null,
        val name: String = "",
        val imported: Boolean = false,
    ) : Frame

    /** The message [msgId], written by the peer to be looked at once, was opened. Answered by an [Ack]. */
    data class Opened(val msgId: String) : Frame

    /** The sender's screen was captured while this conversation was on it, see [Capture]. */
    data class Captured(val msgId: String, val timestamp: Long, val timer: MessageTimer?, val what: Capture) : Frame

    /** The attachment of [msgId] is wanted from [offset] on: what comes before is already there. */
    data class Want(val msgId: String, val offset: Long) : Frame

    /** A piece of the attachment of [msgId]: the bytes that stand at [offset]. */
    class Chunk(val msgId: String, val offset: Long, val data: ByteArray) : Frame {
        override fun equals(other: Any?) =
            other is Chunk && msgId == other.msgId && offset == other.offset && data.contentEquals(other.data)

        override fun hashCode() = 31 * (31 * msgId.hashCode() + offset.hashCode()) + data.contentHashCode()
    }

    /** The peer received the message [msgId], or what was said of it in an [Opened]. */
    data class Ack(val msgId: String) : Frame

    /**
     * The message [msgId] is to be deleted on both sides. [mine] tells which of the two
     * directions it belongs to: true if whoever sends this frame wrote the message. With
     * [quiet], nothing is to be left in its place to say that there was one.
     */
    data class Delete(val msgId: String, val mine: Boolean, val quiet: Boolean = false) : Frame

    /** The peer did what a [Delete] with the same fields asked, or had nothing to delete. */
    data class Deleted(val msgId: String, val mine: Boolean) : Frame

    /**
     * The sender put [emoji] on the message [msgId], in place of what it had put there before;
     * null takes it off. [mine] is true if whoever sends this frame wrote the message.
     */
    data class React(val msgId: String, val mine: Boolean, val emoji: String?) : Frame

    /** The peer took note of a [React] with the same fields, or had no such message. */
    data class Reacted(val msgId: String, val mine: Boolean, val emoji: String?) : Frame

    /**
     * The sender changed what its message [msgId] says to [text]. Taken only shortly after the
     * message was written, see [ChatMessage.EDIT_WINDOW_MS].
     */
    /**
     * Who is in the group [id] and what it is called, from whoever made it: [rev] counts the
     * times that changed. With [closed], the group is over for whoever receives this.
     * [timer] is how long what is written in it stays from now on.
     */
    data class Group(
        val id: String,
        val name: String,
        val rev: Long,
        val members: List<GroupMember>,
        val closed: Boolean = false,
        val timer: MessageTimer? = null,
    ) : Frame

    /** In answer to a [Group]: it was read, as it stood at [rev]. */
    data class GroupSeen(val id: String, val rev: Long) : Frame

    /**
     * To whoever made the group [id]: with [accept], the sender is in, and the others reach it
     * at [onion]; without, it is not, or no longer.
     */
    data class GroupJoin(val id: String, val accept: Boolean, val onion: String?) : Frame

    /**
     * Something written in a group, sent to each of the others. [reply] is the message it
     * answers and [replyBy] who wrote that one: in a group, "mine or yours" says too little.
     * With a [timer], one that each device deletes in time, see [MessageTimer]; with [once],
     * one that each of them looks at once.
     */
    data class GroupText(
        val group: String,
        val msgId: String,
        val text: String,
        val timestamp: Long,
        val reply: String? = null,
        val replyBy: String? = null,
        val timer: MessageTimer? = null,
        val once: Boolean = false,
    ) : Frame

    /**
     * A message with an attachment written in a group, announced to each of the others as a
     * [Media] is, with [replyBy] as for a [GroupText]: only the id of what it answers counts in
     * [media]. Its bytes are asked for and sent as any others, with [Want] and [Chunk], and a
     * [GroupAck] says that they are all there.
     */
    data class GroupMedia(val group: String, val media: Media, val replyBy: String? = null) : Frame

    /**
     * The screen of whoever sends this was captured while the group was on it, see [Captured]:
     * said to each of the others, and answered like a [GroupText].
     */
    data class GroupCaptured(val group: String, val msgId: String, val timestamp: Long, val timer: MessageTimer?, val what: Capture) : Frame

    /** In answer to a [GroupText] or a [GroupCaptured]: it arrived. */
    data class GroupAck(val group: String, val msgId: String) : Frame

    /** Whoever wrote the message [msgId] of a group deleted it; [quiet] as for a [Delete]. */
    data class GroupDelete(val group: String, val msgId: String, val quiet: Boolean = false) : Frame

    data class GroupDeleted(val group: String, val msgId: String) : Frame

    /**
     * Whoever sends it put [emoji] on the message [msgId] of a group, which [by] wrote; null
     * takes off what it had put. Answered by a [GroupReacted] that says the same.
     */
    data class GroupReact(val group: String, val msgId: String, val by: String, val emoji: String?) : Frame

    data class GroupReacted(val group: String, val msgId: String, val by: String, val emoji: String?) : Frame

    /**
     * Whoever sends it changed what its message [msgId] of a group says to [text]. Answered by
     * a [GroupEdited] that says the same, taken or not: nothing more is to be said of it.
     */
    data class GroupEdit(val group: String, val msgId: String, val text: String) : Frame

    data class GroupEdited(val group: String, val msgId: String, val text: String) : Frame

    data class Edit(val msgId: String, val text: String) : Frame

    /** In answer to an [Edit] with the same fields: whether the message now says so, or [done] is false. */
    data class Edited(val msgId: String, val text: String, val done: Boolean) : Frame

    /**
     * Nothing: sent so that someone watching the network cannot tell when something is said,
     * see [P2pNode.cover]. [answer] asks for one back, as a message gets a word that it arrived;
     * [fill] is how much of nothing it carries.
     */
    data class Pad(val answer: Boolean, val fill: Int = 0) : Frame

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

    /**
     * What is being written right now, shown as it is typed and never sent as a message:
     * nothing of it is kept on either side. An empty one takes it off the screen.
     */
    data class Live(val text: String) : Frame

    /** In answer to the first [Live] of a run: it is on the screen of whoever says so. */
    data object LiveShown : Frame

    /**
     * Asks whoever gets it to talk, in the call [id]. [commit] binds its sender to a number it
     * only says once the other side said its own, see [CallCode]. With [line], it can open a link
     * of its own for the call.
     */
    data class CallRing(val id: String, val commit: String, val line: Boolean = false) : Frame

    /**
     * In answer to a [CallRing] that offers a line: yes, open it. Said back by whoever called
     * when it could not: the call goes on over the link there is.
     */
    data class CallLine(val id: String) : Frame

    /** In answer to a [CallRing]: yes, with the number whoever answers adds to the code. */
    data class CallAccept(val id: String, val nonce: String) : Frame

    /** In answer to a [CallAccept]: the number the [CallRing] was bound to. From there on the two hear each other. */
    data class CallOpen(val id: String, val nonce: String) : Frame

    /** The call [id] is over, or will not be: [why] says which. */
    data class CallEnd(val id: String, val why: Call.End) : Frame

    /** Asks whoever gets it into the live session [id], where what is said goes after [ttlMs]. */
    data class SessionAsk(val id: String, val ttlMs: Long) : Frame

    /** In answer to a [SessionAsk]: yes. */
    data class SessionJoin(val id: String) : Frame

    /** Something said in the live session [id]: kept in memory alone, and not for long. */
    data class SessionSay(val id: String, val msgId: String, val text: String) : Frame {
        /** Never what was said. */
        override fun toString(): String = "SessionSay($id, $msgId)"
    }

    /** The live session [id] is over, or will not be: [why] says which. */
    data class SessionEnd(val id: String, val why: LiveSession.End) : Frame

    /**
     * What the microphone took, in the call that is open on the link it comes over: packets
     * of sound, in the order they were made. Bytes, like a [Chunk]: sound is much, and often.
     */
    class CallSound(val packets: List<ByteArray>) : Frame {
        override fun equals(other: Any?): Boolean =
            other is CallSound && packets.size == other.packets.size && packets.indices.all { packets[it].contentEquals(other.packets[it]) }

        override fun hashCode(): Int = packets.fold(0) { hash, packet -> 31 * hash + packet.contentHashCode() }
    }

    /**
     * In answer to a link that came with the proof of a move, see [Succession]: it was taken,
     * and need not be shown to this contact again.
     */
    data object MovedSeen : Frame

    data object Ping : Frame

    data object Pong : Frame

    /** A frame from a newer version of the app. */
    data class Unknown(val type: String) : Frame
}

/**
 * A frame is UTF-8 JSON with a "t" field naming its type; all but a [Frame.Chunk], which is
 * bytes with a few more ahead to say where they belong, since writing bytes as text would make
 * them a third longer. Frames only travel inside a [PeerLink], which encrypts them: none is
 * ever sent in the clear.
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
                json.put("t", if (frame.once == null) "text" else "text_once")
                    .put("id", frame.msgId).put("text", frame.text).put("ts", frame.timestamp)
                frame.timer?.sentMs?.let { json.put("ttl", it) }
                frame.timer?.seenMs?.let { json.put("ttl_seen", it) }
                extras(json, frame.once, frame.reply)
            }
            is Frame.Timer -> json.put("t", "timer").put("ttl", frame.timer?.sentMs ?: 0)
                .put("ttl_seen", frame.timer?.seenMs ?: 0).put("at", frame.setAt)

            is Frame.Media -> {
                json.put("t", if (frame.once == null) "media" else "media_once")
                media(json, frame)
                extras(json, frame.once, frame.reply)
            }
            is Frame.GroupMedia -> {
                json.put("t", "gmedia").put("g", frame.group)
                media(json, frame.media)
                if (frame.media.once != null) json.put("once", true)
                val reply = frame.media.reply
                if (reply != null && frame.replyBy != null) json.put("re", reply.msgId).put("re_by", frame.replyBy)
            }
            is Frame.Opened -> json.put("t", "opened").put("id", frame.msgId)
            is Frame.Captured -> {
                json.put("t", "captured").put("id", frame.msgId).put("ts", frame.timestamp).put("what", frame.what.name.lowercase())
                frame.timer?.sentMs?.let { json.put("ttl", it) }
                frame.timer?.seenMs?.let { json.put("ttl_seen", it) }
            }
            is Frame.Want -> json.put("t", "want").put("id", frame.msgId).put("off", frame.offset)
            is Frame.Chunk -> {
                val id = frame.msgId.toByteArray(Charsets.UTF_8)
                require(id.size <= 255) { "Message id too long" }
                return ByteBuffer.allocate(CHUNK_HEADER_BYTES + id.size + frame.data.size)
                    .put(CHUNK_MARK).put(id.size.toByte()).put(id).putLong(frame.offset).put(frame.data).array()
            }

            is Frame.CallSound -> {
                require(frame.packets.size <= MAX_SOUND_PACKETS && frame.packets.all { it.size <= MAX_SOUND_BYTES }) { "Too much sound for a frame" }
                val buffer = ByteBuffer.allocate(1 + frame.packets.sumOf { 2 + it.size }).put(SOUND_MARK)
                for (packet in frame.packets) buffer.putShort(packet.size.toShort()).put(packet)
                return buffer.array()
            }

            is Frame.Ack -> json.put("t", "ack").put("id", frame.msgId)
            is Frame.Delete -> json.put("t", "del").put("id", frame.msgId).put("mine", frame.mine).apply { if (frame.quiet) put("q", true) }
            is Frame.Deleted -> json.put("t", "deleted").put("id", frame.msgId).put("mine", frame.mine)
            is Frame.React -> json.put("t", "react").put("id", frame.msgId).put("mine", frame.mine).put("emoji", frame.emoji ?: "")
            is Frame.Reacted -> json.put("t", "reacted").put("id", frame.msgId).put("mine", frame.mine).put("emoji", frame.emoji ?: "")
            is Frame.Group -> json.put("t", "group").put("g", frame.id).put("name", frame.name).put("rev", frame.rev)
                .put("closed", frame.closed).put("ttl", frame.timer?.sentMs ?: 0).put("ttl_seen", frame.timer?.seenMs ?: 0)
                .put("m", JSONArray().also { members -> frame.members.forEach { members.put(Groups.member(it)) } })
            is Frame.GroupSeen -> json.put("t", "gseen").put("g", frame.id).put("rev", frame.rev)
            is Frame.GroupJoin -> json.put("t", "gjoin").put("g", frame.id).put("ok", frame.accept).put("onion", frame.onion.orEmpty())
            is Frame.GroupText -> {
                // One that goes in time, or is looked at once, has another name: a version that
                // knows nothing of that leaves it alone, where it would have kept it for good.
                json.put("t", if (frame.once) "gonce" else if (frame.timer == null) "gtext" else "gtimed")
                    .put("g", frame.group).put("id", frame.msgId).put("text", frame.text).put("ts", frame.timestamp)
                frame.timer?.sentMs?.let { json.put("ttl", it) }
                frame.timer?.seenMs?.let { json.put("ttl_seen", it) }
                if (frame.reply != null && frame.replyBy != null) json.put("re", frame.reply).put("re_by", frame.replyBy)
            }
            is Frame.GroupCaptured -> {
                json.put("t", "gcap").put("g", frame.group).put("id", frame.msgId).put("ts", frame.timestamp)
                    .put("what", frame.what.name.lowercase())
                frame.timer?.sentMs?.let { json.put("ttl", it) }
                frame.timer?.seenMs?.let { json.put("ttl_seen", it) }
            }
            is Frame.GroupAck -> json.put("t", "gack").put("g", frame.group).put("id", frame.msgId)
            is Frame.GroupDelete -> json.put("t", "gdel").put("g", frame.group).put("id", frame.msgId).put("q", frame.quiet)
            is Frame.GroupDeleted -> json.put("t", "gdeleted").put("g", frame.group).put("id", frame.msgId)
            is Frame.Edit -> json.put("t", "edit").put("id", frame.msgId).put("text", frame.text)
            is Frame.Edited -> json.put("t", "edited").put("id", frame.msgId).put("text", frame.text).put("ok", frame.done)
            is Frame.Pad -> json.put("t", "pad").put("re", frame.answer).put("x", "x".repeat(frame.fill.coerceIn(0, MAX_FILL)))
            is Frame.Address -> json.put("t", "addr").put("onion", frame.onion ?: "").put("invite", frame.invite ?: "")
            is Frame.Live -> json.put("t", "live").put("text", frame.text)
            Frame.LiveShown -> json.put("t", "live_shown")
            is Frame.CallRing -> json.put("t", "call").put("id", frame.id).put("c", frame.commit).also { if (frame.line) it.put("line", true) }
            is Frame.CallLine -> json.put("t", "call_line").put("id", frame.id)
            is Frame.CallAccept -> json.put("t", "call_ok").put("id", frame.id).put("n", frame.nonce)
            is Frame.CallOpen -> json.put("t", "call_go").put("id", frame.id).put("n", frame.nonce)
            is Frame.CallEnd -> json.put("t", "call_end").put("id", frame.id).put("why", frame.why.name.lowercase())
            is Frame.SessionAsk -> json.put("t", "sess").put("id", frame.id).put("ttl", frame.ttlMs)
            is Frame.SessionJoin -> json.put("t", "sess_ok").put("id", frame.id)
            is Frame.SessionSay -> json.put("t", "sess_say").put("id", frame.id).put("m", frame.msgId).put("text", frame.text)
            is Frame.SessionEnd -> json.put("t", "sess_end").put("id", frame.id).put("why", frame.why.name.lowercase())
            Frame.MovedSeen -> json.put("t", "moved_seen")
            Frame.Ping -> json.put("t", "ping")
            Frame.Pong -> json.put("t", "pong")
            is Frame.GroupReact -> json.put("t", "greact").put("g", frame.group).put("id", frame.msgId).put("by", frame.by).put("emoji", frame.emoji ?: "")
            is Frame.GroupReacted -> json.put("t", "greacted").put("g", frame.group).put("id", frame.msgId).put("by", frame.by).put("emoji", frame.emoji ?: "")
            is Frame.GroupEdit -> json.put("t", "gedit").put("g", frame.group).put("id", frame.msgId).put("text", frame.text)
            is Frame.GroupEdited -> json.put("t", "gedited").put("g", frame.group).put("id", frame.msgId).put("text", frame.text)
            is Frame.Unknown -> json.put("t", frame.type)
        }
        return json.toString().toByteArray(Charsets.UTF_8)
    }

    @Throws(IOException::class)
    fun decode(bytes: ByteArray): Frame {
        if (bytes.isNotEmpty() && bytes[0] == CHUNK_MARK) return chunk(bytes)
        if (bytes.isNotEmpty() && bytes[0] == SOUND_MARK) return sound(bytes)
        try {
            val json = JSONObject(String(bytes, Charsets.UTF_8))
            return when (val type = json.getString("t")) {
                // One to be looked at once goes by another name: a version that knows nothing of
                // it leaves it alone, where it would have shown it like any other.
                "text", "text_once" -> Frame.Text(
                    json.getString("id"), json.getString("text"), json.getLong("ts"), timer(json),
                    if (type == "text_once") Once.of(json.optLong("show")) else null, reply(json),
                )
                "timer" -> Frame.Timer(timer(json), json.getLong("at"))
                "opened" -> Frame.Opened(json.getString("id"))
                "media", "media_once" ->
                    media(json, if (type == "media_once") Once.of(json.optLong("show")) else null, reply(json)) ?: Frame.Unknown(type)
                "captured" -> {
                    val what = Capture.entries.firstOrNull { it.name.lowercase() == json.optString("what") }
                        ?: return Frame.Unknown(type)
                    Frame.Captured(json.getString("id"), json.getLong("ts"), timer(json), what)
                }
                "want" -> Frame.Want(json.getString("id"), json.getLong("off"))
                "ack" -> Frame.Ack(json.getString("id"))
                "del" -> Frame.Delete(json.getString("id"), json.getBoolean("mine"), json.optBoolean("q"))
                "deleted" -> Frame.Deleted(json.getString("id"), json.getBoolean("mine"))
                // An emoji that cannot stand as a reaction counts as none: see [Reaction.clean].
                "react" -> Frame.React(json.getString("id"), json.getBoolean("mine"), Reaction.clean(json.optString("emoji")))
                "reacted" -> Frame.Reacted(json.getString("id"), json.getBoolean("mine"), Reaction.clean(json.optString("emoji")))
                "group", "gseen", "gjoin", "gtext", "gtimed", "gonce", "gcap", "gmedia", "gack", "gdel", "gdeleted", "greact", "greacted", "gedit", "gedited" -> {
                    val group = json.getString("g")
                    // Not the id of a group: nothing to do with it.
                    if (!Groups.isId(group)) return Frame.Unknown(type)
                    when (type) {
                        "group" -> Frame.Group(
                            group, Groups.cleanName(json.optString("name")).orEmpty(), json.optLong("rev"),
                            Groups.members(json.optJSONArray("m") ?: JSONArray()) ?: return Frame.Unknown(type),
                            json.optBoolean("closed"), timer(json),
                        )
                        "gseen" -> Frame.GroupSeen(group, json.optLong("rev"))
                        "gjoin" -> Frame.GroupJoin(group, json.optBoolean("ok"), json.optString("onion").takeIf(Onion::isValid))
                        "gtext", "gtimed", "gonce" -> {
                            val by = json.optString("re_by").take(MAX_ID_LENGTH).ifEmpty { null }
                            Frame.GroupText(
                                group, json.getString("id").take(MAX_ID_LENGTH), json.getString("text"), json.getLong("ts"),
                                // An answer to nobody's message is an answer to nothing.
                                json.optString("re").take(MAX_ID_LENGTH).ifEmpty { null }.takeIf { by != null }, by,
                                // Said to go in time and not when: not one to keep for good.
                                if (type == "gtimed") timer(json) ?: return Frame.Unknown(type) else if (type == "gonce") timer(json) else null,
                                type == "gonce",
                            )
                        }
                        "gmedia" -> {
                            val by = json.optString("re_by").take(MAX_ID_LENGTH).ifEmpty { null }
                            val answered = json.optString("re").take(MAX_ID_LENGTH).ifEmpty { null }?.takeIf { by != null }
                            val media = media(json, if (json.optBoolean("once")) Once() else null, answered?.let { Reply(it, outgoing = false) })
                                ?: return Frame.Unknown(type)
                            Frame.GroupMedia(group, media.copy(msgId = media.msgId.take(MAX_ID_LENGTH)), by.takeIf { answered != null })
                        }
                        "gcap" -> Frame.GroupCaptured(
                            group, json.getString("id").take(MAX_ID_LENGTH), json.getLong("ts"), timer(json),
                            Capture.entries.firstOrNull { it.name.lowercase() == json.optString("what") } ?: return Frame.Unknown(type),
                        )
                        "gack" -> Frame.GroupAck(group, json.getString("id"))
                        "gdel" -> Frame.GroupDelete(group, json.getString("id"), json.optBoolean("q"))
                        "gedit" -> Frame.GroupEdit(group, json.getString("id").take(MAX_ID_LENGTH), json.getString("text"))
                        "gedited" -> Frame.GroupEdited(group, json.getString("id").take(MAX_ID_LENGTH), json.getString("text"))
                        "greact" -> Frame.GroupReact(
                            group, json.getString("id").take(MAX_ID_LENGTH), json.getString("by").take(MAX_ID_LENGTH), Reaction.clean(json.optString("emoji")),
                        )
                        "greacted" -> Frame.GroupReacted(
                            group, json.getString("id").take(MAX_ID_LENGTH), json.getString("by").take(MAX_ID_LENGTH), Reaction.clean(json.optString("emoji")),
                        )
                        else -> Frame.GroupDeleted(group, json.getString("id"))
                    }
                }
                "edit" -> Frame.Edit(json.getString("id"), json.getString("text"))
                "edited" -> Frame.Edited(json.getString("id"), json.getString("text"), json.optBoolean("ok"))
                "pad" -> Frame.Pad(json.optBoolean("re"), json.optString("x").length)
                "addr" -> Frame.Address(json.optString("onion").ifEmpty { null }, json.optString("invite").ifEmpty { null })
                "live" -> Frame.Live(json.optString("text").take(LiveText.MAX_LENGTH))
                "live_shown" -> Frame.LiveShown
                "call" -> Frame.CallRing(json.getString("id").take(MAX_ID_LENGTH), json.optString("c").take(MAX_NONCE_LENGTH), json.optBoolean("line"))
                "call_line" -> Frame.CallLine(json.getString("id").take(MAX_ID_LENGTH))
                "call_ok" -> Frame.CallAccept(json.getString("id").take(MAX_ID_LENGTH), json.optString("n").take(MAX_NONCE_LENGTH))
                "call_go" -> Frame.CallOpen(json.getString("id").take(MAX_ID_LENGTH), json.optString("n").take(MAX_NONCE_LENGTH))
                "call_end" -> Frame.CallEnd(
                    json.getString("id").take(MAX_ID_LENGTH),
                    // Why matters little: over is over.
                    Call.End.entries.firstOrNull { it.name.lowercase() == json.optString("why") } ?: Call.End.HUNG_UP,
                )
                "sess" -> Frame.SessionAsk(json.getString("id").take(MAX_ID_LENGTH), json.optLong("ttl"))
                "sess_ok" -> Frame.SessionJoin(json.getString("id").take(MAX_ID_LENGTH))
                "sess_say" -> Frame.SessionSay(
                    json.getString("id").take(MAX_ID_LENGTH), json.getString("m").take(MAX_ID_LENGTH),
                    json.optString("text").take(P2pNode.MAX_TEXT),
                )
                "sess_end" -> Frame.SessionEnd(
                    json.getString("id").take(MAX_ID_LENGTH),
                    LiveSession.End.entries.firstOrNull { it.name.lowercase() == json.optString("why") } ?: LiveSession.End.CLOSED,
                )
                "moved_seen" -> Frame.MovedSeen
                "ping" -> Frame.Ping
                "pong" -> Frame.Pong
                else -> Frame.Unknown(type)
            }
        } catch (e: JSONException) {
            throw IOException("Malformed frame", e)
        }
    }

    /** A [Frame.Chunk]: the mark, how long the id is, the id, where the bytes stand, the bytes. */
    private fun chunk(bytes: ByteArray): Frame.Chunk {
        if (bytes.size < CHUNK_HEADER_BYTES) throw IOException("Malformed frame")
        val idLength = bytes[1].toInt() and 0xff
        if (bytes.size < CHUNK_HEADER_BYTES + idLength) throw IOException("Malformed frame")
        val buffer = ByteBuffer.wrap(bytes, 2 + idLength, bytes.size - 2 - idLength)
        val offset = buffer.getLong()
        if (offset < 0) throw IOException("Malformed frame")
        return Frame.Chunk(String(bytes, 2, idLength, Charsets.UTF_8), offset, ByteArray(buffer.remaining()).also(buffer::get))
    }

    /** A [Frame.CallSound]: the mark, then each packet with its length ahead. */
    private fun sound(bytes: ByteArray): Frame.CallSound {
        val buffer = ByteBuffer.wrap(bytes, 1, bytes.size - 1)
        val packets = ArrayList<ByteArray>()
        while (buffer.hasRemaining()) {
            if (buffer.remaining() < 2 || packets.size == MAX_SOUND_PACKETS) throw IOException("Malformed frame")
            val length = buffer.getShort().toInt() and 0xffff
            if (length > MAX_SOUND_BYTES || length > buffer.remaining()) throw IOException("Malformed frame")
            packets += ByteArray(length).also(buffer::get)
        }
        return Frame.CallSound(packets)
    }

    /** How many packets of sound one frame carries at most, and how long each can be: the longest Opus makes. */
    const val MAX_SOUND_PACKETS = 16
    const val MAX_SOUND_BYTES = 1275
    private const val SOUND_MARK: Byte = 2

    /** Room for 32 bytes in base64, and no more. */
    private const val MAX_NONCE_LENGTH = 64

    /** What a chunk starts with. JSON starts with a brace: one cannot be taken for the other. */
    private const val CHUNK_MARK: Byte = 1

    /** The mark, the length of the id, and where the bytes stand. */
    private const val CHUNK_HEADER_BYTES = 2 + 8

    /** More than a SHA-256 takes, written as text. */
    private const val MAX_HASH_LENGTH = 64

    /** What a frame that announces an attachment says of it. */
    private fun media(json: JSONObject, frame: Frame.Media) {
        json.put("id", frame.msgId).put("ts", frame.timestamp)
            .put("kind", frame.kind.name.lowercase()).put("size", frame.size).put("hash", frame.hash)
            .put("dur", frame.durationMs).put("w", frame.width).put("h", frame.height)
        if (frame.name.isNotEmpty()) json.put("name", frame.name)
        // Said only of what was not taken in the app, as nothing was before this was said.
        if (frame.imported) json.put("src", "phone")
        frame.timer?.sentMs?.let { json.put("ttl", it) }
        frame.timer?.seenMs?.let { json.put("ttl_seen", it) }
    }

    /** The attachment a frame announces; null for a kind from a newer version, which is left alone. */
    private fun media(json: JSONObject, once: Once?, reply: Reply?): Frame.Media? {
        val kind = Attachment.Kind.entries.firstOrNull { it.name.lowercase() == json.optString("kind") } ?: return null
        return Frame.Media(
            json.getString("id"), json.getLong("ts"), timer(json), kind, json.getLong("size"),
            json.getString("hash").take(MAX_HASH_LENGTH),
            json.optLong("dur").coerceIn(0, Attachment.MAX_DURATION_MS),
            json.optInt("w").coerceIn(0, Attachment.MAX_SIDE),
            json.optInt("h").coerceIn(0, Attachment.MAX_SIDE),
            once, reply,
            Attachment.cleanName(json.optString("name")), json.optString("src") == "phone",
        )
    }

    /** What a message can have besides what it says: looked at once, and an answer to another. */
    private fun extras(json: JSONObject, once: Once?, reply: Reply?) {
        once?.let { json.put("show", it.visibleMs ?: 0) }
        reply?.let { json.put("re", it.msgId).put("re_mine", it.outgoing) }
    }

    /** The message a frame says it answers; null when it says none. */
    private fun reply(json: JSONObject): Reply? =
        json.optString("re").take(MAX_ID_LENGTH).ifEmpty { null }?.let { Reply(it, json.optBoolean("re_mine")) }

    /** The most nothing a [Frame.Pad] carries: about what a few lines of words take. */
    const val MAX_FILL = 1_500

    /** More than the id of a message takes. */
    const val MAX_ID_LENGTH = 64

    /** The timer a frame carries, brought within what is accepted; null when it has none. */
    private fun timer(json: JSONObject) = MessageTimer.of(json.optLong("ttl"), json.optLong("ttl_seen"))
}
