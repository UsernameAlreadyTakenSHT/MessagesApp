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
 * This device runs Tor and publishes an onion service: an address anyone can dial from anywhere,
 * whatever sits between them, and that gives away neither end's IP address. The address is told
 * to contacts in the QR code and over every link, and dialed when a contact is not nearby.
 *
 * Tor only carries the stream. Who is at the other end is still decided by the usual handshake.
 */
class TorTransport(
    private val context: Context,
    private val node: P2pNode,
    private val scope: CoroutineScope,
    /** Where this profile's service key is kept: a profile has its own onion address. */
    private val keys: ServiceKeyStore,
    private val onEvent: (String) -> Unit = {},
) {
    enum class Status { OFF, STARTING, ON }

    /**
     * Keeps the key of the onion service. Whoever holds it can sit at this profile's address
     * and see who comes knocking, so it is not to be kept in the clear.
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

    /** The onion service as published: how to talk to Tor, the local port, the address. */
    private class Published(val control: TorControlConnection, val localPort: Int, val onion: String)

    /** Null until the service is published. Read and changed under [publishing]. */
    private var published: Published? = null
    private val publishing = Any()

    /**
     * Gives this profile a new onion address and retires the old one, which then leads
     * nowhere: a link or QR code handed out before stops working. Who the user is does not
     * change. Contacts with an open link are told the new address at once, the others the next
     * time one opens, which this device must then be the one to start.
     *
     * Before Tor is up this only forgets the old key: the next start makes the new address.
     */
    suspend fun newAddress() = withContext(Dispatchers.IO) {
        val onion = synchronized(publishing) {
            val current = published
            if (current == null) {
                keys.save(null)
                return@synchronized null
            }
            val reply = current.control.addOnion(NEW_KEY, mapOf(Onion.PORT to "$LOOPBACK:${current.localPort}"))
            val onion = reply[TorControlCommands.HS_ADDRESS]?.takeIf(Onion::isValid)
                ?: throw IOException("Tor gave no onion address")
            val key = reply[TorControlCommands.HS_PRIVKEY] ?: throw IOException("Tor gave no service key")
            // Kept before the old one is dropped: whatever happens next, there is an address.
            keys.save(key)
            try {
                current.control.delOnion(current.onion)
            } catch (e: IOException) {
                Log.w(TAG, "Cannot retire the old onion address", e)
            }
            published = Published(current.control, current.localPort, onion)
            onion
        }
        if (onion == null) {
            onEvent("The Tor address will be new at the next start")
        } else {
            onEvent("New Tor address ${onion.take(8)}…, the old one is retired")
            node.announceOnion(onion)
            // Those who are not linked right now only learn it from a link opened from here.
            node.dialContacts()
        }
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

        val onion = synchronized(publishing) {
            publish(control, server.localPort).also { published = Published(control, server.localPort, it) }
        }
        node.routeByOnion = { address -> SocksRoute(socksPort, "$address.onion", Onion.PORT) }
        node.announceOnion(onion)
        _status.value = Status.ON
        Log.i(TAG, "Reachable through Tor")
        onEvent("Tor ready, reachable at ${onion.take(8)}…")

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
     * Publishes the onion service and returns its address. The service's key is created on the
     * first run and kept, so that the address stays the same from then on.
     */
    private fun publish(control: TorControlConnection, localPort: Int): String {
        val ports = mapOf(Onion.PORT to "$LOOPBACK:$localPort")
        val savedKey = keys.load()
        val reply = control.addOnion(savedKey ?: NEW_KEY, ports)
        val onion = reply[TorControlCommands.HS_ADDRESS]?.takeIf(Onion::isValid)
            ?: throw IOException("Tor gave no onion address")
        if (savedKey == null) {
            val key = reply[TorControlCommands.HS_PRIVKEY] ?: throw IOException("Tor gave no service key")
            keys.save(key)
        }
        return onion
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
