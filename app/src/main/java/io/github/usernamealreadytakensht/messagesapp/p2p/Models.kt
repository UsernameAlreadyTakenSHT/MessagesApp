package io.github.usernamealreadytakensht.messagesapp.p2p

/**
 * Who a device is: an id derived from its public key (see [Keys.fingerprint]) and a display
 * name. The id cannot be chosen or copied; the name can.
 */
data class Identity(val id: String, val name: String)

/** The ways two devices can be linked, in order of preference. */
enum class Transport {
    LAN, BLUETOOTH, TOR, INTERNET;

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
) {
    /** The name to show: the user's own for this peer if there is one, else the peer's. */
    val shownName: String get() = nickname ?: name
}

/**
 * A message deleted here that the peer has not been told about yet: its id, and whether this
 * device was the one that wrote it.
 */
data class Deletion(val msgId: String, val outgoing: Boolean)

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
) {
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
}
