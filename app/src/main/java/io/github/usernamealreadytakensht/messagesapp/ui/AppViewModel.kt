package io.github.usernamealreadytakensht.messagesapp.ui

import android.app.Application
import android.media.MediaMetadataRetriever
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.usernamealreadytakensht.messagesapp.Film
import io.github.usernamealreadytakensht.messagesapp.MediaFiles
import io.github.usernamealreadytakensht.messagesapp.MessageNotifications
import io.github.usernamealreadytakensht.messagesapp.MessagesApplication
import io.github.usernamealreadytakensht.messagesapp.Profile
import io.github.usernamealreadytakensht.messagesapp.R
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.Transfer
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.ContactLink
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import io.github.usernamealreadytakensht.messagesapp.p2p.Once
import io.github.usernamealreadytakensht.messagesapp.p2p.Reply
import io.github.usernamealreadytakensht.messagesapp.p2p.Retention
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth.BluetoothTransport
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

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

    /** Sends [text] to the open conversation: with [once], to be looked at once; in answer to [reply]. */
    fun send(text: String, once: Once? = null, reply: Reply? = null) {
        val peerId = openPeerId ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        // Filed right here, in the order typed: two messages in a row must not swap places.
        node.post(peerId, trimmed, once, reply)
    }

    /** Opens a message that is looked at once: what it says, or null if it was opened before. */
    fun openOnce(message: ChatMessage): ChatMessage? = node.open(message.peerId, message.id)

    /** A message opened with [openOnce] left the screen: what it says goes. */
    fun spendOnce(message: ChatMessage) = node.spend(message.peerId, message.id)

    /** Where the pictures, films and voices of this profile's conversations are kept. */
    val media: MediaFiles = app.media

    /** The attachments on their way at this moment, in either direction. */
    val transfers: StateFlow<Map<String, Transfer>> = node.transfers

    /** An empty file for a film or a voice being recorded, see [MessagesApplication.captureFile]. */
    fun captureFile(): File = app.captureFile()

    /** Sends a picture that was just taken to the open conversation. */
    fun sendPicture(jpeg: ByteArray, width: Int, height: Int, once: Once? = null, reply: Reply? = null) {
        val peerId = openPeerId ?: return
        // On the application's scope: it goes even if the screen is left meanwhile.
        app.scope.launch(Dispatchers.IO) {
            keep(peerId, once, reply) { media.seal(jpeg.inputStream(), Attachment.Kind.IMAGE, width = width, height = height) }
        }
    }

    /** Sends a film or a voice that was just recorded in [file], of which nothing is left after. */
    fun sendRecording(file: File, kind: Attachment.Kind, durationMs: Long, once: Once? = null, reply: Reply? = null) {
        val peerId = openPeerId
        if (peerId == null) {
            file.delete()
            return
        }
        app.scope.launch(Dispatchers.IO) {
            try {
                // As for a picture: when it was taken and what took it do not go with it.
                if (kind == Attachment.Kind.VIDEO && !Film.clean(file)) app.note("A film could not be cleaned of its dates")
                keep(peerId, once, reply) {
                    val (width, height) = if (kind == Attachment.Kind.VIDEO) frameSize(file) else 0 to 0
                    file.inputStream().use { media.seal(it, kind, durationMs, width, height) }
                }
            } finally {
                file.delete()
            }
        }
    }

    private suspend fun keep(peerId: String, once: Once?, reply: Reply?, seal: () -> Attachment) {
        try {
            node.postMedia(peerId, seal(), once, reply)
        } catch (e: IOException) {
            app.note("Cannot keep what was just taken: ${e.message}")
            withContext(Dispatchers.Main) { Toast.makeText(app, R.string.media_failed, Toast.LENGTH_LONG).show() }
        }
    }

    /** How wide and how high a film shows, the way up it was taken. */
    private fun frameSize(file: File): Pair<Int, Int> {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.path)
            fun number(key: Int) = retriever.extractMetadata(key)?.toIntOrNull() ?: 0
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
            return if (turned) height to width else width to height
        } catch (_: RuntimeException) {
            return 0 to 0
        } finally {
            try {
                retriever.release()
            } catch (_: IOException) {
            }
        }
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

    /** The addresses of the links made to be used once that nobody has used yet. */
    val oneTimeLinks: StateFlow<List<String>> = app.oneTimeLinks

    /** What to put in the QR code of the one-time link at [onion], or to send to someone. */
    fun oneTimeLink(onion: String): String = ContactLink(selfId, name.value, onion).toString()

    /** Makes a link that works once and hands its address to [onMade]; null if it could not be made. */
    fun newOneTimeLink(onMade: (String?) -> Unit) {
        viewModelScope.launch { onMade(app.newOneTimeLink()) }
    }

    fun cancelOneTimeLink(onion: String) = app.cancelOneTimeLinks(onion)

    /**
     * Whether [scanned], the code on someone's profile, is the one of the contact [peerId]:
     * if so that contact is verified from now on. Null if it is no profile code at all.
     */
    fun verifyByCode(peerId: String, scanned: String): Boolean? {
        val link = ContactLink.parse(scanned) ?: return null
        if (link.id != peerId) return false
        node.setVerified(peerId, true)
        return true
    }

    /** Whether the app stays out of screenshots and recordings, see [MessagesApplication.screenSecurity]. */
    val screenSecurity: StateFlow<Boolean> = app.screenSecurity

    fun setScreenSecurity(on: Boolean) = app.setScreenSecurity(on)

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
