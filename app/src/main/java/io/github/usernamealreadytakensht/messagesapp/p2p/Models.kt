package io.github.usernamealreadytakensht.messagesapp.p2p

/**
 * Who a device is: an id derived from its public key (see [Keys.fingerprint]) and a display
 * name. The id cannot be chosen or copied; the name can.
 */
/**
 * @property was the ids it proved it comes after, oldest first: a profile that moved to
 *   another device has another key there, see [Succession].
 */
data class Identity(val id: String, val name: String, val was: List<String> = emptyList())

/** The ways two devices can be linked, in order of preference. */
enum class Transport {
    LAN, BLUETOOTH, TOR;

    /** Whether this transport only reaches devices nearby, which discovery has to see first. */
    val isLocal: Boolean get() = this == LAN || this == BLUETOOTH
}

enum class LinkState { DISCONNECTED, CONNECTING, CONNECTED }

/**
 * A peer as the app knows it.
 *
 * @property routes the ways discovery says it can be reached right now.
 * @property linkedVia the transport carrying the open link, if there is one.
 * @property isContact the user added it, reached out to it or accepted its request: it is kept
 *   when out of reach, and dialed.
 * @property isRequest it reached out to this device and the user has not answered yet: neither
 *   a contact nor blocked. Kept until then, never dialed.
 * @property isVerified the user got this id from the person, not just from the network: the
 *   name shown really is theirs.
 * @property nickname what the user chose to call it, in place of the name it gives itself.
 * @property onion where it says it can be reached through Tor, without the `.onion` suffix. Only
 *   a hint on where to dial: the handshake still decides who answered. It tells this to its
 *   contacts alone, over a link.
 * @property invite the address in its link and QR code, which anyone holding them can dial. Tried
 *   when [onion] is not known yet or no longer answers.
 * @property timer how long the messages written to it from now on stay, or null for as long as
 *   anyone likes. The two sides of a conversation share it: whoever changes it tells the other.
 * @property timerSetAt when [timer] was last changed, by whichever side did: the later change
 *   wins. Zero while nobody ever changed it.
 * @property retention what this device keeps of the conversation with it, when that differs from
 *   what it keeps of the others; null to keep what the others keep. Never told to anyone.
 * @property veil whether what it writes stays hidden on this device until it is touched, when
 *   that differs from what is done for the others; null to do as for the others. Never told to
 *   anyone.
 */
data class PeerInfo(
    val id: String,
    val name: String,
    val state: LinkState = LinkState.DISCONNECTED,
    val routes: Map<Transport, Route> = emptyMap(),
    val linkedVia: Transport? = null,
    val isContact: Boolean = false,
    val isRequest: Boolean = false,
    val isVerified: Boolean = false,
    val onion: String? = null,
    val nickname: String? = null,
    val invite: String? = null,
    val timer: MessageTimer? = null,
    val timerSetAt: Long = 0,
    val retention: Retention? = null,
    val veil: Boolean? = null,
) {
    /** The name to show: the user's own for this peer if there is one, else the peer's. */
    val shownName: String get() = nickname ?: name
}

/**
 * How long a message stays, the same on both devices. Two clocks, set apart from one another:
 * either can be left out, and with both the message goes with the first that runs out.
 *
 * @property sentMs the time it is left from leaving and arriving, seen or not: each device
 *   counts from then on its own. Null for no such clock.
 * @property seenMs the time it is left from being seen by whoever it was written to, on whose
 *   device it then goes, taking the writer's copy with it. Null for no such clock.
 */
data class MessageTimer(val sentMs: Long? = null, val seenMs: Long? = null) {
    companion object {
        const val MIN_MS = 1_000L
        const val MAX_MS = 5 * 366L * 24 * 3_600_000

        /**
         * A timer within what is accepted from anyone. A time that is null, zero or less is a
         * clock left out, and with both left out there is no timer: null.
         */
        fun of(sentMs: Long?, seenMs: Long?): MessageTimer? {
            val sent = sentMs?.takeIf { it > 0 }?.coerceIn(MIN_MS, MAX_MS)
            val seen = seenMs?.takeIf { it > 0 }?.coerceIn(MIN_MS, MAX_MS)
            return if (sent == null && seen == null) null else MessageTimer(sent, seen)
        }
    }
}

/**
 * What this device keeps of every conversation, whatever the other side does with its own copy.
 *
 * @property maxAgeMs messages written longer ago than this are deleted, or null to keep them.
 * @property maxCount each conversation keeps this many, the latest, or null to keep them all.
 */
data class Retention(val maxAgeMs: Long? = null, val maxCount: Int? = null)

/** What is kept of a call: how it ended, and how long the two heard each other, or null if they never did. */
data class CallNote(val end: Call.End, val lastedMs: Long? = null)

/**
 * Something done here to a message that the peer has not been told about yet: its id, and
 * whether this device was the one that wrote it. The message was deleted; or, with [opened],
 * it was one to be looked at once, and it was. With [quiet], nothing is to say in its place
 * that there was a message: for a conversation that was emptied, and for what time took.
 */
data class Deletion(
    val msgId: String,
    val outgoing: Boolean,
    val opened: Boolean = false,
    val quiet: Boolean = false,
    /** The group the message was written in, when it was in one: see [Group]. */
    val group: String? = null,
)

/**
 * Set on a message that is looked at once: it stays closed in the conversation until whoever
 * it was written to opens it, and what it says is gone when they close it. Its writer keeps
 * nothing of it once it arrived, and is told when it was opened.
 *
 * Like every deletion here, the peer's app does it: nothing can force a device that runs
 * something else to forget what it received.
 *
 * @property visibleMs a time its writer chose for it to stay open, as older versions of the
 *   app sent; none is chosen any more and none is followed, see the screen that shows it.
 * @property opened whether whoever it was written to opened it.
 */
data class Once(val visibleMs: Long? = null, val opened: Boolean = false) {
    companion object {
        const val MIN_MS = 1_000L
        const val MAX_MS = 300_000L

        /** One within what is accepted from anyone; a time that is null, zero or less is none. */
        fun of(visibleMs: Long?) = Once(visibleMs?.takeIf { it > 0 }?.coerceIn(MIN_MS, MAX_MS))
    }
}

/**
 * The message another one answers: its id, and whether this device wrote it. Only where to
 * find it, never what it says: a message that was deleted is not kept alive by its answers,
 * and nobody can be made to have said what they did not.
 */
data class Reply(val msgId: String, val outgoing: Boolean)

/**
 * What is put on a message to answer it without words: one emoji. Each of the two people of a
 * conversation has one at most on a message, and putting another takes the place of the first.
 */
/** What is written live: shown to the other side as it is typed, never sent as a message, kept nowhere. */
object LiveText {
    /** No more of it is shown than this. */
    const val MAX_LENGTH = 2000
}

object Reaction {
    /** More than the longest emoji takes: a family of four, each with a skin tone. */
    const val MAX_LENGTH = 40

    /**
     * [emoji] if it can stand as a reaction, else null. Whatever the other side runs, words do
     * not get written on someone's message this way: no letter, no space, nothing long.
     */
    fun clean(emoji: String?): String? =
        emoji?.takeIf { it.isNotEmpty() && it.length <= MAX_LENGTH && it.none { c -> c.isLetter() || c.isWhitespace() || c.isISOControl() } }
}

data class ChatMessage(
    val id: String,
    val peerId: String,
    val text: String,
    val timestamp: Long,
    val outgoing: Boolean,
    val status: Status,
    /**
     * Whether the message travelled encrypted: true once it went over an encrypted link, false
     * while it has not left yet, null for a message from before links were encrypted, which
     * may have travelled in the clear and is never said to be protected.
     */
    val encrypted: Boolean? = false,
    /** How long it stays once its time runs, as its writer had it; null for a message that stays. */
    val timer: MessageTimer? = null,
    /** When this device deletes it, once that is known: see [MessageTimer]. */
    val expiresAt: Long? = null,
    /** Whether the user saw it. Only a message from the peer can be waiting to be seen. */
    val seen: Boolean = true,
    /** The picture, film or voice it carries, if any. */
    val attachment: Attachment? = null,
    /**
     * Set on what stands in a conversation in place of words to say that its writer's screen
     * was captured while the conversation was on it.
     */
    val capture: Capture? = null,
    /** Set on a message that is looked at once, see [Once]. */
    val once: Once? = null,
    /** The message of the same conversation this one answers, if any. */
    val reply: Reply? = null,
    /** The emoji whoever uses this device put on it, if any, see [Reaction]. */
    val reaction: String? = null,
    /** The emoji the peer put on it, if any. */
    val peerReaction: String? = null,
    /** Whether the peer still has to be told what [reaction] became. */
    val reactionOwed: Boolean = false,
    /**
     * Set on what stands in a conversation in place of words to say that how long messages
     * stay was changed, by whoever [outgoing] says: [timer] is what it was changed to. Each
     * device writes its own, and none travels.
     */
    val timerNote: Boolean = false,
    /** Whether its writer changed what it says after sending it, and the other side has it so. */
    val edited: Boolean = false,
    /**
     * What it said before its writer changed it here, for as long as the peer has not said it
     * took the change: what it goes back to saying if the peer refuses. Null when nothing waits.
     */
    val unedited: String? = null,
    /** Its writer deleted it: only the line that says so is left, see [entombed]. */
    val deleted: Boolean = false,
    /**
     * Set on what stands in a conversation to say that the contact moved to another device,
     * and has another key since. Written here, it does not travel.
     */
    val movedNote: Boolean = false,
    /** In a group, who wrote it; null for what was written here, and outside of groups. */
    val author: String? = null,
    /** In a group, who of the others has yet to say that it arrived. */
    val waiting: Set<String> = emptySet(),
    /** In a group, the emoji each of the others put on it, by who put it. */
    val reactions: Map<String, String> = emptyMap(),
    /** In a group, who of the others has yet to be told what [reaction] became, at [reactedAt]. */
    val reactionWaiting: Set<String> = emptySet(),
    val reactedAt: Long = 0,
    /** In a group, who of the others has yet to be told that what it says was changed. */
    val editWaiting: Set<String> = emptySet(),
    /** Not something written: there was a call, made here if [outgoing], and this is how it went. */
    val call: CallNote? = null,
) {
    /** Whether it is a line that says something happened, and not something someone wrote. */
    val isLine: Boolean get() = capture != null || timerNote || deleted || movedNote || call != null

    /**
     * What is left in the place of a message its writer deleted: that there was one, when, and
     * nothing of what it said. It goes when the message would have.
     */
    fun entombed(): ChatMessage = copy(
        text = "", attachment = null, once = null, reply = null, reaction = null, peerReaction = null,
        reactionOwed = false, edited = false, unedited = null, deleted = true,
        reactions = emptyMap(), reactionWaiting = emptySet(), reactedAt = 0, editWaiting = emptySet(),
        status = if (outgoing) Status.DELIVERED else status,
    )

    /**
     * Whether its writer can still change what it says at [now]: words alone, written here
     * less than [EDIT_WINDOW_MS] ago. What is looked at once is not theirs to touch any more.
     */
    fun canEditAt(now: Long): Boolean =
        outgoing && !isLine && attachment == null && once == null && text.isNotEmpty() && now - timestamp < EDIT_WINDOW_MS

    /** Written here and not confirmed by the peer: still on its way, as far as this device knows. */
    val isOnItsWay: Boolean get() = outgoing && status != Status.DELIVERED

    /**
     * Whether it is of those that can stay hidden until touched: what the peer wrote, other
     * than what is looked at once, which hides by itself, and what only says a screen was captured.
     */
    val hides: Boolean get() = !outgoing && once == null && !isLine

    /**
     * Whether what a message to be looked at once says has no reason to be here any more: its
     * reader opened it, or it reached them. See [spent].
     */
    val isOver: Boolean get() = once != null && (if (outgoing) status == Status.DELIVERED else once.opened)

    /** The same without what it says: its words gone, and its attachment no longer kept. */
    fun spent(): ChatMessage =
        if (text.isEmpty() && attachment?.file.isNullOrEmpty()) this
        else copy(text = "", attachment = attachment?.copy(file = "", key = ""))

    enum class Status {
        /** Being written to the link. */
        SENDING,

        /** Written to the link; the peer has not confirmed it yet. */
        SENT,

        /** The peer confirmed it received the message. */
        DELIVERED,

        /** Could not be sent. */
        FAILED,

        /** A message from the peer. */
        RECEIVED,
    }

    companion object {
        /** For this long after writing a message, its writer can change what it says. */
        const val EDIT_WINDOW_MS = 60_000L

        /** How much later than that a change is still taken from the peer: the way takes time. */
        const val EDIT_LATE_MS = 60_000L
    }
}

/** Names as people read them: what tells whether two of them pass for one another. */
object Names {
    /** A name without what the eye skips: case, spaces, and the ways one letter can be written. */
    private fun fold(name: String) =
        java.text.Normalizer.normalize(name, java.text.Normalizer.Form.NFKC).filterNot { it.isWhitespace() }.lowercase()

    fun alike(one: String, other: String): Boolean = fold(one).let { it.isNotEmpty() && it == fold(other) }

    /**
     * The contact [peer] could be taken for, if any: someone else, with another key, who goes by
     * the same name, be it the one they gave themselves or the one the user calls them.
     */
    fun namesake(peers: Collection<PeerInfo>, peer: PeerInfo): PeerInfo? = peers.firstOrNull { known ->
        known.isContact && known.id != peer.id &&
            (alike(known.name, peer.name) || known.nickname?.let { alike(it, peer.name) } == true)
    }
}
