package io.github.usernamealreadytakensht.messagesapp.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.usernamealreadytakensht.messagesapp.MessageNotifications
import io.github.usernamealreadytakensht.messagesapp.MessagesApplication
import io.github.usernamealreadytakensht.messagesapp.Profile
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.ContactLink
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth.BluetoothTransport
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MessagesApplication
    private val node = app.node

    /** This device's id: the fingerprint of its public key. */
    val selfId: String = node.id
    val name: StateFlow<String> = app.profileName

    val port: StateFlow<Int?> = app.port
    val bluetooth: StateFlow<BluetoothTransport.Status> = app.bluetoothStatus
    val tor: StateFlow<TorTransport.Status> = app.torStatus

    /** The onion address that goes in this profile's QR code, once Tor is ready and invitations are open. */
    val onion: StateFlow<String?> = app.onion
    val relayAddress: StateFlow<String> = app.relayAddress
    val relayOnline: StateFlow<Boolean> = app.relayOnline

    val peers: StateFlow<List<PeerInfo>> = node.peers
        // Who asks comes first: an answer is expected.
        .map { peers -> peers.values.sortedWith(compareBy({ !it.isRequest }, { it.shownName.lowercase() })) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val messages: StateFlow<Map<String, List<ChatMessage>>> = node.messages

    /** The peer whose conversation is on screen, or null on the peer list. */
    var openPeerId by mutableStateOf<String?>(null)
        private set

    fun openChat(peerId: String) {
        openPeerId = peerId
        app.setReading(peerId)
        // On the application's scope: a connection attempt outlives the screen that asked for it.
        app.scope.launch { node.connectTo(peerId) }
    }

    fun closeChat() {
        openPeerId = null
        app.setReading(null)
    }

    /** The peers with messages not seen yet. */
    val unread: StateFlow<Set<String>> = app.unread

    fun setNickname(peerId: String, nickname: String) = node.setNickname(peerId, nickname)

    /** A name to offer for a new profile. */
    fun suggestName(): String = app.suggestedName

    fun send(text: String) {
        val peerId = openPeerId ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        // Filed right here, in the order typed: two messages in a row must not swap places.
        node.post(peerId, trimmed)
    }

    /** How long the messages exchanged with a contact stay, for both; null for no limit. */
    fun setTimer(peerId: String, timer: MessageTimer?) = node.setTimer(peerId, timer)

    /** What this device keeps of its conversations, see [MessagesApplication.retention]. */
    val retention: StateFlow<Retention> = app.retention

    fun setRetention(retention: Retention) = app.setRetention(retention)

    /** What this device keeps of one conversation, or null for what it keeps of the others. */
    fun setRetention(peerId: String, retention: Retention?) = node.setRetention(peerId, retention)

    /** How long messages stay in the conversations that start from now on. */
    val defaultTimer: StateFlow<MessageTimer?> = app.defaultTimer

    fun setDefaultTimer(timer: MessageTimer?) = app.setDefaultTimer(timer)

    /** Deletes a message of the open conversation, for both sides. */
    fun deleteMessage(message: ChatMessage) = node.deleteMessage(message.peerId, message.id, message.outgoing)

    /** The app is about to show another screen of its own: coming back does not ask to unlock. */
    fun expectReturn() = app.lock.expectReturn()

    /** Makes the link and QR code given out so far useless, and new ones to give instead. */
    fun newLink() = app.newAddress()

    /** Whether someone new can ask to be a contact, see [MessagesApplication.invitations]. */
    val invitations: StateFlow<Boolean> = app.invitations

    fun setInvitations(on: Boolean) = app.setInvitations(on)

    fun rename(name: String) = app.rename(name)

    val messageNotifications: StateFlow<MessageNotifications> = app.messageNotifications

    fun setMessageNotifications(choice: MessageNotifications) = app.setMessageNotifications(choice)

    val journal: StateFlow<List<String>> = app.journal

    val otherProfiles: StateFlow<List<Profile>> = app.otherProfiles

    fun newProfile(name: String) = app.newProfile(name)

    fun switchProfile(id: String) = app.switchProfile(id)

    fun deleteProfile(id: String) = app.deleteProfile(id)

    /** Whether Wi-Fi and Bluetooth are used besides Tor. */
    val nearby: StateFlow<Boolean> = app.nearby

    fun setNearby(on: Boolean) = app.setNearby(on)

    val startAtBoot: StateFlow<Boolean> = app.startAtBoot

    fun setStartAtBoot(on: Boolean) = app.setStartAtBoot(on)

    /** Whether the options page is on screen. */
    var optionsOpen by mutableStateOf(false)
        private set

    fun openOptions() {
        optionsOpen = true
    }

    fun closeOptions() {
        optionsOpen = false
    }

    fun setRelay(address: String) = app.setRelay(address)

    /** What to put in this profile's QR code, or to send to someone. */
    fun contactLink(): String = ContactLink(selfId, name.value, onion.value).toString()

    /**
     * Adds the person behind a scanned code, a pasted link or a typed id as a verified contact,
     * and opens the conversation.
     */
    fun addContact(scannedOrTyped: String): AddResult {
        val link = ContactLink.parse(scannedOrTyped) ?: return AddResult.INVALID
        if (link.id == selfId) return AddResult.SELF
        node.addContact(link.id, link.name, verified = true, invite = link.onion)
        openChat(link.id)
        return AddResult.ADDED
    }

    fun setVerified(peerId: String, verified: Boolean) = node.setVerified(peerId, verified)

    fun removeContact(peerId: String) {
        if (openPeerId == peerId) closeChat()
        app.forget(peerId, block = false)
    }

    /** Who is blocked: id and the name each had then, by name. */
    val blocked: StateFlow<List<Pair<String, String>>> = node.blocked
        .map { blocked -> blocked.toList().sortedBy { it.second.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    fun acceptRequest(peerId: String) = node.acceptRequest(peerId)

    fun block(peerId: String) {
        if (openPeerId == peerId) closeChat()
        app.forget(peerId, block = true)
    }

    fun unblock(peerId: String) = node.unblock(peerId)
}

enum class AddResult { ADDED, INVALID, SELF }

/** An id in groups of four characters, easier to read aloud and compare. */
fun groupedId(id: String): String = id.chunked(4).joinToString(" ")
