package io.github.usernamealreadytakensht.messagesapp.ui

import io.github.usernamealreadytakensht.messagesapp.p2p.LiveSession
import io.github.usernamealreadytakensht.messagesapp.p2p.Call
import io.github.usernamealreadytakensht.messagesapp.p2p.LinkState
import io.github.usernamealreadytakensht.messagesapp.p2p.Group
import io.github.usernamealreadytakensht.messagesapp.p2p.Groups
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.Bridges
import io.github.usernamealreadytakensht.messagesapp.LockKind
import io.github.usernamealreadytakensht.messagesapp.Scrub
import android.app.Application
import android.media.MediaMetadataRetriever
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import android.net.Uri
import io.github.usernamealreadytakensht.messagesapp.Film
import io.github.usernamealreadytakensht.messagesapp.Imports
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

    val peers: StateFlow<List<PeerInfo>> = node.peers
        // Who asks comes first: an answer is expected.
        .map { peers ->
            // Someone only met in a group is not listed: they are a name in that group.
            peers.values.filter { it.isContact || it.isRequest || it.routes.isNotEmpty() }
                .sortedWith(compareBy({ !it.isRequest }, { it.shownName.lowercase() }))
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Who a link is up with right now, those only met in a group included. */
    val linked: StateFlow<Set<String>> = node.peers
        .map { peers -> peers.values.filter { it.state == LinkState.CONNECTED }.mapTo(HashSet()) { it.id } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val messages: StateFlow<Map<String, List<ChatMessage>>> = node.messages

    /** The groups this profile is in or was asked into, those that wait for an answer first. */
    val groups: StateFlow<List<Group>> = node.groups
        .map { groups -> groups.values.filter { it.isShown }.sortedWith(compareBy({ it.joined }, { it.name.lowercase() })) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Makes a group and opens it; false if it could not be made. */
    fun createGroup(name: String, memberIds: Set<String>): Boolean {
        val groupId = node.createGroup(name, memberIds) ?: return false
        openChat(groupId)
        return true
    }

    fun joinGroup(groupId: String) = node.joinGroup(groupId)

    /** Leaves a group, says no to an invitation, or ends a group made here. */
    fun leaveGroup(groupId: String) {
        if (openPeerId == groupId) closeChat()
        node.leaveGroup(groupId)
    }

    fun inviteToGroup(groupId: String, memberIds: Set<String>) = node.inviteToGroup(groupId, memberIds)

    fun removeFromGroup(groupId: String, memberId: String) = node.removeFromGroup(groupId, memberId)

    fun renameGroup(groupId: String, name: String) = node.renameGroup(groupId, name)

    /** How long what is written in a group made here stays, from now on. */
    fun setGroupTimer(groupId: String, timer: MessageTimer?) = node.setGroupTimer(groupId, timer)

    /** The peer whose conversation is on screen, or null on the peer list. */
    var openPeerId by mutableStateOf<String?>(null)
        private set

    fun openChat(peerId: String) {
        openPeerId = peerId
        app.setReading(peerId)
        if (Groups.isId(peerId)) return
        // On the application's scope: a connection attempt outlives the screen that asked for it.
        app.scope.launch { node.connectTo(peerId) }
    }

    /** The live session there is, asked for or on, and how the last one ended until that is taken off. */
    val session: StateFlow<LiveSession?> = node.session

    fun openSession(peerId: String, ttlMs: Long) {
        node.openSession(peerId, ttlMs)
    }

    fun joinSession(id: String) = node.joinSession(id)

    fun closeSession() = node.closeSession()

    fun sayInSession(text: String) {
        node.sayInSession(text)
    }

    /** The call there is, asked for or on, and how the last one ended until that is taken off. */
    val call: StateFlow<Call?> = node.call
    val callMuted: StateFlow<Boolean> = app.callMuted
    val callLoud: StateFlow<Boolean> = app.callLoud

    fun call(peerId: String) {
        node.call(peerId)
    }

    fun answerCall(id: String) = node.answerCall(id)

    fun endCall() = node.endCall()

    fun dismissCall() = node.dismissCall()

    fun setCallMuted(muted: Boolean) = app.setCallMuted(muted)

    fun setCallLoud(loud: Boolean) = app.setCallLoud(loud)

    fun closeChat() {
        openPeerId = null
        app.setReading(null)
    }

    init {
        // Someone who moved to another phone is another contact from then on: the screen of the one it was closes.
        viewModelScope.launch {
            node.peers.collect { peers ->
                val open = openPeerId
                if (open != null && !Groups.isId(open) && open !in peers) closeChat()
            }
        }
        // A group that ended while it was on screen leaves the screen.
        viewModelScope.launch {
            node.groups.collect { groups ->
                val open = openPeerId
                if (open != null && Groups.isId(open) && groups[open]?.isShown != true) closeChat()
            }
        }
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

    /**
     * Sends a picture or a film chosen among what the phone holds. A picture goes as its
     * pixels alone, a film cleaned of what [Film] knows how to take out: see [Imports].
     */
    fun sendFromPhone(uri: Uri, once: Once? = null, reply: Reply? = null) {
        val peerId = openPeerId ?: return
        app.scope.launch(Dispatchers.IO) {
            if (!Imports.type(app, uri).startsWith("video/")) {
                val still = Imports.picture(app, uri)
                if (still == null) {
                    tell(R.string.import_failed)
                } else {
                    keep(peerId, once, reply) {
                        media.seal(still.jpeg.inputStream(), Attachment.Kind.IMAGE, width = still.width, height = still.height, imported = true)
                    }
                }
                return@launch
            }
            val file = app.captureFile()
            try {
                if (!Imports.copy(app, uri, file, Attachment.MAX_BYTES)) {
                    tell(R.string.import_too_large)
                    return@launch
                }
                // Not a sort of film that can be gone through: it leaves as it is, and that is said.
                if (!Film.clean(file)) tell(R.string.import_video_as_is)
                keep(peerId, once, reply) {
                    val (width, height) = frameSize(file)
                    file.inputStream().use {
                        media.seal(it, Attachment.Kind.VIDEO, Imports.durationMs(file), width, height, imported = true)
                    }
                }
            } catch (e: IOException) {
                app.note("Cannot read what was chosen: ${e.message}")
                tell(R.string.import_failed)
            } finally {
                file.delete()
            }
        }
    }

    /**
     * Sends a file of any sort. With [anonymize], under a name that says nothing and cleaned of
     * what it says about who made it, as far as [Scrub] can; without, as it is and under the
     * name the phone has for it.
     */
    fun sendFile(uri: Uri, reply: Reply? = null, anonymize: Boolean = true) {
        val peerId = openPeerId ?: return
        app.scope.launch(Dispatchers.IO) {
            val name = Imports.describe(app, uri).name
            if (anonymize) {
                val file = app.captureFile()
                try {
                    if (!Imports.copy(app, uri, file, Attachment.MAX_BYTES)) {
                        tell(R.string.import_too_large)
                        return@launch
                    }
                    if (!Scrub.clean(file)) tell(R.string.file_only_renamed)
                    keep(peerId, once = null, reply) {
                        file.inputStream().use {
                            media.seal(it, Attachment.Kind.FILE, name = Scrub.anonymousName(name), imported = true)
                        }
                    }
                } catch (e: IOException) {
                    app.note("Cannot read what was chosen: ${e.message}")
                    tell(R.string.import_failed)
                } finally {
                    file.delete()
                }
                return@launch
            }
            keep(peerId, once = null, reply) {
                val source = try {
                    app.contentResolver.openInputStream(uri)
                } catch (e: RuntimeException) {
                    throw IOException("It cannot be opened", e)
                } ?: throw IOException("It cannot be opened")
                source.use { media.seal(it, Attachment.Kind.FILE, name = name, imported = true) }
            }
        }
    }

    /** Writes a file that came with a message where the user chose to keep it, at [to]. */
    fun saveFile(attachment: Attachment, to: Uri) {
        app.scope.launch(Dispatchers.IO) {
            val saved = try {
                val out = app.contentResolver.openOutputStream(to) ?: throw IOException("Nowhere to write it")
                out.use { output ->
                    media.open(attachment).use { reader ->
                        var offset = 0L
                        while (offset < reader.size) {
                            val piece = reader.read(offset, minOf(Attachment.CHUNK_BYTES.toLong(), reader.size - offset).toInt())
                            output.write(piece)
                            offset += piece.size
                        }
                    }
                }
                true
            } catch (e: IOException) {
                app.note("Cannot save a file: ${e.message}")
                false
            } catch (e: RuntimeException) {
                app.note("Cannot save a file: ${e.message}")
                false
            }
            tell(if (saved) R.string.file_saved else R.string.file_save_failed)
        }
    }

    private suspend fun tell(text: Int) = withContext(Dispatchers.Main) { Toast.makeText(app, text, Toast.LENGTH_LONG).show() }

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

    /** Puts an emoji on a message, in place of the one put there before; null takes it off. */
    /** What each contact is writing live, by id, and the contacts who see what is written to them live. */
    val liveFrom: StateFlow<Map<String, String>> = node.liveFrom
    val liveShownTo: StateFlow<Set<String>> = node.liveShownTo

    /** Shows [text] to [peerId] as it is written, without sending it; empty takes it off their screen. */
    fun showLive(peerId: String, text: String) = node.showLive(peerId, text)

    fun react(message: ChatMessage, emoji: String?) = node.react(message.peerId, message.id, message.outgoing, emoji)

    /** Deletes a message of the open conversation: one's own for both sides, the peer's here only. */
    fun deleteMessage(message: ChatMessage) = node.deleteMessage(message.peerId, message.id, message.outgoing)

    /** Changes what a message just written says; false when it is too late for that. */
    fun editMessage(message: ChatMessage, text: String) = node.edit(message.peerId, message.id, text)

    /** Whether fake traffic hides when something is said, see [MessagesApplication.cover]. */
    val cover: StateFlow<Boolean> = app.cover

    fun setCover(on: Boolean) = app.setCover(on)

    /** Whether what is received stays hidden until touched, see [MessagesApplication.veil]. */
    val veil: StateFlow<Boolean> = app.veil

    fun setVeil(on: Boolean) = app.setVeil(on)

    fun setVeil(peerId: String, veil: Boolean?) = app.setVeil(peerId, veil)

    fun unveil(message: ChatMessage) {
        openPeerId?.let { app.unveil(it, message.id) }
    }

    /** Deletes every message of the conversation with [peerId], for both sides. */
    fun clearChat(peerId: String) = node.clearConversation(peerId)

    /** The app is about to show another screen of its own: coming back does not ask to unlock. */
    fun expectReturn() = app.lock.expectReturn()

    /** Makes the link and QR code given out so far useless, and new ones to give instead. */
    fun newLink() = app.newAddress()

    /** The links made to be used once that nobody has used yet. */
    val oneTimeLinks: StateFlow<List<TorTransport.OneTimeLink>> = app.oneTimeLinks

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

    /** Whether the profile in use shows in no list and opens with a code of its own. */
    val hidden: StateFlow<Boolean> = app.hidden

    /** Whether a profile can be hidden: only behind a lock that has a code, and digits alone if so. */
    val lockKind: StateFlow<LockKind> = app.lock.kind

    /** Hides the profile in use behind [secret], or shows it again with null. Slow on purpose. */
    suspend fun hideProfile(secret: String?): Boolean = withContext(Dispatchers.Default) { app.hideProfile(secret) }

    fun deleteProfile(id: String) = app.deleteProfile(id)

    /** Saves the profile in use to a file for another phone, and erases it from this one. */
    fun moveOut(to: Uri, passphrase: String, onFailed: () -> Unit) = app.moveOut(to, passphrase, onFailed)

    /** Takes a profile from the file another phone saved it to. */
    fun moveIn(from: Uri, passphrase: String, onFailed: () -> Unit) = app.moveIn(from, passphrase, onFailed)

    /** Whether Wi-Fi and Bluetooth are used besides Tor. */
    val nearby: StateFlow<Boolean> = app.nearby

    fun setNearby(on: Boolean) = app.setNearby(on)

    val bridges: StateFlow<Bridges.Mode> = app.bridges

    val customBridges: String get() = app.customBridges

    val bridgesFailed: Boolean get() = app.bridgesFailed

    fun setBridges(mode: Bridges.Mode, custom: String? = null) = app.setBridges(mode, custom)

    fun newTorIdentity() = app.newTorIdentity { done ->
        viewModelScope.launch { tell(if (done) R.string.tor_new_identity_done else R.string.tor_new_identity_failed) }
    }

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
