package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * This device's end of the peer-to-peer network. It keeps at most one authenticated link per
 * peer and carries the chat over it.
 *
 * It does not know how peers are found or reached. Transports plug in from outside:
 * - discovery reports what it sees through [onPeerDiscovered] and [onPeerLost], with a [Route]
 *   to dial;
 * - a transport that receives a connection hands its stream to [accept];
 * - a transport that can try any peer by id, without seeing it first, sets [routeAnywhere].
 *
 * The node itself only listens for plain TCP ([start]), which the local network uses.
 */
class P2pNode(
    private val signer: Signer,
    name: String,
    private val scope: CoroutineScope,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /**
     * This device's Noise static key. It lives as long as the process and is never stored:
     * what vouches for it is the identity key, which signs it anew in every handshake.
     */
    private val noiseStatic = NoiseKeyPair.generate()

    /** This device's id, derived from its public key. */
    val id: String = Keys.fingerprint(signer.publicKey)

    /** This device's display name, as told to peers on the next connection. */
    @Volatile
    var name: String = name

    /** Turns a peer's onion address into a route through Tor, once Tor is ready. */
    @Volatile
    var routeByOnion: ((onion: String) -> Route?)? = null

    private val _onion = MutableStateFlow<String?>(null)

    /** Where this device can be reached through Tor, or null while it cannot. */
    val onion: StateFlow<String?> = _onion.asStateFlow()

    /** A route of last resort to a peer that no discovery sees, or null if there is none. */
    @Volatile
    var routeAnywhere: ((peerId: String) -> Route?)? = null

    /**
     * Told what happens on the network side, in words: who was seen, each attempt to connect and
     * why it failed. For someone trying to find out why a message does not go through.
     */
    @Volatile
    var onEvent: ((String) -> Unit)? = null

    private fun note(event: String) {
        onEvent?.invoke(event)
    }

    /** A peer as the journal names it: its name and the start of its id. */
    private fun label(peerId: String) = "${_peers.value[peerId]?.name ?: "?"} (${peerId.take(6)})"

    private fun describe(route: Route) = when (route) {
        is TcpRoute -> "${route.transport} ${route.endpoint.host}:${route.endpoint.port}"
        else -> route.transport.toString()
    }

    private val lock = Mutex()
    private val links = HashMap<String, PeerLink>()
    /** Connection attempts in progress, each completed when it ends, whatever the outcome. */
    private val connecting = HashMap<String, CompletableDeferred<Unit>>()

    /** When a contact seen by discovery was last dialed without being asked, by peer id. */
    private val autoDialedAt = ConcurrentHashMap<String, Long>()
    private var server: ServerSocket? = null

    private val _peers = MutableStateFlow<Map<String, PeerInfo>>(emptyMap())

    /** Every peer that is a contact, visible, connected, or has a conversation, by id. */
    val peers: StateFlow<Map<String, PeerInfo>> = _peers.asStateFlow()

    private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())

    /** Conversations by peer id, oldest message first. */
    val messages: StateFlow<Map<String, List<ChatMessage>>> = _messages.asStateFlow()

    /**
     * Puts back the conversations of a previous run, before anything else happens. What had
     * not been confirmed by the peer then is sent again when a link opens: at worst the peer
     * gets it twice and keeps one.
     */
    fun restoreMessages(conversations: Map<String, List<ChatMessage>>) {
        _messages.value = conversations.mapValues { (_, messages) ->
            messages.map { message ->
                val unconfirmed = message.outgoing &&
                    (message.status == ChatMessage.Status.SENDING || message.status == ChatMessage.Status.SENT)
                if (unconfirmed) message.copy(status = ChatMessage.Status.FAILED) else message
            }
        }
    }

    /**
     * Starts accepting TCP connections and returns the port in use: [preferredPort] when it is
     * free, any free port otherwise. Blocking; safe to call again.
     */
    @Synchronized
    @Throws(IOException::class)
    fun start(preferredPort: Int = 0): Int {
        server?.let { return it.localPort }
        val socket = try {
            ServerSocket(preferredPort)
        } catch (_: IOException) {
            ServerSocket(0)
        }
        server = socket
        scope.launch(Dispatchers.IO) {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    return@launch
                }
                scope.launch { accept(SocketDuplex(client), Transport.LAN) }
            }
        }
        return socket.localPort
    }

    /** Stops accepting TCP connections and closes every link. */
    suspend fun stop() {
        synchronized(this) {
            try {
                server?.close()
            } catch (_: IOException) {
            }
            server = null
        }
        lock.withLock { links.values.toList() }.forEach { it.close() }
    }

    /**
     * Records that [route] currently leads to the peer [id].
     *
     * @param nameIsHint the transport could only carry part of the name: keep a name already
     *   known rather than replace it.
     */
    fun onPeerDiscovered(id: String, name: String, route: Route, nameIsHint: Boolean = false) {
        if (id == this.id) return
        val isNews = _peers.value[id]?.routes?.get(route.transport) != route
        _peers.update { peers ->
            val known = peers[id]
            peers + (id to (known?.copy(
                name = if (nameIsHint) known.name else name,
                routes = known.routes + (route.transport to route),
            ) ?: PeerInfo(id, name, routes = mapOf(route.transport to route))))
        }
        if (isNews) note("Seen ${label(id)} at ${describe(route)}")
        dialIfContact(id)
    }

    /**
     * Links to a contact as soon as it comes within reach, so that nobody has to open the
     * conversation first and messages that could not leave get their chance. Discovery reports
     * the same peer over and over: a failed attempt is not repeated right away.
     */
    private fun dialIfContact(id: String) {
        val peer = _peers.value[id] ?: return
        if (!peer.isContact || peer.state != LinkState.DISCONNECTED) return
        val time = now()
        val last = autoDialedAt[id]
        if (last != null && time - last < AUTO_DIAL_INTERVAL_MS) return
        autoDialedAt[id] = time
        scope.launch { connectTo(id) }
    }

    /** Records this device's own onion address and tells every connected peer about it. */
    suspend fun announceOnion(onion: String?) {
        _onion.value = onion
        for (link in lock.withLock { links.values.toList() }) {
            try {
                link.send(Frame.Address(onion))
            } catch (_: IOException) {
            }
        }
    }

    /** Records that the peer [id] can no longer be reached through [transport]. */
    fun onPeerLost(id: String, transport: Transport) {
        if (_peers.value[id]?.routes?.containsKey(transport) == true) note("Lost sight of ${label(id)} on $transport")
        _peers.update { peers ->
            val known = peers[id] ?: return@update peers
            val left = known.copy(routes = known.routes - transport)
            val forgettable = !left.isContact && left.routes.isEmpty() &&
                left.state == LinkState.DISCONNECTED && _messages.value[id].isNullOrEmpty()
            if (forgettable) peers - id else peers + (id to left)
        }
    }

    /**
     * Keeps the peer [id] in the list even when nothing sees it. Without a [name], it shows
     * under the start of its id until it connects and tells its own.
     *
     * @param verified the id came from the person (typed in, scanned), see [PeerInfo.isVerified].
     * @param onion where the person can be reached through Tor, if they said so.
     */
    fun addContact(id: String, name: String? = null, verified: Boolean = false, onion: String? = null) {
        if (id == this.id) return
        val address = onion?.takeIf(Onion::isValid)
        _peers.update { peers ->
            val known = peers[id]
            peers + (id to (known?.copy(
                isContact = true,
                isVerified = known.isVerified || verified,
                onion = address ?: known.onion,
            ) ?: PeerInfo(id, name ?: id.take(8), isContact = true, isVerified = verified, onion = address)))
        }
    }

    /**
     * Tries to link to every contact that is not connected, or with [onlyWithUnsent] only to
     * those a message is waiting for. For transports that reach a peer without seeing it first.
     */
    fun dialContacts(onlyWithUnsent: Boolean = false) {
        for (peer in _peers.value.values) {
            if (!peer.isContact || peer.state != LinkState.DISCONNECTED) continue
            if (onlyWithUnsent && !hasUnsent(peer.id)) continue
            scope.launch { connectTo(peer.id) }
        }
    }

    /**
     * Asks every open link for a sign of life and closes those that give none. For when the
     * app comes back on screen: a link can have died while this device was asleep, and waiting
     * for the usual silence to run out would leave messages going nowhere meanwhile.
     */
    suspend fun checkLinks() {
        val open = lock.withLock { links.values.toList() }
        val asked = System.nanoTime()
        for (link in open) {
            try {
                link.send(Frame.Ping)
            } catch (_: IOException) {
                link.close()
            }
        }
        delay(LINK_CHECK_MS)
        // Silent for as long as the question has been out: nothing came back.
        val waitedMs = (System.nanoTime() - asked) / 1_000_000
        for (link in open) if (link.silentForMs >= waitedMs) link.close()
    }

    private fun hasUnsent(peerId: String) =
        _messages.value[peerId].orEmpty().any { it.outgoing && it.status == ChatMessage.Status.FAILED }

    /** Records whether the user vouches for the peer [id], see [PeerInfo.isVerified]. */
    fun setVerified(id: String, verified: Boolean) {
        _peers.update { peers ->
            val known = peers[id] ?: return@update peers
            peers + (id to known.copy(isContact = true, isVerified = verified))
        }
    }

    /**
     * Forgets the peer [id]: its link, its conversation and the user's trust in it. It stays
     * listed as a stranger for as long as discovery sees it.
     */
    suspend fun removeContact(id: String) {
        lock.withLock { links.remove(id) }?.close()
        _messages.update { it - id }
        _peers.update { peers ->
            val known = peers[id] ?: return@update peers
            if (known.routes.isEmpty()) {
                peers - id
            } else {
                peers + (id to PeerInfo(id, known.name, routes = known.routes))
            }
        }
    }

    /** Dials [route] and returns the id of the peer that answered and proved its identity. */
    @Throws(IOException::class)
    suspend fun connect(route: Route, expected: String? = null): String {
        val duplex = try {
            route.dial()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            throw e as? IOException ?: IOException(e)
        }
        val link = try {
            handshake(duplex, route.transport, initiatedByUs = true, expected)
        } catch (e: IOException) {
            duplex.close()
            throw e
        }
        adopt(link, route)
        return link.remote.id
    }

    /** Takes over a stream opened by another device. Closes it if the handshake fails. */
    suspend fun accept(duplex: Duplex, transport: Transport) {
        try {
            adopt(handshake(duplex, transport, initiatedByUs = false), null)
        } catch (e: IOException) {
            note("Incoming $transport connection dropped: ${e.message}")
            duplex.close()
        }
    }

    /**
     * Connects to a known peer if it is not connected yet, trying its routes in order of
     * preference. Returns whether a link is up.
     */
    suspend fun connectTo(peerId: String): Boolean {
        var underway: CompletableDeferred<Unit>? = null
        val attempt = CompletableDeferred<Unit>()
        val routes = lock.withLock {
            if (links.containsKey(peerId)) return true
            underway = connecting[peerId]
            if (underway != null) return@withLock emptyList()
            val peer = _peers.value[peerId] ?: return false
            val routes = peer.routes.values.sortedBy { it.transport } +
                listOfNotNull(peer.onion?.let { routeByOnion?.invoke(it) }, routeAnywhere?.invoke(peerId))
            if (routes.isEmpty()) {
                val tor = when {
                    peer.onion == null -> "its Tor address is not known yet"
                    routeByOnion == null -> "Tor is not ready here"
                    else -> "Tor gave no route"
                }
                note("No way to reach ${label(peerId)}: not seen nearby, $tor")
                return false
            }
            connecting[peerId] = attempt
            setState(peerId, LinkState.CONNECTING)
            routes
        }
        // Someone else is already dialing this peer: its outcome is ours.
        underway?.let {
            it.await()
            return linkFor(peerId) != null
        }
        try {
            for (route in routes) {
                note("Dialing ${label(peerId)} by ${describe(route)}")
                try {
                    connect(route, expected = peerId)
                } catch (e: IOException) {
                    note("${describe(route)} to ${label(peerId)} failed: ${e.message ?: e.javaClass.simpleName}")
                }
                if (linkFor(peerId) != null) break
            }
        } finally {
            withContext(NonCancellable) {
                lock.withLock {
                    connecting.remove(peerId)
                    if (!links.containsKey(peerId)) setState(peerId, LinkState.DISCONNECTED)
                }
                attempt.complete(Unit)
            }
        }
        return linkFor(peerId) != null
    }

    /**
     * Sends [text] to a peer, connecting first if needed. The outcome shows in [messages]; a
     * message that could not leave is sent again when a link to the peer opens.
     */
    suspend fun sendText(peerId: String, text: String) {
        val message = ChatMessage(
            id = UUID.randomUUID().toString(),
            peerId = peerId,
            text = text,
            timestamp = now(),
            outgoing = true,
            status = ChatMessage.Status.SENDING,
        )
        append(message)
        val link = linkFor(peerId) ?: run {
            connectTo(peerId)
            linkFor(peerId)
        }
        val sent = link != null && try {
            link.send(Frame.Text(message.id, message.text, message.timestamp))
            true
        } catch (_: IOException) {
            false
        }
        note(if (sent) "Message handed to the link to ${label(peerId)}" else "Message to ${label(peerId)} could not leave")
        advance(peerId, message.id, if (sent) ChatMessage.Status.SENT else ChatMessage.Status.FAILED)
        // A link may have opened just as this attempt gave up.
        if (!sent) linkFor(peerId)?.let { resendFailed(it) }
    }

    /** Sends again, over a link that just opened, what could not be sent before. */
    private suspend fun resendFailed(link: PeerLink) {
        val peerId = link.remote.id
        val failed = _messages.value[peerId].orEmpty()
            .filter { it.outgoing && it.status == ChatMessage.Status.FAILED }
        for (message in failed) {
            if (!retry(peerId, message.id)) continue
            val sent = try {
                link.send(Frame.Text(message.id, message.text, message.timestamp))
                true
            } catch (_: IOException) {
                false
            }
            advance(peerId, message.id, if (sent) ChatMessage.Status.SENT else ChatMessage.Status.FAILED)
            if (!sent) return
        }
    }

    /** Puts a failed message back to sending; false if something else already took it. */
    private fun retry(peerId: String, msgId: String): Boolean {
        var taken = false
        _messages.update { all ->
            taken = false
            val conversation = all[peerId] ?: return@update all
            all + (peerId to conversation.map { message ->
                if (message.outgoing && message.id == msgId && message.status == ChatMessage.Status.FAILED) {
                    taken = true
                    message.copy(status = ChatMessage.Status.SENDING)
                } else {
                    message
                }
            })
        }
        return taken
    }

    private suspend fun linkFor(peerId: String): PeerLink? = lock.withLock { links[peerId] }

    /** Runs the handshake, giving up if the other side stalls. */
    private suspend fun handshake(
        duplex: Duplex,
        transport: Transport,
        initiatedByUs: Boolean,
        expected: String? = null,
    ): PeerLink =
        withContext(Dispatchers.IO) {
            // Closing the stream is what unblocks a read that would otherwise wait forever.
            val watchdog = scope.launch {
                delay(HANDSHAKE_TIMEOUT_MS)
                duplex.close()
            }
            try {
                PeerLink.open(duplex, transport, signer, noiseStatic, name, initiatedByUs, now(), expected)
            } finally {
                watchdog.cancel()
            }
        }

    /**
     * Makes [link] the link to its peer, unless an equally fresh one wins.
     *
     * When two devices dial each other at the same moment, each ends up with two links. Both
     * then keep the one dialed by the device with the smaller id, so they agree without talking.
     * Outside that race a new link always replaces the old one, which is presumed dead.
     */
    private suspend fun adopt(link: PeerLink, dialed: Route?) {
        val peerId = link.remote.id
        var replaced: PeerLink? = null
        val kept = lock.withLock {
            val existing = links[peerId]
            val racing = existing != null && existing.initiatedByUs != link.initiatedByUs &&
                link.createdAt - existing.createdAt < RACE_WINDOW_MS
            if (racing) {
                val oursWins = id < peerId
                if (link.initiatedByUs != oursWins) return@withLock false
            }
            links[peerId] = link
            replaced = existing
            _peers.update { peers ->
                val known = peers[peerId]
                var routes = known?.routes.orEmpty()
                // A route the user typed by hand is worth remembering; discovery knows better.
                if (dialed != null && dialed.transport.isLocal && dialed.transport !in routes) {
                    routes = routes + (dialed.transport to dialed)
                }
                peers + (peerId to (known ?: PeerInfo(peerId, link.remote.name)).copy(
                    name = link.remote.name,
                    state = LinkState.CONNECTED,
                    routes = routes,
                    linkedVia = link.transport,
                    isContact = true,
                ))
            }
            true
        }
        replaced?.close()
        if (!kept) {
            link.close()
            return
        }
        note("Linked to ${label(peerId)} by ${link.transport}, ${if (link.initiatedByUs) "dialed from here" else "dialed by them"}")
        scope.launch(Dispatchers.IO) { readLoop(link) }
        scope.launch { pingLoop(link) }
        scope.launch {
            _onion.value?.let { onion ->
                try {
                    link.send(Frame.Address(onion))
                } catch (_: IOException) {
                }
            }
            resendFailed(link)
        }
    }

    private suspend fun readLoop(link: PeerLink) {
        val peerId = link.remote.id
        try {
            while (true) {
                when (val frame = link.read()) {
                    is Frame.Text -> {
                        receive(peerId, frame)
                        link.send(Frame.Ack(frame.msgId))
                    }

                    is Frame.Ack -> {
                        note("${label(peerId)} confirmed a message")
                        advance(peerId, frame.msgId, ChatMessage.Status.DELIVERED)
                    }
                    is Frame.Address -> setOnion(peerId, frame.onion)
                    Frame.Ping -> link.send(Frame.Pong)
                    else -> Unit
                }
            }
        } catch (e: IOException) {
            note("Link to ${label(peerId)} by ${link.transport} ended: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            link.close()
            withContext(NonCancellable) {
                lock.withLock {
                    // A replaced link must not take its replacement down with it.
                    if (links[peerId] === link) {
                        links.remove(peerId)
                        _peers.update { peers ->
                            val known = peers[peerId] ?: return@update peers
                            peers + (peerId to known.copy(state = LinkState.DISCONNECTED, linkedVia = null))
                        }
                    }
                }
                // What left over this link without being confirmed may never have arrived.
                unconfirm(peerId)
                linkFor(peerId)?.let { resendFailed(it) }
            }
        }
    }

    /** Marks what was sent to [peerId] but never confirmed as not sent, to be sent again. */
    private fun unconfirm(peerId: String) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            if (conversation.none { it.outgoing && it.status == ChatMessage.Status.SENT }) return@update all
            all + (peerId to conversation.map { message ->
                if (message.outgoing && message.status == ChatMessage.Status.SENT) {
                    message.copy(status = ChatMessage.Status.FAILED)
                } else {
                    message
                }
            })
        }
    }

    /** Keeps the link talking, and closes it when the peer has been silent for too long. */
    private suspend fun pingLoop(link: PeerLink) {
        while (!link.isClosed) {
            delay(PeerLink.PING_INTERVAL_MS)
            if (link.silentForMs > PeerLink.IDLE_TIMEOUT_MS) {
                link.close()
                return
            }
            try {
                link.send(Frame.Ping)
            } catch (_: IOException) {
                link.close()
            }
        }
    }

    private fun receive(peerId: String, frame: Frame.Text) {
        _messages.update { all ->
            val conversation = all[peerId].orEmpty()
            // The same message can arrive twice if the sender never saw our ack.
            if (conversation.any { !it.outgoing && it.id == frame.msgId }) return@update all
            all + (peerId to conversation + ChatMessage(
                id = frame.msgId,
                peerId = peerId,
                text = frame.text,
                timestamp = frame.timestamp,
                outgoing = false,
                status = ChatMessage.Status.RECEIVED,
                // A frame only ever arrives over a link, and every link is encrypted.
                encrypted = true,
            ))
        }
    }

    private fun append(message: ChatMessage) {
        _messages.update { all -> all + (message.peerId to all[message.peerId].orEmpty() + message) }
    }

    /** Moves an outgoing message forward; a status never goes backwards (an ack can beat SENT). */
    private fun advance(peerId: String, msgId: String, status: ChatMessage.Status) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            all + (peerId to conversation.map { message ->
                val canAdvance = message.outgoing && message.id == msgId && when (status) {
                    // An ack is the last word, even on a message given up on meanwhile.
                    ChatMessage.Status.DELIVERED -> message.status != ChatMessage.Status.DELIVERED

                    else -> message.status == ChatMessage.Status.SENDING
                }
                // Sent or confirmed: it went over a link, hence encrypted. A message from
                // before encryption stays marked as such, even if it is sent again.
                if (canAdvance) message.copy(status = status, encrypted = message.encrypted?.let { true }) else message
            })
        }
    }

    private fun setOnion(peerId: String, onion: String?) {
        if (onion != null && !Onion.isValid(onion)) return
        _peers.update { peers ->
            val known = peers[peerId] ?: return@update peers
            peers + (peerId to known.copy(onion = onion))
        }
    }

    private fun setState(peerId: String, state: LinkState) {
        _peers.update { peers ->
            val known = peers[peerId] ?: return@update peers
            peers + (peerId to known.copy(state = state))
        }
    }

    companion object {
        /** The TCP port tried first, so that a manual connection has a predictable target. */
        const val DEFAULT_PORT = 47800
        private const val HANDSHAKE_TIMEOUT_MS = 20_000L
        private const val RACE_WINDOW_MS = 5_000L
        private const val AUTO_DIAL_INTERVAL_MS = 10_000L
        private const val LINK_CHECK_MS = 4_000L
    }
}
