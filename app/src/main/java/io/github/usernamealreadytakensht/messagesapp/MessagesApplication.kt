package io.github.usernamealreadytakensht.messagesapp

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.KeyPairSigner
import io.github.usernamealreadytakensht.messagesapp.p2p.Keys
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import io.github.usernamealreadytakensht.messagesapp.p2p.Signer
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth.BluetoothTransport
import io.github.usernamealreadytakensht.messagesapp.p2p.lan.LanDiscovery
import io.github.usernamealreadytakensht.messagesapp.p2p.relay.RelayClient
import io.github.usernamealreadytakensht.messagesapp.p2p.tor.TorTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.spec.ECGenParameterSpec

/** What a message that arrives while the app is off screen puts in the notifications. */
enum class MessageNotifications {
    /** Nothing: the message waits in the app. */
    OFF,

    /** That a message arrived, without saying from whom or what it says. */
    HIDDEN,
}

/**
 * Owns the profile and the network side of the app, which live as long as the process, not as
 * a screen: the identity key, the node, and the transports that feed it.
 */
class MessagesApplication : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val prefs by lazy { getSharedPreferences("profile", Context.MODE_PRIVATE) }
    private val signer: Signer by lazy { loadOrCreateIdentityKey() }

    val node: P2pNode by lazy {
        P2pNode(signer, profileName.value, scope).also { node ->
            node.onEvent = ::note
            restoreContacts(node)
            val store = MessageStore(this)
            node.restoreMessages(store.load())
            // A state flow hands over the latest state: a burst of changes is written once.
            scope.launch(Dispatchers.IO) { node.messages.collect(store::save) }
            scope.launch {
                node.peers
                    .map { peers ->
                        peers.values.filter { it.isContact }.map { SavedContact(it.id, it.name, it.isVerified, it.onion) }
                    }
                    .distinctUntilChanged()
                    .collect(::saveContacts)
            }
        }
    }

    private val _journal = MutableStateFlow<List<String>>(emptyList())

    /** What happened on the network side lately, oldest first, for finding out what fails. */
    val journal: StateFlow<List<String>> = _journal.asStateFlow()

    /** Adds a line to the [journal], stamped with the time. Only the last ones are kept. */
    fun note(event: String) {
        Log.i(TAG, event)
        val line = "${java.time.LocalTime.now().withNano(0)}  $event"
        _journal.update { (it + line).takeLast(JOURNAL_SIZE) }
    }

    private val lan: LanDiscovery by lazy { LanDiscovery(this, node, scope) }
    private val bluetooth: BluetoothTransport by lazy { BluetoothTransport(this, node, scope) }
    private val tor: TorTransport by lazy { TorTransport(this, node, scope, ::note) }
    private var relay: RelayClient? = null
    private var relayWatcher: Job? = null
    private var retrying: Job? = null

    private val gate = Mutex()

    private val _hasProfile by lazy { MutableStateFlow(prefs.contains(KEY_NAME)) }

    /** False until the user has chosen a name: nothing goes on the air before that. */
    val hasProfile: StateFlow<Boolean> get() = _hasProfile.asStateFlow()

    private val _profileName by lazy { MutableStateFlow(prefs.getString(KEY_NAME, null) ?: suggestedName) }
    val profileName: StateFlow<String> get() = _profileName.asStateFlow()

    /** What to offer as a name to someone who has not chosen one yet. */
    val suggestedName: String get() = Build.MODEL.orEmpty().ifBlank { "Android" }

    private val _port = MutableStateFlow<Int?>(null)

    /** The TCP port this device listens on for the local network, or null while it does not. */
    val port: StateFlow<Int?> = _port.asStateFlow()

    val bluetoothStatus: StateFlow<BluetoothTransport.Status> get() = bluetooth.status
    val torStatus: StateFlow<TorTransport.Status> get() = tor.status

    /** Where this device can be reached through Tor, or null while it cannot. */
    val onion: StateFlow<String?> get() = node.onion

    private val _relayAddress by lazy { MutableStateFlow(prefs.getString(KEY_RELAY, "").orEmpty()) }

    /** The relay server as the user typed it, "host" or "host:port"; empty for none. */
    val relayAddress: StateFlow<String> get() = _relayAddress.asStateFlow()

    private val _relayOnline = MutableStateFlow(false)

    /** Whether this device is registered with the relay, hence reachable from the Internet. */
    val relayOnline: StateFlow<Boolean> = _relayOnline.asStateFlow()

    private val _messageNotifications by lazy {
        val saved = prefs.getString(KEY_MESSAGE_NOTIFICATIONS, null)
        MutableStateFlow(MessageNotifications.entries.firstOrNull { it.name == saved } ?: MessageNotifications.HIDDEN)
    }

    /** What to show when a message arrives while the app is off screen. */
    val messageNotifications: StateFlow<MessageNotifications> get() = _messageNotifications.asStateFlow()

    fun setMessageNotifications(choice: MessageNotifications) {
        prefs.edit().putString(KEY_MESSAGE_NOTIFICATIONS, choice.name).apply()
        _messageNotifications.value = choice
        if (choice == MessageNotifications.OFF) NodeService.clearMessages(this)
    }

    /** The runtime permissions the transports still lack on this version of Android. */
    fun missingPermissions(): List<String> =
        (BluetoothTransport.PERMISSIONS +
            listOfNotNull(
                LOCAL_NETWORK_PERMISSION.takeIf { needsLocalNetworkPermission },
                NOTIFICATIONS_PERMISSION.takeIf { Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU },
            ))
            .filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    /** Gives the profile its name, which also creates its key, then goes on the air. */
    fun createProfile(name: String) {
        val clean = name.trim().take(MAX_NAME_LENGTH)
        if (clean.isEmpty()) return
        prefs.edit().putString(KEY_NAME, clean).apply()
        _profileName.value = clean
        node.name = clean
        _hasProfile.value = true
        onForeground()
    }

    /** Whether the app is on screen, as opposed to only running behind its notification. */
    @Volatile
    var isVisible = false
        private set

    /** The app is on screen: start everything, and arrange to go on once it no longer is. */
    fun onForeground() {
        isVisible = true
        if (!_hasProfile.value) return
        NodeService.clearMessages(this)
        NodeService.start(this)
        startTransports()
    }

    /** Starts every transport that is allowed to run. Safe to call again. */
    fun startTransports() {
        if (!_hasProfile.value) return
        scope.launch(Dispatchers.IO) {
            gate.withLock {
                if (!canUseLocalNetwork()) {
                    note("Wi-Fi off: the local network permission is not granted")
                } else {
                    if (_port.value == null) {
                        try {
                            _port.value = node.start(P2pNode.DEFAULT_PORT)
                            note("Listening on the local network, port ${_port.value}")
                        } catch (e: IOException) {
                            note("Cannot listen on the local network: ${e.message}")
                        }
                    }
                    _port.value?.let { port ->
                        lan.register(port)
                        lan.startDiscovery()
                    }
                }
                bluetooth.start()
                tor.start()
                tor.onForeground()
                if (relay == null) connectRelay()
            }
            node.checkLinks()
            node.dialContacts()
        }
        if (retrying == null) {
            // Messages that could not leave get another try while the app runs.
            retrying = scope.launch {
                while (true) {
                    delay(RETRY_INTERVAL_MS)
                    node.dialContacts(onlyWithUnsent = true)
                }
            }
        }
    }

    /**
     * The app left the screen. Everything goes on behind the notification, searching included:
     * a contact that shows up meanwhile is linked to, and gets what was waiting for it.
     */
    fun onBackground() {
        isVisible = false
    }

    fun rename(name: String) {
        val clean = name.trim().take(MAX_NAME_LENGTH)
        if (clean.isEmpty() || clean == _profileName.value) return
        prefs.edit().putString(KEY_NAME, clean).apply()
        _profileName.value = clean
        node.name = clean
        scope.launch {
            gate.withLock {
                lan.refreshRegistration()
                bluetooth.refreshAdvertising()
            }
        }
    }

    fun setRelay(address: String) {
        val clean = address.trim()
        if (clean == _relayAddress.value) return
        prefs.edit().putString(KEY_RELAY, clean).apply()
        _relayAddress.value = clean
        scope.launch { gate.withLock { connectRelay() } }
    }

    /** (Re)connects to the configured relay, or disconnects if there is none. */
    private fun connectRelay() {
        relay?.stop()
        relayWatcher?.cancel()
        relay = null
        node.routeAnywhere = null
        _relayOnline.value = false

        val address = _relayAddress.value
        if (address.isEmpty()) return
        val host = address.substringBeforeLast(':', address)
        val port = address.substringAfterLast(':', "").toIntOrNull() ?: RelayClient.DEFAULT_PORT
        val client = RelayClient(host, port, signer, scope) { node.accept(it, Transport.INTERNET) }
        relay = client
        // Without a registration there is no point asking the relay for anyone.
        node.routeAnywhere = { peerId -> if (client.online.value) client.routeTo(peerId) else null }
        relayWatcher = scope.launch { client.online.collect { _relayOnline.value = it } }
        client.start()
    }

    private val needsLocalNetworkPermission get() = Build.VERSION.SDK_INT >= LOCAL_NETWORK_PERMISSION_SDK

    private fun canUseLocalNetwork() = !needsLocalNetworkPermission ||
        checkSelfPermission(LOCAL_NETWORK_PERMISSION) == PackageManager.PERMISSION_GRANTED

    /**
     * The profile's key pair, created on first launch inside the Android keystore: the private
     * key can sign but cannot be read, by this app or any other.
     */
    private fun loadOrCreateIdentityKey(): Signer {
        val keyStore = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            val spec = KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN or KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(ECGenParameterSpec(Keys.CURVE))
                .setDigests(KeyProperties.DIGEST_SHA256)
                .build()
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, KEYSTORE).apply { initialize(spec) }
                .generateKeyPair()
        }
        val privateKey = keyStore.getKey(KEY_ALIAS, null) as PrivateKey
        return KeyPairSigner(privateKey, keyStore.getCertificate(KEY_ALIAS).publicKey.encoded)
    }

    private fun restoreContacts(node: P2pNode) {
        try {
            val contacts = JSONArray(prefs.getString(KEY_CONTACTS, "[]"))
            for (i in 0 until contacts.length()) {
                val contact = contacts.getJSONObject(i)
                val id = contact.getString("id")
                if (Keys.isValidId(id)) {
                    node.addContact(
                        id,
                        contact.optString("name").ifBlank { null },
                        contact.optBoolean("verified"),
                        contact.optString("onion").ifBlank { null },
                    )
                }
            }
        } catch (e: JSONException) {
            Log.w(TAG, "Unreadable contacts", e)
        }
    }

    private fun saveContacts(contacts: List<SavedContact>) {
        val json = JSONArray()
        for (contact in contacts) {
            json.put(
                JSONObject().put("id", contact.id).put("name", contact.name).put("verified", contact.verified)
                    .put("onion", contact.onion.orEmpty())
            )
        }
        prefs.edit().putString(KEY_CONTACTS, json.toString()).apply()
    }

    private data class SavedContact(val id: String, val name: String, val verified: Boolean, val onion: String?)

    private companion object {
        const val TAG = "MessagesApplication"
        const val KEYSTORE = "AndroidKeyStore"
        const val KEY_ALIAS = "identity"
        const val KEY_NAME = "name"
        const val KEY_RELAY = "relay"
        const val KEY_CONTACTS = "contacts"
        const val KEY_MESSAGE_NOTIFICATIONS = "message_notifications"
        const val MAX_NAME_LENGTH = 40
        const val JOURNAL_SIZE = 300
        const val RETRY_INTERVAL_MS = 15_000L

        /** Android 17 put reaching devices on the local network behind a runtime permission. */
        const val LOCAL_NETWORK_PERMISSION_SDK = 37
        const val LOCAL_NETWORK_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK"
        const val NOTIFICATIONS_PERMISSION = "android.permission.POST_NOTIFICATIONS"
    }
}
