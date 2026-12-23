package io.github.usernamealreadytakensht.messagesapp.ui

import android.app.Application
import android.net.ConnectivityManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import io.github.usernamealreadytakensht.messagesapp.MessagesApplication
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.ContactLink
import io.github.usernamealreadytakensht.messagesapp.p2p.Endpoint
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.TcpRoute
import io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth.BluetoothTransport
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.Inet4Address

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as MessagesApplication
    private val node = app.node

    /** This device's id: the fingerprint of its public key. */
    val selfId: String = node.id
    val name: StateFlow<String> = app.profileName

    val port: StateFlow<Int?> = app.port
    val bluetooth: StateFlow<BluetoothTransport.Status> = app.bluetoothStatus
    val relayAddress: StateFlow<String> = app.relayAddress
    val relayOnline: StateFlow<Boolean> = app.relayOnline

    val peers: StateFlow<List<PeerInfo>> = node.peers
        .map { peers -> peers.values.sortedBy { it.name.lowercase() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val messages: StateFlow<Map<String, List<ChatMessage>>> = node.messages

    /** The peer whose conversation is on screen, or null on the peer list. */
    var openPeerId by mutableStateOf<String?>(null)
        private set

    var manualConnecting by mutableStateOf(false)
        private set
    var manualFailed by mutableStateOf(false)
        private set

    fun openChat(peerId: String) {
        openPeerId = peerId
        // On the application's scope: a connection attempt outlives the screen that asked for it.
        app.scope.launch { node.connectTo(peerId) }
    }

    fun closeChat() {
        openPeerId = null
    }

    fun send(text: String) {
        val peerId = openPeerId ?: return
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        app.scope.launch { node.sendText(peerId, trimmed) }
    }

    fun rename(name: String) = app.rename(name)

    fun setRelay(address: String) = app.setRelay(address)

    /** What to put in this profile's QR code, or to send to someone. */
    fun contactLink(): String = ContactLink(selfId, name.value).toString()

    /**
     * Adds the person behind a scanned code, a pasted link or a typed id as a verified contact,
     * and opens the conversation.
     */
    fun addContact(scannedOrTyped: String): AddResult {
        val link = ContactLink.parse(scannedOrTyped) ?: return AddResult.INVALID
        if (link.id == selfId) return AddResult.SELF
        node.addContact(link.id, link.name, verified = true)
        openChat(link.id)
        return AddResult.ADDED
    }

    fun setVerified(peerId: String, verified: Boolean) = node.setVerified(peerId, verified)

    fun removeContact(peerId: String) {
        if (openPeerId == peerId) openPeerId = null
        app.scope.launch { node.removeContact(peerId) }
    }

    /** Dials an address typed by the user and opens the conversation on success. */
    fun connectManually(host: String, port: Int, onConnected: () -> Unit) {
        if (manualConnecting) return
        manualConnecting = true
        manualFailed = false
        viewModelScope.launch {
            try {
                openPeerId = node.connect(TcpRoute(Endpoint(host.trim(), port)))
                onConnected()
            } catch (_: IOException) {
                manualFailed = true
            } finally {
                manualConnecting = false
            }
        }
    }

    fun clearManualError() {
        manualFailed = false
    }

    /** This device's IPv4 address on the active network, to give to someone connecting by hand. */
    fun localAddress(): String? {
        val connectivity = app.getSystemService(ConnectivityManager::class.java)
        val properties = connectivity.getLinkProperties(connectivity.activeNetwork) ?: return null
        return properties.linkAddresses
            .map { it.address }
            .firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            ?.hostAddress
    }
}

enum class AddResult { ADDED, INVALID, SELF }

/** An id in groups of four characters, easier to read aloud and compare. */
fun groupedId(id: String): String = id.chunked(4).joinToString(" ")
