package io.github.usernamealreadytakensht.messagesapp.p2p.tor

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.Onion
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import io.github.usernamealreadytakensht.messagesapp.p2p.SocketDuplex
import io.github.usernamealreadytakensht.messagesapp.p2p.SocksRoute
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.freehaven.tor.control.TorControlCommands
import net.freehaven.tor.control.TorControlConnection
import org.torproject.jni.TorService
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket

/**
 * Links devices across the Internet through Tor, with no server of our own.
 *
 * This device runs Tor and publishes onion services: addresses that can be dialed from anywhere,
 * whatever sits between, and that give away neither end's IP address. A profile has two.
 *
 * - The one for its contacts, told to them over a link and written nowhere else. An onion address
 *   cannot be guessed or looked up, so only they can come knocking there, and so see whether
 *   this device is on.
 * - The one for invitations, which is in the link and the QR code: where someone who is not a
 *   contact yet comes to ask. Whoever holds the link can see whether it answers, which is why it
 *   can be switched off, and replaced without any contact noticing.
 *
 * Tor only carries the stream. Who is at the other end is still decided by the usual handshake.
 */
class TorTransport(
    private val context: Context,
    private val node: P2pNode,
    private val scope: CoroutineScope,
    /** Where the key of the address for contacts is kept. */
    private val keys: ServiceKeyStore,
    /** Where the key of the address for invitations is kept. */
    private val inviteKeys: ServiceKeyStore,
    /** Whether the address for invitations is published at all, see [setInvitations]. */
    @Volatile private var invitations: Boolean = true,
    private val onEvent: (String) -> Unit = {},
) {
    enum class Status { OFF, STARTING, ON }

    /**
     * Keeps the key of one onion service. Whoever holds it can sit at that address and see who
     * comes knocking, so it is not to be kept in the clear.
     */
    interface ServiceKeyStore {
        fun load(): String?

        /** Keeps [key] for good before returning; null forgets the one there is. */
        fun save(key: String?)
    }

    private val _status = MutableStateFlow(Status.OFF)
    val status: StateFlow<Status> = _status.asStateFlow()

    private var started = false
    private var service: TorService? = null

    /** What is published: how to talk to Tor, the local port, the two addresses. */
    private class Published(
        val control: TorControlConnection,
        val localPort: Int,
        val onion: String,
        val invite: String?,
    )

    /** Null until the services are published. Read and changed under [publishing]. */
    private var published: Published? = null
    private val publishing = Any()

    /**
     * Gives this profile a new address for its contacts and retires the old one, which then
     * leads nowhere: for when someone who knew it is no longer a contact. Those with an open
     * link are told the new one at once; the others when a link next opens, which this device
     * starts, or which they start at the address for invitations.
     *
     * Before Tor is up this only forgets the old key: the next start makes the new address.
     */
    suspend fun newAddress() = withContext(Dispatchers.IO) {
        val now = synchronized(publishing) {
            val current = published
            if (current == null) {
                keys.save(null)
                return@synchronized null
            }
            val onion = fresh(current.control, current.localPort, keys)
            retire(current.control, current.onion)
            Published(current.control, current.localPort, onion, current.invite).also { published = it }
        }
        if (now == null) {
            onEvent("The Tor address for contacts will be new at the next start")
        } else {
            onEvent("New Tor address for contacts ${now.onion.take(8)}…, the old one is retired")
            node.announceOnion(now.onion, now.invite)
            // Those who are not linked right now only learn it from a link opened from here.
            node.dialContacts()
        }
    }

    /**
     * Replaces the address for invitations: a link or QR code handed out before stops working.
     * Contacts are not affected, they dial the other address. While invitations are off this
     * only forgets the old key, and the address is new when they come back on.
     */
    suspend fun newInvite() = withContext(Dispatchers.IO) {
        val now = synchronized(publishing) {
            val current = published
            val old = current?.invite
            if (current == null || old == null) {
                inviteKeys.save(null)
                return@synchronized null
            }
            val invite = fresh(current.control, current.localPort, inviteKeys)
            retire(current.control, old)
            Published(current.control, current.localPort, current.onion, invite).also { published = it }
        }
        if (now == null) {
            onEvent("The link will be new the next time invitations are open")
        } else {
            onEvent("New link, at ${now.invite?.take(8)}…: the old one is retired")
            node.announceOnion(now.onion, now.invite)
        }
    }

    /**
     * Opens or closes the address for invitations. Closed, the link and QR code lead nowhere:
     * nobody can ask to be a contact, nor tell from them whether this device is on.
     */
    suspend fun setInvitations(on: Boolean) = withContext(Dispatchers.IO) {
        val now = synchronized(publishing) {
            invitations = on
            val current = published ?: return@synchronized null
            val old = current.invite
            if (on == (old != null)) return@synchronized null
            val invite = if (old == null) {
                publish(current.control, current.localPort, inviteKeys)
            } else {
                retire(current.control, old)
                null
            }
            Published(current.control, current.localPort, current.onion, invite).also { published = it }
        } ?: return@withContext
        onEvent(if (now.invite == null) "Invitations closed: the link leads nowhere" else "Invitations open at ${now.invite.take(8)}…")
        node.announceOnion(now.onion, now.invite)
    }

    /** Starts Tor and the onion service. Does nothing if already started. */
    @Synchronized
    fun start() {
        if (started) return
        started = true
        _status.value = Status.STARTING
        scope.launch(Dispatchers.IO) {
            try {
                run()
            } catch (e: Exception) {
                Log.w(TAG, "Tor is not available", e)
                onEvent("Tor failed to start: ${e.message ?: e.javaClass.simpleName}")
                node.routeByOnion = null
                node.announceOnion(null)
                _status.value = Status.OFF
                synchronized(publishing) { published = null }
                synchronized(this@TorTransport) { started = false }
            }
        }
    }

    /** The app is on screen again: contacts that could not be reached get another try. */
    fun onForeground() {
        if (_status.value == Status.ON) node.dialContacts()
    }

    private suspend fun run() {
        val service = bind()
        val control = awaitControl(service)
        awaitBootstrap(control)
        val socksPort = service.socksPort
        if (socksPort <= 0) throw IOException("Tor has no SOCKS port")

        // Tor hands incoming connections to this port, which nothing else can reach. The address
        // is spelled out because Android's loopback address is the IPv6 one, which is not the
        // one Tor is told to forward to.
        val server = ServerSocket(0, 50, InetAddress.getByName(LOOPBACK))
        scope.launch(Dispatchers.IO) {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    return@launch
                }
                scope.launch { node.accept(SocketDuplex(client), Transport.TOR) }
            }
        }

        val now = synchronized(publishing) {
            val onion = publish(control, server.localPort, keys)
            val invite = if (invitations) publish(control, server.localPort, inviteKeys) else null
            Published(control, server.localPort, onion, invite).also { published = it }
        }
        node.routeByOnion = { address -> SocksRoute(socksPort, "$address.onion", Onion.PORT) }
        node.announceOnion(now.onion, now.invite)
        _status.value = Status.ON
        Log.i(TAG, "Reachable through Tor")
        val asked = now.invite?.let { "invitations at ${it.take(8)}…" } ?: "invitations closed"
        onEvent("Tor ready, contacts reach this device at ${now.onion.take(8)}…, $asked")

        node.dialContacts()
        while (true) {
            delay(RETRY_INTERVAL_MS)
            node.dialContacts(onlyWithUnsent = true)
        }
    }

    private suspend fun bind(): TorService {
        service?.let { return it }
        val bound = CompletableDeferred<TorService>()
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                bound.complete((binder as TorService.LocalBinder).service)
            }

            override fun onServiceDisconnected(name: ComponentName) = Unit
        }
        // Bound to the application: Tor lives as long as the process does.
        val intent = Intent(context, TorService::class.java)
        if (!context.bindService(intent, connection, Context.BIND_AUTO_CREATE)) {
            throw IOException("Cannot bind the Tor service")
        }
        return withTimeoutOrNull(BIND_TIMEOUT_MS) { bound.await() }?.also { service = it }
            ?: throw IOException("The Tor service did not start")
    }

    /** The service opens its control connection a moment after it starts. */
    private suspend fun awaitControl(service: TorService): TorControlConnection =
        withTimeoutOrNull(CONTROL_TIMEOUT_MS) {
            var control = service.torControlConnection
            while (control == null || service.socksPort <= 0) {
                delay(250)
                control = service.torControlConnection
            }
            control
        } ?: throw IOException("Tor did not open its control connection")

    /** Waits until Tor has built a circuit, which is when it can be used. */
    private suspend fun awaitBootstrap(control: TorControlConnection) {
        withTimeoutOrNull(BOOTSTRAP_TIMEOUT_MS) {
            while (true) {
                val phase = try {
                    control.getInfo("status/bootstrap-phase").orEmpty()
                } catch (e: IOException) {
                    throw IOException("Tor stopped", e)
                }
                if ("PROGRESS=100" in phase) return@withTimeoutOrNull Unit
                delay(500)
            }
        } ?: throw IOException("Tor could not reach its network")
    }

    /**
     * Publishes the onion service whose key is in [store] and returns its address. The key is
     * created the first time and kept, so that the address stays the same from then on.
     */
    private fun publish(control: TorControlConnection, localPort: Int, store: ServiceKeyStore): String {
        val savedKey = store.load() ?: return fresh(control, localPort, store)
        val reply = control.addOnion(savedKey, mapOf(Onion.PORT to "$LOOPBACK:$localPort"))
        return reply[TorControlCommands.HS_ADDRESS]?.takeIf(Onion::isValid)
            ?: throw IOException("Tor gave no onion address")
    }

    /** Publishes an onion service with a new key, kept in [store], and returns its address. */
    private fun fresh(control: TorControlConnection, localPort: Int, store: ServiceKeyStore): String {
        val reply = control.addOnion(NEW_KEY, mapOf(Onion.PORT to "$LOOPBACK:$localPort"))
        val onion = reply[TorControlCommands.HS_ADDRESS]?.takeIf(Onion::isValid)
            ?: throw IOException("Tor gave no onion address")
        val key = reply[TorControlCommands.HS_PRIVKEY] ?: throw IOException("Tor gave no service key")
        // Kept before anything else is done with the address: whatever happens next, it lasts.
        store.save(key)
        return onion
    }

    /** Takes [onion] off Tor: from then on it leads nowhere. Links already open stay open. */
    private fun retire(control: TorControlConnection, onion: String) {
        try {
            control.delOnion(onion)
        } catch (e: IOException) {
            Log.w(TAG, "Cannot retire an onion address", e)
        }
    }

    private companion object {
        const val TAG = "TorTransport"
        const val LOOPBACK = "127.0.0.1"

        /** Asks Tor for a fresh version 3 service key. */
        const val NEW_KEY = "NEW:ED25519-V3"
        const val BIND_TIMEOUT_MS = 10_000L
        const val CONTROL_TIMEOUT_MS = 30_000L
        const val BOOTSTRAP_TIMEOUT_MS = 180_000L
        const val RETRY_INTERVAL_MS = 60_000L
    }
}
