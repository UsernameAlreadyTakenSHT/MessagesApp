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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.ServerSocket
import java.util.Collections
import java.util.IdentityHashMap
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

    /**
     * Where contacts reach this device through Tor, or null while they cannot. Told to contacts
     * only, over a link: it is in no link or QR code.
     */
    val onion: StateFlow<String?> = _onion.asStateFlow()

    private val _invite = MutableStateFlow<String?>(null)

    /**
     * The address that goes in this device's link and QR code, or null while there is none:
     * where someone who is not a contact yet comes to ask.
     */
    val invite: StateFlow<String?> = _invite.asStateFlow()

    /**
     * Whether someone unknown who dials in becomes a request for the user to answer. When not,
     * such a link is closed at once; contacts and requests already waiting are not affected.
     */
    @Volatile
    var acceptsRequests: Boolean = true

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

    private val _blocked = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * Who the user wants to hear nothing from: the name each had when blocked, by id. A link
     * with one of them is closed as soon as the handshake says who it is.
     */
    val blocked: StateFlow<Map<String, String>> = _blocked.asStateFlow()

    private val _messages = MutableStateFlow<Map<String, List<ChatMessage>>>(emptyMap())

    /** Conversations by peer id, oldest message first. */
    val messages: StateFlow<Map<String, List<ChatMessage>>> = _messages.asStateFlow()

    private val _deletions = MutableStateFlow<Map<String, List<Deletion>>>(emptyMap())

    /** What was deleted here and the peer does not know yet, by peer id. Told when a link opens. */
    val deletions: StateFlow<Map<String, List<Deletion>>> = _deletions.asStateFlow()

    /** Puts back, from a previous run, the deletions peers were not told about. */
    fun restoreDeletions(deletions: Map<String, List<Deletion>>) {
        _deletions.value = deletions.filterValues { it.isNotEmpty() }
    }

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
        // What ran out of time while the app was closed is gone before anyone looks.
        expire()
    }

    private val _retention = MutableStateFlow(Retention())

    /** Told that what is kept changed in a way [_retention] does not show: time to look again. */
    private val lookAgain = MutableStateFlow(0)

    /**
     * What this device keeps of its conversations, see [Retention]: of all those that have no
     * rule of their own. Applied at once, and as time passes.
     */
    fun setRetention(retention: Retention) {
        _retention.value = retention
        expire()
    }

    /** What this device keeps of the conversation with [peerId] alone, or null for what the others keep. */
    fun setRetention(peerId: String, retention: Retention?) {
        _peers.update { peers ->
            val known = peers[peerId] ?: return@update peers
            if (known.retention == retention) peers else peers + (peerId to known.copy(retention = retention))
        }
        lookAgain.update { it + 1 }
        expire()
    }

    /**
     * How long messages stay in a conversation that starts, see [PeerInfo.timer], until one of
     * the two chooses otherwise; null for no limit. Conversations already there keep their own.
     */
    @Volatile
    var defaultTimer: MessageTimer? = null

    /** A new contact: unless a choice was already made, by them or here, the usual one applies. */
    private fun startTimer(peerId: String) {
        val timer = defaultTimer ?: return
        if (_peers.value[peerId]?.timerSetAt != 0L) return
        setTimer(peerId, timer)
    }

    /**
     * Chooses how long the messages exchanged with the contact [peerId] stay from now on, null
     * for as long as anyone likes, and tells it: at once over an open link, else when one next
     * opens. What was already written keeps the time it was written with.
     */
    fun setTimer(peerId: String, timer: MessageTimer?) {
        var changed = false
        _peers.update { peers ->
            changed = false
            val known = peers[peerId] ?: return@update peers
            if (!known.isContact || known.timer == timer) return@update peers
            changed = true
            // Later than the choice it replaces, whatever this device's clock says.
            peers + (peerId to known.copy(timer = timer, timerSetAt = maxOf(now(), known.timerSetAt + 1)))
        }
        if (!changed) return
        note("Messages with ${label(peerId)} ${describe(timer)}")
        scope.launch { linkFor(peerId)?.let { sendTimer(it) } }
    }

    /** Puts back, from a previous run, what [setTimer] or the contact itself chose. */
    fun restoreTimer(peerId: String, timer: MessageTimer?, setAt: Long) {
        _peers.update { peers ->
            val known = peers[peerId] ?: return@update peers
            peers + (peerId to known.copy(timer = timer, timerSetAt = setAt.coerceIn(0, MAX_TIMER_SET_AT)))
        }
    }

    private fun describe(timer: MessageTimer?) =
        if (timer == null) "stay from now on"
        else listOfNotNull(
            timer.sentMs?.let { "${it / 1000} s after they are sent" },
            timer.seenMs?.let { "${it / 1000} s after they are seen" },
        ).joinToString(" or ", prefix = "go ", postfix = ", from now on")

    /** Tells the contact at the other end of [link] how long messages stay, if that was ever chosen. */
    private suspend fun sendTimer(link: PeerLink) {
        val peer = _peers.value[link.remote.id] ?: return
        if (!peer.isContact || peer.timerSetAt == 0L) return
        try {
            link.send(Frame.Timer(peer.timer, peer.timerSetAt))
        } catch (_: IOException) {
        }
    }

    /**
     * Takes over the choice the peer made, unless one made here is the later of the two. Someone
     * who only asked can make one too: it is theirs to propose, and only matters once the user
     * says yes and writes back.
     */
    private fun adoptTimer(peerId: String, frame: Frame.Timer) {
        var adopted = false
        val setAt = frame.setAt.coerceIn(0, MAX_TIMER_SET_AT)
        _peers.update { peers ->
            adopted = false
            val known = peers[peerId] ?: return@update peers
            if (setAt <= known.timerSetAt) return@update peers
            adopted = known.timer != frame.timer
            peers + (peerId to known.copy(timer = frame.timer, timerSetAt = setAt))
        }
        if (adopted) note("${label(peerId)} chose: messages ${describe(frame.timer)}")
    }

    /**
     * The user saw the conversation with [peerId]: nothing in it is waiting to be seen any more,
     * and the messages that go some time after being seen start counting.
     */
    fun markSeen(peerId: String) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            if (conversation.all { it.seen }) return@update all
            val time = now()
            all + (peerId to conversation.map { message ->
                if (message.seen) return@map message
                // With a time from arriving as well, whichever runs out first.
                val counted = message.timer?.seenMs?.let { time + it }
                message.copy(seen = true, expiresAt = listOfNotNull(message.expiresAt, counted).minOrNull())
            })
        }
    }

    /**
     * Deletes what ran out of time, and what [Retention] no longer keeps. Runs by itself when
     * something is due; safe to call at any time, such as before conversations are shown.
     *
     * A message still on its way is left alone: it is not history yet, and its time has not
     * started for good.
     */
    fun expire() {
        // Messages that went here once seen, whose writer still holds a copy with no clock on it.
        val owed = HashMap<String, List<Deletion>>()
        _messages.update { all ->
            owed.clear()
            val time = now()
            val peers = _peers.value
            var changed = false
            val next = all.mapValues { (peerId, conversation) ->
                val keep = peers[peerId]?.retention ?: _retention.value
                // Most conversations, most of the time: nothing that time could take.
                if (keep == KEEP_ALL && conversation.none { it.expiresAt != null }) return@mapValues conversation
                val settled = conversation.filterNot { it.isOnItsWay }
                // These very messages, not ones that read the same: telling them apart costs nothing.
                val gone = Collections.newSetFromMap(IdentityHashMap<ChatMessage, Boolean>())
                settled.filterTo(gone) { message -> message.expiresAt?.let { it <= time } == true }
                gone.filter { !it.outgoing && it.timer?.seenMs != null }
                    .takeIf { it.isNotEmpty() }
                    ?.let { seen -> owed[peerId] = seen.map { Deletion(it.id, outgoing = false) } }
                keep.maxAgeMs?.let { age -> settled.filterTo(gone) { it.timestamp < time - age } }
                keep.maxCount?.let { count ->
                    val left = settled.filterNot { it in gone }
                    gone += left.take((left.size - count).coerceAtLeast(0))
                }
                if (gone.isEmpty()) return@mapValues conversation
                changed = true
                conversation.filterNot { it in gone }
            }
            if (changed) next else all
        }
        for ((peerId, deletions) in owed) owe(peerId, deletions)
    }

    /** When [expire] next has something to do, if time alone brings that. */
    private fun nextDeadline(): Long? {
        val peers = _peers.value
        var next: Long? = null
        for ((peerId, conversation) in _messages.value) {
            val age = (peers[peerId]?.retention ?: _retention.value).maxAgeMs
            for (message in conversation) {
                if (message.isOnItsWay) continue
                val due = listOfNotNull(message.expiresAt, age?.let { message.timestamp + it }).minOrNull() ?: continue
                if (next == null || due < next) next = due
            }
        }
        return next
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
        if (id == this.id || id in _blocked.value) return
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

    /**
     * Records this device's own onion addresses, see [onion] and [invite], and tells every
     * contact with an open link. Someone who only asked is told nothing.
     */
    suspend fun announceOnion(onion: String?, invite: String? = null) {
        _onion.value = onion
        _invite.value = invite
        for (link in lock.withLock { links.values.toList() }) {
            if (_peers.value[link.remote.id]?.isContact == true) sendAddress(link)
        }
    }

    /** Tells the contact at the other end of [link] where this device is dialed, if anywhere. */
    private suspend fun sendAddress(link: PeerLink) {
        val onion = _onion.value ?: return
        try {
            link.send(Frame.Address(onion, _invite.value))
        } catch (_: IOException) {
        }
    }

    /** Records that the peer [id] can no longer be reached through [transport]. */
    fun onPeerLost(id: String, transport: Transport) {
        if (_peers.value[id]?.routes?.containsKey(transport) == true) note("Lost sight of ${label(id)} on $transport")
        _peers.update { peers ->
            val known = peers[id] ?: return@update peers
            val left = known.copy(routes = known.routes - transport)
            val forgettable = !left.isContact && !left.isRequest && left.routes.isEmpty() &&
                left.state == LinkState.DISCONNECTED && _messages.value[id].isNullOrEmpty()
            if (forgettable) peers - id else peers + (id to left)
        }
    }

    /**
     * Keeps the peer [id] in the list even when nothing sees it. Without a [name], it shows
     * under the start of its id until it connects and tells its own.
     *
     * @param verified the id came from the person (typed in, scanned), see [PeerInfo.isVerified].
     * @param onion where the person said, over a link, that their contacts reach them.
     * @param invite the address in the person's link or QR code, see [PeerInfo.invite].
     */
    fun addContact(
        id: String,
        name: String? = null,
        verified: Boolean = false,
        onion: String? = null,
        invite: String? = null,
    ) {
        if (id == this.id) return
        val address = onion?.takeIf(Onion::isValid)
        val asked = invite?.takeIf(Onion::isValid)
        // Adding someone by hand says it all: no longer blocked, no longer waiting for an answer.
        _blocked.update { it - id }
        var fresh = false
        _peers.update { peers ->
            val known = peers[id]
            fresh = known?.isContact != true
            peers + (id to (known?.copy(
                isContact = true,
                isRequest = false,
                isVerified = known.isVerified || verified,
                onion = address ?: known.onion,
                invite = asked ?: known.invite,
            ) ?: PeerInfo(id, name ?: id.take(8), isContact = true, isVerified = verified, onion = address, invite = asked)))
        }
        if (fresh) startTimer(id)
    }

    /** Puts back, from a previous run, a request the user has not answered yet. */
    fun restoreRequest(id: String, name: String? = null, onion: String? = null) {
        if (id == this.id || id in _blocked.value) return
        _peers.update { peers ->
            if (id in peers) return@update peers
            peers + (id to PeerInfo(id, name ?: id.take(8), isRequest = true, onion = onion?.takeIf(Onion::isValid)))
        }
    }

    /** Puts back, from a previous run, who is blocked. */
    fun restoreBlocked(blocked: Map<String, String>) {
        _blocked.value = blocked - id
        _peers.update { peers -> peers - blocked.keys }
    }

    /** Makes a contact of the peer [id], who asked: from now on it is dialed and written to. */
    fun acceptRequest(id: String) {
        var accepted = false
        _peers.update { peers ->
            accepted = false
            val known = peers[id] ?: return@update peers
            if (!known.isRequest) return@update peers
            accepted = true
            peers + (id to known.copy(isContact = true, isRequest = false))
        }
        if (!accepted) return
        note("Accepted the request of ${label(id)}")
        startTimer(id)
        scope.launch {
            val link = linkFor(id)
            if (link == null) {
                connectTo(id)
            } else {
                // What a contact is told when a link opens, and this one was not yet.
                sendAddress(link)
                sendTimer(link)
            }
        }
    }

    /**
     * Shuts the peer [id] out: its link is closed, its conversation erased, and it is refused
     * from now on, whatever the way it comes by. It is not told: to it, this device looks off.
     */
    suspend fun block(id: String) {
        if (id == this.id) return
        val name = _peers.value[id]?.shownName ?: id.take(8)
        note("Blocked $name (${id.take(6)})")
        // Under the lock, so that a link being set up at this very moment is refused or closed.
        lock.withLock {
            _blocked.update { it + (id to name) }
            links.remove(id)
        }?.close()
        _messages.update { it - id }
        _deletions.update { it - id }
        _peers.update { it - id }
    }

    /** Lets the peer [id] reach this device again. It comes back as a stranger, not a contact. */
    fun unblock(id: String) {
        _blocked.update { it - id }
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
        _messages.value[peerId].orEmpty().any { it.outgoing && it.status == ChatMessage.Status.FAILED } ||
            !_deletions.value[peerId].isNullOrEmpty()

    /** Calls the peer [id] by a name of the user's choosing; null or blank goes back to its own. */
    fun setNickname(id: String, nickname: String?) {
        val clean = nickname?.trim()?.take(MAX_NICKNAME_LENGTH)?.ifEmpty { null }
        _peers.update { peers ->
            val known = peers[id] ?: return@update peers
            peers + (id to known.copy(nickname = clean))
        }
    }

    /** Records whether the user vouches for the peer [id], see [PeerInfo.isVerified]. */
    fun setVerified(id: String, verified: Boolean) {
        _peers.update { peers ->
            val known = peers[id] ?: return@update peers
            peers + (id to known.copy(isContact = true, isRequest = false, isVerified = verified))
        }
    }

    /**
     * Forgets the peer [id]: its link, its conversation and the user's trust in it. It stays
     * listed as a stranger for as long as discovery sees it.
     */
    suspend fun removeContact(id: String) {
        lock.withLock { links.remove(id) }?.close()
        _messages.update { it - id }
        _deletions.update { it - id }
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
            // Someone who asked and got no answer yet is not called back.
            if (peer.isRequest) return false
            // The address it keeps for its contacts first; the one of its link if that one is
            // not known yet, or was changed while this device was away.
            val onions = listOfNotNull(peer.onion, peer.invite).distinct()
            val routes = peer.routes.values.sortedBy { it.transport } +
                onions.mapNotNull { routeByOnion?.invoke(it) } + listOfNotNull(routeAnywhere?.invoke(peerId))
            if (routes.isEmpty()) {
                val tor = when {
                    onions.isEmpty() -> "its Tor address is not known yet"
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
     * message that could not leave is sent again when a link to the peer opens. Returns once
     * the attempt is over.
     */
    suspend fun sendText(peerId: String, text: String) {
        if (file(peerId, text)) flush(peerId, connect = true)
    }

    /**
     * The same without waiting: the message is in the conversation when this returns, and
     * leaves behind the scenes. Messages posted one after the other from the same thread show,
     * leave and arrive in that order, however close together.
     */
    fun post(peerId: String, text: String) {
        if (file(peerId, text)) scope.launch { flush(peerId, connect = true) }
    }

    /** Puts a new outgoing message at the end of the conversation; false if it may not go. */
    private fun file(peerId: String, text: String): Boolean {
        if (peerId in _blocked.value) return false
        // Writing back to someone who asked is saying yes.
        acceptRequest(peerId)
        append(ChatMessage(
            id = UUID.randomUUID().toString(),
            peerId = peerId,
            text = text,
            timestamp = now(),
            outgoing = true,
            status = ChatMessage.Status.SENDING,
            timer = _peers.value[peerId]?.timer,
        ))
        return true
    }

    /**
     * Deletes a message of the conversation with [peerId], here at once and on the peer's
     * device as soon as it can be told: there is no deleting for oneself only. [outgoing] says
     * which of the two wrote it, since each side numbers its own messages.
     *
     * The peer's app does the deleting: nothing here can force a device that kept a copy, or
     * runs something else, to forget what it already received.
     */
    fun deleteMessage(peerId: String, msgId: String, outgoing: Boolean) {
        if (remove(peerId, msgId, outgoing)) owe(peerId, listOf(Deletion(msgId, outgoing)))
    }

    /** Has [peerId] told, as soon as it can be, that [deletions] were made here. */
    private fun owe(peerId: String, deletions: List<Deletion>) {
        // Someone who only asked to be a contact is told nothing, this included.
        if (_peers.value[peerId]?.isContact != true) return
        _deletions.update { all ->
            val pending = all[peerId].orEmpty()
            val added = deletions.filterNot { it in pending }
            if (added.isEmpty()) all else all + (peerId to (pending + added).takeLast(MAX_PENDING_DELETIONS))
        }
        scope.launch { flush(peerId, connect = true) }
    }

    /** Takes a message out of a conversation; false if it was not there. */
    private fun remove(peerId: String, msgId: String, outgoing: Boolean): Boolean {
        var removed = false
        _messages.update { all ->
            removed = false
            val conversation = all[peerId] ?: return@update all
            val rest = conversation.filterNot { it.id == msgId && it.outgoing == outgoing }
            if (rest.size == conversation.size) return@update all
            removed = true
            all + (peerId to rest)
        }
        return removed
    }

    /** One at a time per peer: whoever sends holds this, so nothing overtakes anything. */
    private val outboxes = ConcurrentHashMap<String, Mutex>()

    /**
     * Sends everything that waits for [peerId], in the order of the conversation: what was just
     * written and what could not leave before. With [connect], dials first if no link is up.
     * What cannot leave is marked as failed, and gets its next chance when a link opens.
     * Deletions the peer has not confirmed follow, so that one never overtakes its message.
     */
    private suspend fun flush(peerId: String, connect: Boolean) {
        outboxes.computeIfAbsent(peerId) { Mutex() }.withLock {
            val waiting = { message: ChatMessage ->
                message.outgoing &&
                    (message.status == ChatMessage.Status.SENDING || message.status == ChatMessage.Status.FAILED)
            }
            val texts = _messages.value[peerId].orEmpty().any(waiting)
            if (!texts && _deletions.value[peerId].isNullOrEmpty()) return
            val link = linkFor(peerId) ?: run {
                if (connect) connectTo(peerId)
                linkFor(peerId)
            }
            // Read after the wait for a link: what was written meanwhile leaves with the rest.
            var broken = link == null
            for (message in _messages.value[peerId].orEmpty().filter(waiting)) {
                if (broken || link == null) {
                    advance(peerId, message.id, ChatMessage.Status.FAILED)
                    continue
                }
                if (message.status == ChatMessage.Status.FAILED && !retry(peerId, message.id)) continue
                // Deleted while it waited: it does not leave.
                if (_messages.value[peerId].orEmpty().none { it.outgoing && it.id == message.id }) continue
                val sent = try {
                    link.send(Frame.Text(message.id, message.text, message.timestamp, message.timer))
                    true
                } catch (_: IOException) {
                    false
                }
                note(if (sent) "Message handed to the link to ${label(peerId)}" else "Message to ${label(peerId)} could not leave")
                advance(peerId, message.id, if (sent) ChatMessage.Status.SENT else ChatMessage.Status.FAILED)
                if (!sent) broken = true
            }
            if (link == null) {
                if (texts) note("Message to ${label(peerId)} could not leave")
                return
            }
            if (broken) return
            for (deletion in _deletions.value[peerId].orEmpty()) {
                try {
                    link.send(Frame.Delete(deletion.msgId, deletion.outgoing))
                } catch (_: IOException) {
                    return
                }
            }
        }
    }

    /** Sends again, over a link that just opened, what could not be sent before. */
    private suspend fun resendFailed(link: PeerLink) = flush(link.remote.id, connect = false)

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
        // Whether this link is what made a contact of the peer: someone dialed without being added first.
        var fresh = false
        val kept = lock.withLock {
            if (peerId in _blocked.value) {
                note("Refused ${link.remote.name} (${peerId.take(6)}): blocked")
                return@withLock false
            }
            val before = _peers.value[peerId]
            val stranger = before?.isContact != true && before?.isRequest != true && !link.initiatedByUs
            if (stranger && !acceptsRequests) {
                note("Refused ${link.remote.name} (${peerId.take(6)}): not taking new contacts")
                return@withLock false
            }
            if (stranger && _peers.value.values.count { it.isRequest } >= MAX_REQUESTS) {
                note("Refused ${link.remote.name} (${peerId.take(6)}): too many requests waiting")
                return@withLock false
            }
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
                // A contact is someone this device reached out to, or said yes to. Anyone can
                // dial in and prove an identity: that alone only makes a request.
                val contact = known?.isContact == true || (link.initiatedByUs && known?.isRequest != true)
                fresh = contact && known?.isContact != true
                peers + (peerId to (known ?: PeerInfo(peerId, link.remote.name)).copy(
                    name = link.remote.name,
                    state = LinkState.CONNECTED,
                    routes = routes,
                    linkedVia = link.transport,
                    isContact = contact,
                    isRequest = !contact,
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
        if (_peers.value[peerId]?.isRequest == true) {
            // Told nothing until the user answers, not even where this device can be dialed.
            note("${label(peerId)} asks to be a contact")
            return
        }
        if (fresh) startTimer(peerId)
        scope.launch {
            sendAddress(link)
            sendTimer(link)
            resendFailed(link)
        }
    }

    private suspend fun readLoop(link: PeerLink) {
        val peerId = link.remote.id
        try {
            while (true) {
                when (val frame = link.read()) {
                    is Frame.Text -> {
                        // What is not kept is not confirmed: its sender will offer it again.
                        if (receive(peerId, frame)) link.send(Frame.Ack(frame.msgId))
                    }

                    is Frame.Ack -> {
                        note("${label(peerId)} confirmed a message")
                        advance(peerId, frame.msgId, ChatMessage.Status.DELIVERED)
                    }
                    is Frame.Delete -> {
                        // What they wrote is what we received, and the other way round.
                        if (remove(peerId, frame.msgId, outgoing = !frame.mine)) note("${label(peerId)} deleted a message")
                        link.send(Frame.Deleted(frame.msgId, frame.mine))
                    }

                    is Frame.Deleted -> _deletions.update { all ->
                        val pending = all[peerId] ?: return@update all
                        val rest = pending - Deletion(frame.msgId, frame.mine)
                        if (rest.isEmpty()) all - peerId else all + (peerId to rest)
                    }

                    is Frame.Address -> setOnion(peerId, frame.onion, frame.invite)
                    is Frame.Timer -> adoptTimer(peerId, frame)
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

    /**
     * Files a message that arrived, and returns whether it is kept. A stranger whose request
     * waits for an answer only gets to leave a few short ones: anyone can make up identities and
     * dial in, and none of them may fill this device up.
     */
    private fun receive(peerId: String, frame: Frame.Text): Boolean {
        var kept = true
        _messages.update { all ->
            kept = true
            val conversation = all[peerId].orEmpty()
            // The same message can arrive twice if the sender never saw our ack.
            if (conversation.any { !it.outgoing && it.id == frame.msgId }) return@update all
            val peer = _peers.value[peerId]
            val refused = peerId in _blocked.value || peer == null || (peer.isRequest &&
                (conversation.size >= MAX_REQUEST_MESSAGES || frame.text.length > MAX_REQUEST_TEXT))
            if (refused) {
                kept = false
                return@update all
            }
            // When it was written is the sender's word, and a message may have waited long
            // before it could leave. It is believed within what can be true: not later than
            // now, and not earlier than what the same person sent before.
            val latest = now()
            val earliest = conversation.lastOrNull { !it.outgoing }?.timestamp ?: Long.MIN_VALUE
            all + (peerId to conversation + ChatMessage(
                id = frame.msgId,
                peerId = peerId,
                text = frame.text,
                timestamp = frame.timestamp.coerceIn(minOf(earliest, latest), latest),
                outgoing = false,
                status = ChatMessage.Status.RECEIVED,
                // A frame only ever arrives over a link, and every link is encrypted.
                encrypted = true,
                timer = frame.timer,
                // Counted from its arrival, by this device's clock alone; or from when it is seen.
                expiresAt = frame.timer?.sentMs?.let { latest + it },
                seen = false,
            ))
        }
        return kept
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
                if (!canAdvance) return@map message
                // Its time runs from when it left, and anew if it has to leave again. The time
                // counted from being seen is not kept here: the peer says when it went.
                val left = message.timer?.sentMs
                val expiresAt = when {
                    left == null -> message.expiresAt
                    status == ChatMessage.Status.SENT -> now() + left
                    status == ChatMessage.Status.DELIVERED -> message.expiresAt ?: (now() + left)
                    else -> message.expiresAt
                }
                // Sent or confirmed: it went over a link, hence encrypted. A message from
                // before encryption stays marked as such, even if it is sent again.
                message.copy(status = status, encrypted = message.encrypted?.let { true }, expiresAt = expiresAt)
            })
        }
    }

    private fun setOnion(peerId: String, onion: String?, invite: String?) {
        if (onion != null && !Onion.isValid(onion)) return
        if (invite != null && !Onion.isValid(invite)) return
        _peers.update { peers ->
            val known = peers[peerId] ?: return@update peers
            peers + (peerId to known.copy(onion = onion, invite = invite))
        }
    }

    private fun setState(peerId: String, state: LinkState) {
        _peers.update { peers ->
            val known = peers[peerId] ?: return@update peers
            peers + (peerId to known.copy(state = state))
        }
    }

    init {
        // Last, once everything above exists. What is due goes when it is due: looked at
        // whenever something changes, then again when time alone brings the next one.
        scope.launch {
            combine(_messages, _retention, lookAgain) { _, _, _ -> }.collectLatest {
                while (true) {
                    expire()
                    val next = nextDeadline() ?: break
                    delay((next - now()).coerceIn(SWEEP_MIN_MS, SWEEP_MAX_MS))
                }
            }
        }
    }

    companion object {
        /** The TCP port tried first, so that a manual connection has a predictable target. */
        const val DEFAULT_PORT = 47800
        private const val HANDSHAKE_TIMEOUT_MS = 20_000L
        private const val RACE_WINDOW_MS = 5_000L
        private const val AUTO_DIAL_INTERVAL_MS = 10_000L
        private const val LINK_CHECK_MS = 4_000L

        /**
         * How many strangers can wait for an answer at once; the next ones are turned away.
         * Kept low: each open link holds a thread that reads from it, and those are not endless.
         */
        const val MAX_REQUESTS = 20

        /** How many messages a stranger can leave before being answered, and how long each. */
        const val MAX_REQUEST_MESSAGES = 20
        const val MAX_REQUEST_TEXT = 2_000
        const val MAX_NICKNAME_LENGTH = 40

        /** How many deletions can wait for a peer that stays out of reach; the oldest go first. */
        const val MAX_PENDING_DELETIONS = 500

        /** A peer's word on when a timer was chosen is taken up to here: room is left to choose after it. */
        private const val MAX_TIMER_SET_AT = Long.MAX_VALUE / 2

        private val KEEP_ALL = Retention()

        /** Between two looks at what is due: not in a loop, and not so far apart that a clock set forward goes unnoticed. */
        private const val SWEEP_MIN_MS = 200L
        private const val SWEEP_MAX_MS = 60_000L
    }
}
