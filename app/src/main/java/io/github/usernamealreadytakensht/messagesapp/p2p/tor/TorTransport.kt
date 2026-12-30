package io.github.usernamealreadytakensht.messagesapp.p2p.tor

import io.github.usernamealreadytakensht.messagesapp.p2p.Group
import java.io.File
import IPtProxy.Controller
import IPtProxy.OnTransportEvents
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.Onion
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import io.github.usernamealreadytakensht.messagesapp.p2p.PeerInfo
import io.github.usernamealreadytakensht.messagesapp.p2p.SocketDuplex
import io.github.usernamealreadytakensht.messagesapp.p2p.SocksRoute
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import net.freehaven.tor.control.TorControlCommands
import net.freehaven.tor.control.TorControlConnection
import org.torproject.jni.TorService
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * Links devices across the Internet through Tor, with no server of our own.
 *
 * This device runs Tor and publishes onion services: addresses that can be dialed from anywhere,
 * whatever sits between, and that give away neither end's IP address. An onion address cannot be
 * guessed or looked up, so only those who were given one can come knocking there, and so see
 * whether this device is on. A profile has several, each with its own door on this device, so
 * that who comes in is held to what that address is for.
 *
 * - One for each contact, told to that contact over a link and written nowhere else. Nobody
 *   else is let in there, and when the contact goes, so does the address: the others notice
 *   nothing.
 * - The one for invitations, which is in the link and the QR code: where someone who is not a
 *   contact yet comes to ask. Whoever holds the link can see whether it answers, which is why it
 *   can be switched off, and replaced without any contact noticing.
 * - One for each link made to be used once, see [newOneTimeLink]: it is gone as soon as someone
 *   came in through it.
 *
 * Before each contact had its own, they all shared one. It is still published after an update,
 * until every contact has been told its own.
 *
 * Tor only carries the stream. Who is at the other end is still decided by the usual handshake.
 */
class TorTransport(
    private val context: Context,
    private val node: P2pNode,
    private val scope: CoroutineScope,
    /** Where the keys of the addresses are kept. */
    private val keys: KeyStore,
    /** Whether the address for invitations is published at all, see [setInvitations]. */
    @Volatile private var invitations: Boolean = true,
    /** The bridges Tor goes through, as [Bridges] writes them; none, and it connects by itself. */
    private val bridges: List<String> = emptyList(),
    /** Told when the programs of the bridges are about to start, and when they have: see [configure]. */
    private val plugging: (Boolean) -> Unit = {},
    private val onEvent: (String) -> Unit = {},
) {
    enum class Status { OFF, STARTING, ON }

    /**
     * Keeps the keys of the onion services, each under a name. Whoever holds one can sit at
     * that address and see who comes knocking, and the names say who the contacts are: none
     * of it is to be kept in the clear.
     */
    interface KeyStore {
        fun load(name: String): String?

        /** Keeps [value] under [name] for good before returning; null forgets what is there. */
        fun save(name: String, value: String?)

        /** Every name something is kept under. */
        fun names(): Set<String>
    }

    private val _status = MutableStateFlow(Status.OFF)
    val status: StateFlow<Status> = _status.asStateFlow()

    /** A link made to be used once: where it leads, and when it stops working if nobody used it. */
    data class OneTimeLink(val onion: String, val expiresAt: Long)

    private val _oneTimeLinks = MutableStateFlow<List<OneTimeLink>>(emptyList())

    /** The links made to be used once that nobody has used yet, oldest first. */
    val oneTimeLinks: StateFlow<List<OneTimeLink>> = _oneTimeLinks.asStateFlow()

    private var started = false
    private var service: TorService? = null

    /** One published address, and the door on this device it leads to. */
    private class Service(val onion: String, val server: ServerSocket)

    /** How to talk to Tor; null until it is up. Read and changed under [publishing]. */
    private var control: TorControlConnection? = null

    /** What is published, by the name its key is kept under. Read and changed under [publishing]. */
    private val services = HashMap<String, Service>()
    private val publishing = Any()

    /** Gives each new contact its address. */
    private var watching: Job? = null

    init {
        node.onAddressTold = ::told
    }

    /**
     * The contact [peerId] is one no more: its address is retired and leads nowhere from now
     * on, so that it can no longer tell whether this device is on. No one else knew it.
     */
    suspend fun drop(peerId: String) {
        val shared = withContext(Dispatchers.IO) {
            synchronized(publishing) {
                close(PEER + peerId, forget = true)
                keys.save(TOLD + peerId, null)
                // It may have been the last one the shared address was kept for.
                retireShared()
            }
        }
        node.setOwnAddress(peerId, null)
        if (shared) sharedRetired()
    }

    /**
     * Replaces the address for invitations: a link or QR code handed out before stops working.
     * Contacts are not affected, they dial their own. While invitations are off this only
     * forgets the old key, and the address is new when they come back on.
     */
    suspend fun newInvite() = withContext(Dispatchers.IO) {
        var failed: IOException? = null
        val now = synchronized(publishing) {
            val control = control
            if (control == null || INVITE !in services) {
                keys.save(INVITE, null)
                return@synchronized null
            }
            close(INVITE, forget = true)
            try {
                open(control, INVITE) { node.accept(it, Transport.TOR, door = INVITE) }
            } catch (e: IOException) {
                failed = e
            }
            announced()
        }
        if (now == null) {
            onEvent("The link will be new the next time invitations are open")
            return@withContext
        }
        // The old one is retired whatever became of the new: it is no longer shown as the link.
        node.announceOnion(now.first, now.second)
        val why = failed
        if (why == null) {
            onEvent("New link, at ${now.second?.take(8)}…: the old one is retired")
        } else {
            onEvent("The old link is retired, the new one is not there yet: ${why.message}")
            reopenInvite()
        }
    }

    /** Tries again to open the address for invitations, which should be open and is not. */
    private fun reopenInvite() = scope.launch(Dispatchers.IO) {
        repeat(INVITE_RETRIES) {
            delay(INVITE_RETRY_MS)
            val now = synchronized(publishing) {
                val control = control ?: return@launch
                // Closed on purpose meanwhile, or opened by something else.
                if (!invitations || INVITE in services) return@launch
                try {
                    open(control, INVITE) { node.accept(it, Transport.TOR, door = INVITE) }
                } catch (_: IOException) {
                    return@synchronized null
                }
                announced()
            }
            if (now != null) {
                onEvent("New link, at ${now.second?.take(8)}…")
                node.announceOnion(now.first, now.second)
                return@launch
            }
        }
        onEvent("The new link could not be made: closing and opening invitations tries again")
    }

    /**
     * Opens or closes the address for invitations. Closed, the link and QR code lead nowhere:
     * nobody can ask to be a contact, nor tell from them whether this device is on. Links made
     * to be used once are not affected.
     */
    suspend fun setInvitations(on: Boolean) = withContext(Dispatchers.IO) {
        val now = synchronized(publishing) {
            invitations = on
            val control = control ?: return@synchronized null
            if (on == (INVITE in services)) return@synchronized null
            if (on) open(control, INVITE) { node.accept(it, Transport.TOR, door = INVITE) } else close(INVITE, forget = false)
            announced()
        } ?: return@withContext
        onEvent(if (now.second == null) "Invitations closed: the link leads nowhere" else "Invitations open at ${now.second?.take(8)}…")
        node.announceOnion(now.first, now.second)
    }

    /**
     * Makes an address for a link that works once: the first person who comes in through it
     * becomes a request for the user to answer, whether or not invitations are open, and the
     * address is retired at once. Returns the address to put in the link.
     */
    @Throws(IOException::class)
    suspend fun newOneTimeLink(): String = withContext(Dispatchers.IO) {
        val onion = synchronized(publishing) {
            val control = control ?: throw IOException("Tor is not ready yet")
            if (services.keys.count { it.startsWith(ONCE) } >= MAX_ONE_TIME_LINKS) {
                throw IOException("Too many one-time links are waiting to be used")
            }
            // The time first, so that sorting the names gives the order they were made in.
            val random = ByteArray(8).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }
            val name = "$ONCE%013d_$random".format(System.currentTimeMillis())
            openOnce(control, name).onion.also { listOneTimeLinks() }
        }
        onEvent("New one-time link, at ${onion.take(8)}…")
        onion
    }

    /** Retires the one-time link at [onion], or all of them when null: they lead nowhere. */
    suspend fun cancelOneTimeLinks(onion: String? = null) = withContext(Dispatchers.IO) {
        val gone = synchronized(publishing) {
            val names = services.filter { (name, door) ->
                name.startsWith(ONCE) && (onion == null || door.onion == onion)
            }.keys.toList()
            names.forEach { close(it, forget = true) }
            if (control == null && onion == null) {
                keys.names().filter { it.startsWith(ONCE) }.forEach { keys.save(it, null) }
            }
            listOneTimeLinks()
            names.size
        }
        if (gone > 0) onEvent("$gone one-time link${if (gone == 1) "" else "s"} cancelled")
    }

    /** Starts Tor and the onion services. Does nothing if already started. */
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
                watching?.cancel()
                node.routeByOnion = null
                node.announceOnion(null)
                _status.value = Status.OFF
                synchronized(publishing) {
                    control = null
                    services.values.forEach { it.server.closeQuietly() }
                    services.clear()
                    listOneTimeLinks()
                }
                synchronized(this@TorTransport) { started = false }
            }
        }
    }

    /** The app is on screen again: contacts that could not be reached get another try. */
    fun onForeground() {
        if (_status.value != Status.ON) return
        node.dialContacts()
        scope.launch { expireOneTimeLinks() }
    }

    /**
     * Retires the links made to be used once that nobody used in time: a link given out and
     * forgotten does not stay a way in for ever.
     */
    private suspend fun expireOneTimeLinks() = withContext(Dispatchers.IO) {
        val gone = synchronized(publishing) {
            val names = services.keys.filter { it.startsWith(ONCE) && expired(it) }
            names.forEach { close(it, forget = true) }
            if (names.isNotEmpty()) listOneTimeLinks()
            names.size
        }
        if (gone > 0) onEvent("$gone one-time link${if (gone == 1) "" else "s"} nobody used expired")
    }

    /** When the link kept under [name] was made: it is written in the name. */
    private fun madeAt(name: String) = name.removePrefix(ONCE).substringBefore('_').toLongOrNull() ?: 0L

    private fun expired(name: String) = System.currentTimeMillis() >= madeAt(name) + ONE_TIME_LINK_LIFE_MS

    /** The programs bridges speak through; there can only ever be one of these. */
    private var plugs: Controller? = null

    /**
     * Writes what Tor reads when it starts: the bridges, each transport's program started
     * first, or nothing at all. Tor only reads it once, so it is for the first start alone.
     *
     * Those programs are not Kotlin: if one takes the app down with it there is nothing to
     * catch, so who made this is told before and after, and can tell on the next run.
     */
    private fun configure() {
        if (service != null) return
        val torrc = TorService.getTorrc(context)
        if (bridges.isEmpty()) {
            torrc.delete()
            return
        }
        plugging(true)
        try {
            plug(torrc)
        } catch (e: LinkageError) {
            // Without its bridges Tor is not started at all: it would show on the network.
            throw IOException("Bridges cannot run on this device", e)
        } finally {
            plugging(false)
        }
    }

    private fun plug(torrc: File) {
        val plugs = plugs ?: Controller(
            context.getDir("transports", Context.MODE_PRIVATE).absolutePath, false, false, "ERROR",
            object : OnTransportEvents {
                override fun connected(name: String?) = Unit

                override fun error(name: String?, error: Exception?) = onEvent("Bridge transport $name failed: ${error?.message}")

                // Also what a bridge that cannot be reached ends as, while the others carry on.
                override fun stopped(name: String?, error: Exception?) {
                    if (error != null) onEvent("A $name bridge gave up: ${error.message}")
                }
            },
        ).also { this.plugs = it }
        // Snowflake finds its way through a broker, which the bridge's line names.
        bridges.firstOrNull { Bridges.transport(it) == Bridges.SNOWFLAKE }?.let { line ->
            Bridges.argument(line, "url")?.let { plugs.snowflakeBrokerUrl = it }
            Bridges.argument(line, "fronts")?.let { plugs.snowflakeFrontDomains = it }
            Bridges.argument(line, "ice")?.let { plugs.snowflakeIceServers = it }
        }
        val ports = HashMap<String, Int>()
        for (transport in bridges.mapNotNull(Bridges::transport).distinct()) {
            try {
                plugs.start(transport, "")
                ports[transport] = plugs.port(transport).toInt()
            } catch (e: Exception) {
                onEvent("Bridge transport $transport did not start: ${e.message}")
            }
        }
        torrc.parentFile?.mkdirs()
        torrc.writeText(Bridges.torrc(bridges, ports))
        onEvent("Tor goes through ${bridges.size} bridge${if (bridges.size == 1) "" else "s"}")
    }

    /**
     * Asks Tor for new routes: what is dialed from now on goes another way. The addresses of
     * this device stay what they are, and so do the links that are up.
     */
    suspend fun newIdentity(): Boolean = withContext(Dispatchers.IO) {
        val control = synchronized(publishing) { control } ?: return@withContext false
        try {
            control.signal(TorControlCommands.SIGNAL_NEWNYM)
            onEvent("New Tor identity: new routes from now on")
            true
        } catch (e: IOException) {
            onEvent("Tor did not take a new identity: ${e.message}")
            false
        }
    }

    private suspend fun run() {
        configure()
        val service = bind()
        val control = awaitControl(service)
        awaitBootstrap(control)
        val socksPort = service.socksPort
        if (socksPort <= 0) throw IOException("Tor has no SOCKS port")

        val now = synchronized(publishing) {
            this.control = control
            if (invitations) open(control, INVITE) { node.accept(it, Transport.TOR, door = INVITE) }
            if (keys.load(SHARED) != null) {
                open(control, SHARED) { node.accept(it, Transport.TOR, door = SHARED) }
                // Nobody left to wait for, as when there is no contact at all.
                retireShared()
            }
            for (name in keys.names().filter { it.startsWith(ONCE) }.sorted()) {
                // Ran out while the app was not running: it is not put back.
                if (expired(name)) keys.save(name, null) else openOnce(control, name)
            }
            listOneTimeLinks()
            announced()
        }
        node.routeByOnion = { address -> SocksRoute(socksPort, "$address.onion", Onion.PORT) }
        node.announceOnion(now.first, now.second)
        give(contacts())
        giveGroups(liveGroups(node.groups.value))
        _status.value = Status.ON
        Log.i(TAG, "Reachable through Tor")
        val asked = now.second?.let { "invitations at ${it.take(8)}…" } ?: "invitations closed"
        onEvent("Tor ready, each contact has its own address to reach this device, $asked")

        watching?.cancel()
        watching = scope.launch {
            launch {
                node.groups.map(::liveGroups).distinctUntilChanged().collect { giveGroups(it) }
            }
            node.peers.map { peers -> peers.values.filter(PeerInfo::isContact).map(PeerInfo::id).toSet() }
                .distinctUntilChanged()
                .collect { give(it) }
        }
        node.dialContacts()
        while (true) {
            delay(RETRY_INTERVAL_MS)
            node.dialContacts(onlyWithUnsent = true)
            expireOneTimeLinks()
        }
    }

    private fun contacts(): Set<String> =
        node.peers.value.values.filter(PeerInfo::isContact).map(PeerInfo::id).toSet()

    /** Publishes an address for each of [contacts] that has none yet, and tells them. */
    private suspend fun give(contacts: Set<String>) = withContext(Dispatchers.IO) {
        val made = synchronized(publishing) {
            val control = control ?: return@synchronized emptyList()
            contacts.filter { PEER + it !in services }.mapNotNull { id ->
                // Looked up again: it may have stopped being a contact since the list was made.
                if (node.peers.value[id]?.isContact != true) return@mapNotNull null
                try {
                    // Its own door: nobody else has any business there.
                    id to open(control, PEER + id) { node.accept(it, Transport.TOR, expected = id) }.onion
                } catch (e: IOException) {
                    onEvent("Cannot make a Tor address for a contact: ${e.message}")
                    null
                }
            }
        }
        for ((id, onion) in made) node.setOwnAddress(id, onion)
    }

    private fun liveGroups(groups: Map<String, Group>): Set<String> = groups.values.filter { it.isLive }.map { it.id }.toSet()

    /**
     * Publishes an address for each of the groups this device is in, [live], where the others
     * of that group and nobody else reach it; the address of a group it is in no more leads
     * nowhere from then on.
     */
    private suspend fun giveGroups(live: Set<String>) = withContext(Dispatchers.IO) {
        val made = synchronized(publishing) {
            val control = control ?: return@synchronized emptyList()
            for (name in keys.names().filter { it.startsWith(GROUP) && it.removePrefix(GROUP) !in live }) {
                close(name, forget = true)
            }
            live.filter { GROUP + it !in services }.mapNotNull { id ->
                // Looked up again: it may have been left since the list was made.
                if (node.groups.value[id]?.isLive != true) return@mapNotNull null
                try {
                    id to open(control, GROUP + id) { node.accept(it, Transport.TOR, member = true, door = GROUP + id) }.onion
                } catch (e: IOException) {
                    onEvent("Cannot make a Tor address for a group: ${e.message}")
                    null
                }
            }
        }
        for ((id, onion) in made) node.setGroupAddress(id, onion)
    }

    /**
     * A contact was told, over a link, that it reaches this device at [onion]. Once all of them
     * know their own address, the one they shared is of no use any more.
     */
    private fun told(peerId: String, onion: String) {
        scope.launch(Dispatchers.IO) {
            val retired = synchronized(publishing) {
                if (SHARED !in services || services[PEER + peerId]?.onion != onion) return@synchronized false
                if (keys.load(TOLD + peerId) == null) keys.save(TOLD + peerId, "1")
                retireShared()
            }
            if (retired) sharedRetired()
        }
    }

    /**
     * Retires the address contacts used to share once none of them needs it, and returns
     * whether it did. Called under [publishing].
     */
    private fun retireShared(): Boolean {
        if (SHARED !in services) return false
        if (contacts().any { keys.load(TOLD + it) == null }) return false
        close(SHARED, forget = true)
        keys.names().filter { it.startsWith(TOLD) }.forEach { keys.save(it, null) }
        return true
    }

    private suspend fun sharedRetired() {
        onEvent("Every contact knows its own address: the one they shared is retired")
        val now = synchronized(publishing) { announced() }
        node.announceOnion(now.first, now.second)
    }

    /** The address contacts still share, if any, and the one for invitations. Called under [publishing]. */
    private fun announced(): Pair<String?, String?> = services[SHARED]?.onion to services[INVITE]?.onion

    /** Called under [publishing]. */
    private fun listOneTimeLinks() {
        _oneTimeLinks.value = services.filterKeys { it.startsWith(ONCE) }.toSortedMap()
            .map { (name, door) -> OneTimeLink(door.onion, madeAt(name) + ONE_TIME_LINK_LIFE_MS) }
    }

    /**
     * Publishes the address of a link that works once, kept under [name]. Those who come are
     * seen one at a time, so that only the first to prove who it is gets in.
     */
    private fun openOnce(control: TorControlConnection, name: String): Service {
        val oneAtATime = Mutex()
        return open(control, name) { duplex ->
            oneAtATime.withLock {
                // Used or cancelled meanwhile, or too old: whatever the clock that retires it
                // is doing, nobody comes in through a link whose time is over.
                if (synchronized(publishing) { name !in services } || expired(name)) {
                    duplex.close()
                    return@withLock
                }
                val who = node.accept(duplex, Transport.TOR, invited = true, door = name) ?: return@withLock
                withContext(Dispatchers.IO) {
                    synchronized(publishing) {
                        close(name, forget = true)
                        listOneTimeLinks()
                    }
                }
                onEvent("A one-time link was used by ${who.take(6)}: it is retired")
            }
        }
    }

    /**
     * Publishes the onion service whose key is kept under [name], on a door of its own, and
     * hands those who come through it to [handle]. The key is created the first time and kept,
     * so that the address stays the same from then on. Called under [publishing].
     */
    private fun open(control: TorControlConnection, name: String, handle: suspend (SocketDuplex) -> Unit): Service {
        // Tor hands incoming connections to this port, which nothing else can reach. The address
        // is spelled out because Android's loopback address is the IPv6 one, which is not the
        // one Tor is told to forward to.
        val server = ServerSocket(0, 50, InetAddress.getByName(LOOPBACK))
        val onion = try {
            publish(control, server.localPort, name)
        } catch (e: IOException) {
            server.closeQuietly()
            throw e
        }
        // A thread of its own: waiting at a door must not take one from those that do the work.
        thread(isDaemon = true, name = "tor-door") {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    return@thread
                }
                scope.launch { handle(SocketDuplex(client)) }
            }
        }
        return Service(onion, server).also { services[name] = it }
    }

    /**
     * Takes the address kept under [name] off Tor and shuts its door: from then on it leads
     * nowhere. Links already open stay open. With [forget] its key goes too, and the address
     * can never come back. Called under [publishing].
     */
    private fun close(name: String, forget: Boolean) {
        val service = services.remove(name)
        if (service != null) {
            try {
                control?.delOnion(service.onion)
            } catch (e: IOException) {
                Log.w(TAG, "Cannot retire an onion address", e)
            }
            service.server.closeQuietly()
        }
        if (forget) keys.save(name, null)
    }

    private fun ServerSocket.closeQuietly() {
        try {
            close()
        } catch (_: IOException) {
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
        // Through a bridge the first steps take longer, Snowflake's most of all.
        withTimeoutOrNull(if (bridges.isEmpty()) BOOTSTRAP_TIMEOUT_MS else BRIDGED_BOOTSTRAP_TIMEOUT_MS) {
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

    /** Publishes the onion service whose key is kept under [name] and returns its address. */
    private fun publish(control: TorControlConnection, localPort: Int, name: String): String {
        val target = mapOf(Onion.PORT to "$LOOPBACK:$localPort")
        val savedKey = keys.load(name)
        val reply = control.addOnion(savedKey ?: NEW_KEY, target)
        val onion = reply[TorControlCommands.HS_ADDRESS]?.takeIf(Onion::isValid)
            ?: throw IOException("Tor gave no onion address")
        if (savedKey == null) {
            val key = reply[TorControlCommands.HS_PRIVKEY]
            if (key == null) {
                control.delOnion(onion)
                throw IOException("Tor gave no service key")
            }
            // Kept before anything else is done with the address: whatever happens next, it lasts.
            keys.save(name, key)
        }
        return onion
    }

    companion object {
        /** The name the key of the address for invitations is kept under. */
        const val INVITE = "service_key"

        /** The name of the key of the address all contacts shared, before each had its own. */
        const val SHARED = "contact_key"

        /** How many links made to be used once can wait at the same time: each is an address to keep up. */
        const val MAX_ONE_TIME_LINKS = 5

        /** How long a link made to be used once waits for someone to use it. */
        const val ONE_TIME_LINK_LIFE_MS = 7L * 24 * 3_600_000

        /** How often, and how far apart, a link that could not be made is tried again. */
        private const val INVITE_RETRIES = 5
        private const val INVITE_RETRY_MS = 15_000L

        /** Followed by a contact's id: the key of the address that contact was given. */
        const val PEER = "peer_"

        /** Followed by a group's id: the key of the address the others of that group were given. */
        private const val GROUP = "group_"

        /** Followed by a contact's id: it was told its own address, and needs the shared one no more. */
        private const val TOLD = "told_"

        /** Followed by when it was made and a random number: the key of a link to be used once. */
        private const val ONCE = "once_"

        private const val TAG = "TorTransport"
        private const val LOOPBACK = "127.0.0.1"

        /** Asks Tor for a fresh version 3 service key. */
        private const val NEW_KEY = "NEW:ED25519-V3"
        private const val BIND_TIMEOUT_MS = 10_000L
        private const val CONTROL_TIMEOUT_MS = 30_000L
        private const val BOOTSTRAP_TIMEOUT_MS = 180_000L
        private const val BRIDGED_BOOTSTRAP_TIMEOUT_MS = 420_000L
        private const val RETRY_INTERVAL_MS = 60_000L
    }
}
