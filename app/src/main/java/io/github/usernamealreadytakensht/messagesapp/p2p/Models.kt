package io.github.usernamealreadytakensht.messagesapp.p2p

/**
 * Who a device is: an id derived from its public key (see [Keys.fingerprint]) and a display
 * name. The id cannot be chosen or copied; the name can.
 */
data class Identity(val id: String, val name: String)

/** The ways two devices can be linked, in order of preference. */
enum class Transport { LAN, BLUETOOTH, INTERNET }

enum class LinkState { DISCONNECTED, CONNECTING, CONNECTED }

/**
 * A peer as the app knows it.
 *
 * @property routes the ways discovery says it can be reached right now.
 * @property linkedVia the transport carrying the open link, if there is one.
 * @property isContact it proved its identity at least once, or the user added it: it is kept
 *   when out of reach.
 * @property isVerified the user got this id from the person, not just from the network: the
 *   name shown really is theirs.
 */
data class PeerInfo(
    val id: String,
    val name: String,
    val state: LinkState = LinkState.DISCONNECTED,
    val routes: Map<Transport, Route> = emptyMap(),
    val linkedVia: Transport? = null,
    val isContact: Boolean = false,
    val isVerified: Boolean = false,
)

data class ChatMessage(
    val id: String,
    val peerId: String,
    val text: String,
    val timestamp: Long,
    val outgoing: Boolean,
    val status: Status,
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
