package io.github.usernamealreadytakensht.messagesapp.p2p

import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONArray
import kotlinx.coroutines.flow.first
import kotlin.random.Random
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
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
import java.security.MessageDigest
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
 * - Tor, which dials an address without seeing anyone first, sets [routeByOnion].
 *
 * The node itself only listens for plain TCP ([start]), which the local network uses.
 */
class P2pNode(
    private val signer: Signer,
    name: String,
    private val scope: CoroutineScope,
    /** For how long, where [now] is for when: nobody sets it. */
    private val tick: () -> Long = ::steadyMs,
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
     * An address every contact may be told, for those that have none of their own yet, see
     * [setOwnAddress]; null if there is none. Told to contacts only, over a link: it is in no
     * link or QR code.
     */
    val onion: StateFlow<String?> = _onion.asStateFlow()

    /** The address each contact was given to reach this device, by its id. */
    private val ownAddresses = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * Called each time a contact was told, over a link, where it reaches this device: who, and
     * the address it was given.
     */
    @Volatile
    var onAddressTold: ((peerId: String, onion: String) -> Unit)? = null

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

    private val calls = CallDesk(scope, now, object : CallDesk.Lines {
        override suspend fun dial(peerId: String, id: String): PeerLink? = dialLine(peerId, id)
        override fun listen(line: PeerLink) = listenTo(line)
    }, tick, ::noteCall)

    /** Told what the contact's microphone took, as it arrives, while a call is open. */
    var onCallSound: ((List<ByteArray>) -> Unit)?
        get() = calls.onSound
        set(value) {
            calls.onSound = value
        }

    /** Says [packets], what this device's microphone took, in the call that is open; lost if there is none. */
    fun sayInCall(packets: List<ByteArray>) = calls.say(packets)

    /**
     * Leaves a line in the conversation for a call that is over: each device writes its own,
     * and it goes in time like the rest. Nothing for a call that could not even be asked for.
     */
    private fun noteCall(call: Call) {
        val end = call.end ?: return
        // Removed or blocked meanwhile: nothing is written where its conversation was.
        if (_peers.value[call.peerId]?.isContact != true) return
        note("Call with ${label(call.peerId)} over: $end")
        if (end == Call.End.UNREACHABLE) return
        val time = now()
        val lasted = call.startedAt?.let { (time - it).coerceAtLeast(0) }
        val timer = _peers.value[call.peerId]?.timer
        val left = if (call.outgoing) listOfNotNull(timer?.sentMs, timer?.seenMs).minOrNull() else timer?.sentMs
        append(ChatMessage(
            id = UUID.randomUUID().toString(),
            peerId = call.peerId,
            text = "",
            timestamp = time,
            outgoing = call.outgoing,
            status = if (call.outgoing) ChatMessage.Status.DELIVERED else ChatMessage.Status.RECEIVED,
            encrypted = null,
            timer = timer,
            expiresAt = left?.let { time + it },
            // One that was not taken is something to come and see.
            seen = call.outgoing || lasted != null || end == Call.End.DECLINED,
            call = CallNote(end, lasted),
        ))
    }

    private val sessions = SessionDesk(scope, tick)

    /** The live session this device is in, is asked into, or has just seen the end of; null for none. */
    val session: StateFlow<LiveSession?> get() = sessions.session

    /**
     * Asks the contact [peerId] into a live session where what is said goes after [ttlMs];
     * false if it is no contact, a session is on already, or [ttlMs] is none of
     * [LiveSession.TTLS]. Only over a link that is up: nothing of it waits for later.
     */
    fun openSession(peerId: String, ttlMs: Long): Boolean {
        if (_peers.value[peerId]?.isContact != true) return false
        val id = sessions.reserve(peerId, ttlMs) ?: return false
        scope.launch {
            val link = linkFor(peerId)
            if (link == null || link.isClosed) sessions.over(id, LiveSession.End.UNREACHABLE) else sessions.ask(id, link)
        }
        return true
    }

    /** Says yes to the live session that is asked for here. */
    fun joinSession(id: String? = null) = sessions.join(id)

    /** Says [text] in the live session that is open: in memory alone, here and there. */
    fun sayInSession(text: String): Boolean = sessions.say(text)

    /** Leaves the live session, says no to the one asked for, or takes off the screen how the last ended. */
    fun closeSession() = sessions.close()

    /** The call this device is in, rings for, or has just seen the end of; null for none. */
    val call: StateFlow<Call?> get() = calls.call

    /**
     * Asks the contact [peerId] to talk; false if it is no contact or a call is on already.
     * Only over a link that is up: nothing rings later for a call made now.
     */
    fun call(peerId: String): Boolean {
        if (_peers.value[peerId]?.isContact != true) return false
        val id = calls.reserve(peerId) ?: return false
        scope.launch {
            val link = linkFor(peerId)
            if (link == null || link.isClosed) calls.over(id, Call.End.UNREACHABLE) else calls.ring(id, link, wayApart(link) != null)
        }
        return true
    }

    /** The way to the peer of [link] for a call alone: over Tor, on circuits nothing else is on. Null elsewhere. */
    private fun wayApart(link: PeerLink): Route? {
        if (link.transport != Transport.TOR) return null
        return _peers.value[link.remote.id]?.onion?.let { routeByOnion?.invoke(it) }?.apart()
    }

    /** Opens a link to [peerId] for the call [callId] alone; null if it could not be. */
    private suspend fun dialLine(peerId: String, callId: String): PeerLink? {
        val route = linkFor(peerId)?.let(::wayApart) ?: return null
        var duplex: Duplex? = null
        return try {
            val stream = route.dial().also { duplex = it }
            val line = handshake(stream, route.transport, initiatedByUs = true, expected = peerId, line = callId)
            if (line.remote.id != peerId) throw IOException("Answered under another key")
            note("Call with ${label(peerId)} on Tor circuits of its own")
            line
        } catch (e: IOException) {
            duplex?.close()
            note("No Tor circuits of its own for the call with ${label(peerId)}: ${e.message ?: e.javaClass.simpleName}")
            null
        }
    }

    /** Hears what comes over [line], a link opened for a call: that call, and nothing else. */
    private fun listenTo(line: PeerLink) {
        scope.launch { pingLoop(line) }
        scope.launch(reading) {
            try {
                while (true) {
                    when (val frame = line.read()) {
                        is Frame.CallAccept, is Frame.CallOpen, is Frame.CallEnd, is Frame.CallSound -> calls.heard(line, frame)
                        Frame.Ping -> line.send(Frame.Pong)
                        else -> Unit
                    }
                }
            } catch (_: IOException) {
                // Closed at the end of the call, or lost, and the call with it.
            } finally {
                line.close()
                calls.linkEnded(line)
            }
        }
    }

    /** Says yes to the call that is asked for here. */
    fun answerCall(id: String? = null) = calls.answer(id)

    /** Ends the call there is, or says no to the one that is asked for. */
    fun endCall() = calls.hangUp()

    /** Takes off the screen how the last call ended. */
    fun dismissCall() = calls.dismiss()

    private val _liveFrom = MutableStateFlow<Map<String, String>>(emptyMap())

    /**
     * What each contact is writing right now and shows without sending it, by id. On screen
     * only: it is in no conversation, is written nowhere, and goes with the link.
     */
    val liveFrom: StateFlow<Map<String, String>> = _liveFrom.asStateFlow()

    private val _liveShownTo = MutableStateFlow<Set<String>>(emptySet())

    /** The contacts whose device said that what is written to them live is on its screen. */
    val liveShownTo: StateFlow<Set<String>> = _liveShownTo.asStateFlow()

    /** What the user is writing live to each contact, by id: what is wanted on their screen. */
    private val liveWanted = MutableStateFlow<Map<String, String>>(emptyMap())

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

    private val _gone = MutableStateFlow<Map<String, List<String>>>(emptyMap())

    /**
     * What was received and is no longer here, by conversation: the latest of what disappeared
     * or was deleted. A sender that never saw one of them confirmed offers it again, and is
     * told that it arrived: it does not come back as if it were new.
     */
    val gone: StateFlow<Map<String, List<String>>> = _gone.asStateFlow()

    /** Puts back, from a previous run, what is no longer here. */
    fun restoreGone(gone: Map<String, List<String>>) {
        _gone.value = gone.filterValues { it.isNotEmpty() }
    }

    /** Notes which of the messages received are no longer in [now], that were in [before]. */
    private fun noteGone(before: Map<String, List<ChatMessage>>, now: Map<String, List<ChatMessage>>) {
        val left = HashMap<String, List<String>>()
        for ((conversation, messages) in before) {
            val there = now[conversation]
            if (messages === there) continue
            val still = there.orEmpty().mapNotNullTo(HashSet()) { message -> message.id.takeIf { !message.outgoing } }
            val ids = messages.filter { !it.outgoing && it.id !in still }.map { it.id }
            if (ids.isNotEmpty()) left[conversation] = ids
        }
        if (left.isEmpty()) return
        _gone.update { all ->
            val next = HashMap(all)
            for ((conversation, ids) in left) next[conversation] = (all[conversation].orEmpty() + ids).distinct().takeLast(MAX_GONE)
            // Someone who is no longer known, or a group that is no longer there, has nothing to offer again.
            next.filterKeys { it in _peers.value || it in _groups.value }
        }
    }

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
                val unconfirmed = message.outgoing && !Groups.isId(message.peerId) &&
                    (message.status == ChatMessage.Status.SENDING || message.status == ChatMessage.Status.SENT)
                val restored = if (unconfirmed) message.copy(status = ChatMessage.Status.FAILED) else message
                // One that was open when the app stopped was looked at: there is no second look.
                if (restored.isOver) restored.spent() else restored
            }
        }
        // What ran out of time while the app was closed is gone before anyone looks.
        expire()
    }

    /** Where attachments are kept on this device. Without it, none is sent and none is taken. */
    var attachments: AttachmentStore? = null

    private val _transfers = MutableStateFlow<Map<String, Transfer>>(emptyMap())

    /**
     * The attachments on their way at this moment, in either direction, by [Transfer.key]. One
     * that was cut short is no longer here: it goes on from where it stopped when a link opens.
     */
    val transfers: StateFlow<Map<String, Transfer>> = _transfers.asStateFlow()

    /** An attachment that is arriving: what was announced, where it is put, how much is there. */
    private class Reception(
        val frame: Frame.Media,
        val incoming: AttachmentStore.Incoming,
        val startedAt: Long,
        val group: Frame.GroupMedia? = null,
    ) {
        val digest: MessageDigest = MessageDigest.getInstance("SHA-256")
        var have = 0L

        /** The conversation it shows in while it arrives from [peerId]: theirs, or the group it is for. */
        fun talk(peerId: String) = group?.group ?: peerId
    }

    /** What is arriving, by peer and message. Guards itself, and what it holds. */
    private val receptions = HashMap<Pair<String, String>, Reception>()

    /** What is leaving, by peer and message; and one at a time per peer, so that each gets through. */
    private val uploads = ConcurrentHashMap<Pair<String, String>, Job>()
    private val uploadTurns = ConcurrentHashMap<String, Mutex>()

    /**
     * The link each message that waits to be confirmed left over, by peer and message: when a
     * link ends, only what left over it is in doubt.
     */
    private val sentOver = ConcurrentHashMap<String, PeerLink>()

    private fun progress(peerId: String, msgId: String, outgoing: Boolean, kind: Attachment.Kind, done: Long, size: Long) {
        _transfers.update { it + (Transfer.key(peerId, msgId, outgoing) to Transfer(peerId, msgId, outgoing, kind, done, size)) }
    }

    /**
     * Gives up what is arriving from [peerId]: all of it, or only what comes with [msgId], or
     * only what is for the group [group].
     */
    private fun dropReceptions(peerId: String?, msgId: String? = null, group: String? = null) {
        val dropped = synchronized(receptions) {
            val keys = receptions.filter { (key, reception) ->
                (peerId == null || key.first == peerId) && (msgId == null || key.second == msgId) &&
                    (group == null || reception.group?.group == group)
            }.keys.toList()
            keys.associateWith { receptions.remove(it)!! }
        }
        if (dropped.isEmpty()) return
        dropped.values.forEach { it.incoming.discard() }
        _transfers.update { all -> all - dropped.map { (key, reception) -> Transfer.key(reception.talk(key.first), key.second, false) }.toSet() }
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
        _groups.update { all ->
            val group = all[peerId]?.takeIf { it.retention != retention } ?: return@update all
            all + (peerId to group.copy(retention = retention))
        }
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
        noteTimer(peerId, timer, outgoing = true)
        scope.launch { linkFor(peerId)?.let { sendTimer(it) } }
    }

    /**
     * Writes in the conversation with [peerId] that how long messages stay was changed to
     * [timer], here or by them. The line is this device's own, and goes as a message written
     * then would: on a time from being seen, one written here counts as seen at once.
     */
    private fun noteTimer(peerId: String, timer: MessageTimer?, outgoing: Boolean, author: String? = null) {
        val time = now()
        val left = if (outgoing) listOfNotNull(timer?.sentMs, timer?.seenMs).minOrNull() else timer?.sentMs
        append(ChatMessage(
            id = UUID.randomUUID().toString(),
            peerId = peerId,
            text = "",
            timestamp = time,
            outgoing = outgoing,
            status = if (outgoing) ChatMessage.Status.DELIVERED else ChatMessage.Status.RECEIVED,
            encrypted = null,
            timer = timer,
            expiresAt = left?.let { time + it },
            seen = outgoing,
            timerNote = true,
            author = author,
        ))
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
        var contact = false
        val setAt = frame.setAt.coerceIn(0, MAX_TIMER_SET_AT)
        _peers.update { peers ->
            adopted = false
            val known = peers[peerId] ?: return@update peers
            if (setAt <= known.timerSetAt) return@update peers
            adopted = known.timer != frame.timer
            contact = known.isContact
            peers + (peerId to known.copy(timer = frame.timer, timerSetAt = setAt))
        }
        if (!adopted) return
        note("${label(peerId)} chose: messages ${describe(frame.timer)}")
        // Someone who only asked leaves a few messages and no more: this is not one of them.
        if (contact) noteTimer(peerId, frame.timer, outgoing = false)
    }

    /** Whether what [peerId] writes stays hidden here until touched; null to do as for the others. */
    fun setVeil(peerId: String, veil: Boolean?) {
        _groups.update { all ->
            val group = all[peerId]?.takeIf { it.veil != veil } ?: return@update all
            all + (peerId to group.copy(veil = veil))
        }
        _peers.update { peers ->
            val known = peers[peerId] ?: return@update peers
            if (known.veil == veil) peers else peers + (peerId to known.copy(veil = veil))
        }
    }

    /**
     * The user saw the conversation with [peerId]: nothing in it is waiting to be seen any more,
     * and the messages that go some time after being seen start counting. With [only], just
     * the messages it picks: the others go on waiting, and their time has not started.
     */
    fun markSeen(peerId: String, only: ((ChatMessage) -> Boolean)? = null) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            if (conversation.none { !it.seen && (only == null || only(it)) }) return@update all
            val time = now()
            all + (peerId to conversation.map { message ->
                if (message.seen || (only != null && !only(message))) return@map message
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
        settleWaiting()
        // Messages that went here once seen, whose writer still holds a copy with no clock on it.
        val owed = HashMap<String, List<Deletion>>()
        _messages.update { all ->
            owed.clear()
            val time = now()
            val peers = _peers.value
            var changed = false
            val next = all.mapValues { (peerId, conversation) ->
                val keep = keepOf(peerId, peers)
                // Most conversations, most of the time: nothing that time could take.
                if (keep == KEEP_ALL && conversation.none { it.expiresAt != null }) return@mapValues conversation
                // In a group, what is written counts from then on, whoever it has yet to reach.
                val group = Groups.isId(peerId)
                val settled = if (group) conversation else conversation.filterNot { it.isOnItsWay }
                // These very messages, not ones that read the same: telling them apart costs nothing.
                val gone = Collections.newSetFromMap(IdentityHashMap<ChatMessage, Boolean>())
                settled.filterTo(gone) { message -> message.expiresAt?.let { it <= time } == true }
                // Not in a group, where each keeps their own time: its writer's ran from the start.
                gone.filter { !group && !it.outgoing && it.timer?.seenMs != null && !it.timerNote }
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
    /** What is kept of one conversation: by its own rule if it has one, a group as well as a peer. */
    private fun keepOf(peerId: String, peers: Map<String, PeerInfo>): Retention =
        (if (Groups.isId(peerId)) _groups.value[peerId]?.retention else peers[peerId]?.retention) ?: _retention.value

    private fun nextDeadline(): Long? {
        val peers = _peers.value
        var next: Long? = null
        for ((peerId, conversation) in _messages.value) {
            val age = keepOf(peerId, peers).maxAgeMs
            for (message in conversation) {
                if (message.isOnItsWay && !Groups.isId(peerId)) continue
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
        calls.drop()
        lock.withLock { links.values.toList() }.forEach { it.close() }
        dropReceptions(null)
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

    /**
     * Gives the contact [peerId] an address of its own to reach this device, which no one else
     * is told, and tells it if a link to it is open. Null takes the address back.
     */
    suspend fun setOwnAddress(peerId: String, onion: String?) {
        if (onion != null && !Onion.isValid(onion)) return
        ownAddresses.update { if (onion == null) it - peerId else it + (peerId to onion) }
        if (onion == null || _peers.value[peerId]?.isContact != true) return
        linkFor(peerId)?.let { sendAddress(it) }
    }

    /** Tells the contact at the other end of [link] where this device is dialed, if anywhere. */
    private suspend fun sendAddress(link: PeerLink) {
        val peerId = link.remote.id
        val onion = ownAddresses.value[peerId] ?: _onion.value ?: return
        try {
            link.send(Frame.Address(onion, _invite.value))
        } catch (_: IOException) {
            return
        }
        onAddressTold?.invoke(peerId, onion)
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
        // A call can be on a link of its own, and does not go with the other.
        calls.forget(id)
        sessions.drop(id)
        dropReceptions(id)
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
        // Those of a group who are owed something, contacts or not.
        val members = HashSet<String>()
        for (group in _groups.value.values) {
            group.members.mapTo(members) { it.id }
            members += group.gone
            members += group.admin
        }
        for (peerId in members - id) {
            if (groupFrames(peerId).isNotEmpty()) scope.launch { flushGroups(peerId, connect = true) }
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
        _messages.value[peerId].orEmpty().any { (it.outgoing && it.status == ChatMessage.Status.FAILED) || owesReaction(it) || owesEdit(it) } ||
            !_deletions.value[peerId].isNullOrEmpty() || groupFrames(peerId).isNotEmpty()

    /**
     * Whether the peer can be told now what was put on [message] here: not while it has not
     * confirmed the message itself, of which it may have nothing yet.
     */
    /**
     * Shows [text] to [peerId] as it is written, without ever sending it as a message: it is
     * kept nowhere, here or there, and an empty one takes it off their screen. Only to a
     * contact, and only over a link that is open: there is nothing to catch up with later.
     */
    fun showLive(peerId: String, text: String) {
        val shown = text.take(LiveText.MAX_LENGTH)
        liveWanted.update { if (shown.isEmpty()) it - peerId else it + (peerId to shown) }
    }

    private fun owesReaction(message: ChatMessage) =
        message.reactionOwed && (!message.outgoing || message.status == ChatMessage.Status.DELIVERED)

    /** Whether the peer can be told now that [message] was changed: once it has the message itself. */
    private fun owesEdit(message: ChatMessage) =
        message.outgoing && message.unedited != null && message.status == ChatMessage.Status.DELIVERED

    /**
     * Changes what the message [msgId], written here to [peerId], says to [text], here at once
     * and on the peer's device as soon as it can be told; false if it can no longer be changed,
     * see [ChatMessage.canEditAt]. If the peer hears of it too late and refuses, the message
     * says again what it said: the two never read differently for long.
     */
    fun edit(peerId: String, msgId: String, text: String): Boolean {
        if (Groups.isId(peerId)) return editGroup(peerId, msgId, text)
        if (text.isBlank() || text.length > MAX_TEXT || _peers.value[peerId]?.isContact != true) return false
        var changed = false
        _messages.update { all ->
            changed = false
            val conversation = all[peerId] ?: return@update all
            val time = now()
            val next = conversation.map { message ->
                if (message.id != msgId || !message.canEditAt(time) || message.text == text) return@map message
                changed = true
                message.copy(text = text, unedited = message.unedited ?: message.text)
            }
            if (changed) all + (peerId to next) else all
        }
        if (changed) scope.launch { flush(peerId, connect = true) }
        return changed
    }

    /**
     * [peerId] changed what its message [msgId] says to [text]. False only if it is refused:
     * the message is there and it is too late, or it is not one that can be changed. A message
     * that is no longer here is nothing to refuse.
     */
    private fun edited(peerId: String, msgId: String, text: String): Boolean {
        val peer = _peers.value[peerId] ?: return false
        if (text.isBlank() || (!peer.isContact && text.length > MAX_REQUEST_TEXT)) return false
        var refused = false
        _messages.update { all ->
            refused = false
            val conversation = all[peerId] ?: return@update all
            val time = now()
            var changed = false
            val next = conversation.map { message ->
                if (message.outgoing || message.id != msgId) return@map message
                val fit = !message.isLine && message.attachment == null && message.once == null
                // Said again, or what it arrived saying: there is nothing left to take or to refuse.
                val same = message.text == text
                if (!fit || (!same && time - message.timestamp > ChatMessage.EDIT_WINDOW_MS + ChatMessage.EDIT_LATE_MS)) {
                    refused = true
                    return@map message
                }
                if (same && message.edited) return@map message
                changed = true
                message.copy(text = text, edited = true)
            }
            if (changed) all + (peerId to next) else all
        }
        return !refused
    }

    /** [peerId] answered the change of the message [msgId] to [text]: taken, or not. */
    private fun editTold(peerId: String, msgId: String, text: String, done: Boolean) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            // Changed again since: this answer is to what it no longer says.
            val told = { message: ChatMessage -> message.outgoing && message.id == msgId && message.unedited != null && message.text == text }
            if (conversation.none(told)) return@update all
            all + (peerId to conversation.map { message ->
                when {
                    !told(message) -> message
                    done -> message.copy(edited = true, unedited = null)
                    else -> message.copy(text = message.unedited.orEmpty(), unedited = null)
                }
            })
        }
    }

    /**
     * Puts [emoji] on a message of the conversation with [peerId], in place of the one put
     * there from this device before; null takes it off. The peer is told as soon as it can be.
     * [outgoing] says which of the two wrote the message.
     */
    fun react(peerId: String, msgId: String, outgoing: Boolean, emoji: String?) {
        if (Groups.isId(peerId)) return reactGroup(peerId, msgId, outgoing, emoji)
        // Someone who only asked to be a contact is told nothing, this included.
        if (_peers.value[peerId]?.isContact != true) return
        val clean = Reaction.clean(emoji)
        if (emoji != null && clean == null) return
        var changed = false
        _messages.update { all ->
            changed = false
            val conversation = all[peerId] ?: return@update all
            val next = conversation.map { message ->
                val asked = message.id == msgId && message.outgoing == outgoing && !message.isLine
                if (!asked || message.reaction == clean) return@map message
                changed = true
                message.copy(reaction = clean, reactionOwed = true)
            }
            if (changed) all + (peerId to next) else all
        }
        if (changed) scope.launch { flush(peerId, connect = true) }
    }

    /** [peerId] put [emoji] on a message, or took off what it had put; false if nothing changed. */
    private fun reacted(peerId: String, msgId: String, outgoing: Boolean, emoji: String?): Boolean {
        if (_peers.value[peerId]?.isContact != true) return false
        var changed = false
        _messages.update { all ->
            changed = false
            val conversation = all[peerId] ?: return@update all
            val next = conversation.map { message ->
                val meant = message.id == msgId && message.outgoing == outgoing && !message.isLine
                if (!meant || message.peerReaction == emoji) return@map message
                changed = true
                message.copy(peerReaction = emoji)
            }
            if (changed) all + (peerId to next) else all
        }
        return changed
    }

    /** [peerId] knows that [emoji] is what stands on a message from here: unless it changed since. */
    private fun reactionTold(peerId: String, msgId: String, outgoing: Boolean, emoji: String?) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            val told = { message: ChatMessage ->
                message.id == msgId && message.outgoing == outgoing && message.reactionOwed && message.reaction == emoji
            }
            if (conversation.none(told)) return@update all
            all + (peerId to conversation.map { if (told(it)) it.copy(reactionOwed = false) else it })
        }
    }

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
        calls.forget(id)
        sessions.drop(id)
        dropReceptions(id)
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
    suspend fun connect(route: Route, expected: String? = null, member: Boolean = false): String {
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
        adopt(link, route, member = member)
        return link.remote.id
    }

    /**
     * Takes over a stream opened by another device, and returns the id of the peer it is now
     * linked to; null if no link came of it. Closes the stream if the handshake fails.
     *
     * @param expected the only peer that has any business on this stream, if there is one:
     *   anyone else is turned away.
     * @param invited the stream came by a way that was handed out on purpose: a stranger at
     *   the other end may ask to be a contact even while [acceptsRequests] says no.
     * @param member the stream came by the way given to the members of a group: a stranger at
     *   the other end is let in if it is one of them, for the group and nothing else.
     * @param door the name of that way, if it has one, see [restoreSuccession].
     */
    suspend fun accept(
        duplex: Duplex,
        transport: Transport,
        expected: String? = null,
        invited: Boolean = false,
        member: Boolean = false,
        door: String? = null,
    ): String? {
        // Anyone can dial in, and as often as they like: beyond so many at a time they are not
        // listened to, so that those who say nothing only keep others who dial in waiting.
        if (knocking.incrementAndGet() > MAX_KNOCKING) {
            knocking.decrementAndGet()
            duplex.close()
            return null
        }
        try {
            val link = try {
                handshake(duplex, transport, initiatedByUs = false, expected, door)
            } finally {
                knocking.decrementAndGet()
            }
            if (link.line != null) {
                // Opened for a call, and good for nothing else: it takes the place of no link.
                val peerId = link.remote.id
                val known = _peers.value[peerId]?.isContact == true && peerId !in _blocked.value
                if (known && calls.lineOpened(link)) listenTo(link) else link.close()
                return null
            }
            return if (adopt(link, null, invited, member)) link.remote.id else null
        } catch (e: IOException) {
            note("Incoming $transport connection dropped: ${e.message}")
            duplex.close()
            return null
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
                onions.mapNotNull { routeByOnion?.invoke(it) }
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
    suspend fun sendText(peerId: String, text: String, once: Once? = null, reply: Reply? = null) {
        if (file(peerId, text, once = once, reply = reply)) flush(peerId, connect = true)
    }

    /**
     * The same without waiting: the message is in the conversation when this returns, and
     * leaves behind the scenes. Messages posted one after the other from the same thread show,
     * leave and arrive in that order, however close together.
     */
    fun post(peerId: String, text: String, once: Once? = null, reply: Reply? = null) {
        if (Groups.isId(peerId)) {
            postGroup(peerId, text, reply, once)
            return
        }
        if (file(peerId, text, once = once, reply = reply)) scope.launch { flush(peerId, connect = true) }
    }

    /**
     * Sends [attachment], which [attachments] keeps, to a peer: like [post], with a picture, a
     * film or a voice in place of words. It is announced first, and its bytes leave once the
     * peer asks for them.
     */
    fun postMedia(peerId: String, attachment: Attachment, once: Once? = null, reply: Reply? = null) {
        if (Groups.isId(peerId)) {
            postGroup(peerId, "", reply, once, attachment)
            return
        }
        if (file(peerId, "", attachment, once = once, reply = reply)) scope.launch { flush(peerId, connect = true) }
    }

    /**
     * Opens a message that [peerId] wrote to be looked at once, and returns it as it was, with
     * what it says; null if there is no such message, or it was opened before. From then on it
     * counts as looked at, whatever happens next: [spend] takes what it says away once it is
     * closed, and so does the next start of the app. Its writer is told.
     */
    fun open(peerId: String, msgId: String): ChatMessage? {
        // Someone who only asked is told nothing: what they wrote waits for an answer first.
        val group = Groups.isId(peerId)
        if (if (group) _groups.value[peerId]?.isLive != true else _peers.value[peerId]?.isContact != true) return null
        var found: ChatMessage? = null
        _messages.update { all ->
            found = null
            val conversation = all[peerId] ?: return@update all
            val next = conversation.map { message ->
                val once = message.once
                if (message.outgoing || message.id != msgId || once == null || once.opened) return@map message
                found = message
                message.copy(once = once.copy(opened = true))
            }
            if (found == null) all else all + (peerId to next)
        }
        // In a group nobody is told: its writer kept nothing of it from when it reached everyone.
        if (found != null && !group) owe(peerId, listOf(Deletion(msgId, outgoing = false, opened = true)))
        return found
    }

    /** What the message [msgId], opened with [open], says is no longer on screen: it goes. */
    fun spend(peerId: String, msgId: String) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            if (conversation.none { !it.outgoing && it.id == msgId && it.isOver }) return@update all
            all + (peerId to conversation.map { if (!it.outgoing && it.id == msgId && it.isOver) it.spent() else it })
        }
    }

    /** [peerId] says it opened the message [msgId], written here to be looked at once. */
    private fun markOpened(peerId: String, msgId: String) {
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            if (conversation.none { it.outgoing && it.id == msgId && it.once?.opened == false }) return@update all
            all + (peerId to conversation.map { message ->
                val once = message.once
                if (!message.outgoing || message.id != msgId || once == null || once.opened) return@map message
                // Opened, hence received, even if the word that it arrived got lost.
                message.copy(once = once.copy(opened = true), status = ChatMessage.Status.DELIVERED, encrypted = message.encrypted?.let { true })
                    .spent()
            })
        }
    }

    /** The peer knows of [done]: it is no longer owed to it. */
    private fun settle(peerId: String, done: Deletion): Boolean {
        var settled = false
        _deletions.update { all ->
            settled = false
            val pending = all[peerId] ?: return@update all
            // The peer says what it did, not how: with or without a word left in its place.
            val known = pending.filter { it.copy(quiet = false) == done.copy(quiet = false) }
            if (known.isEmpty()) return@update all
            settled = true
            val rest = pending - known.toSet()
            if (rest.isEmpty()) all - peerId else all + (peerId to rest)
        }
        return settled
    }

    /**
     * This device's screen was captured while the conversation with [peerId] was on it: the
     * contact is told, and it is written in the conversation on both sides. Someone who only
     * asked to be a contact is told nothing, this included.
     */
    fun postCapture(peerId: String, what: Capture) {
        if (Groups.isId(peerId)) return postGroupCapture(peerId, what)
        if (_peers.value[peerId]?.isContact != true) return
        // Said once: a screen that is captured twice in a row is one thing to know.
        val last = _messages.value[peerId].orEmpty().lastOrNull { it.outgoing }
        if (last != null && last.capture == what && now() - last.timestamp < CAPTURE_QUIET_MS) return
        if (file(peerId, "", capture = what)) scope.launch { flush(peerId, connect = true) }
    }

    /** As [postCapture], in a group: each of the others is told, and it is written for all. */
    private fun postGroupCapture(groupId: String, what: Capture) {
        val group = _groups.value[groupId]?.takeIf { it.isLive } ?: return
        val to = others(group)
        // Alone in it: nobody whose words were on the screen.
        if (to.isEmpty()) return
        val last = _messages.value[groupId].orEmpty().lastOrNull { it.outgoing }
        if (last != null && last.capture == what && now() - last.timestamp < CAPTURE_QUIET_MS) return
        val time = now()
        append(ChatMessage(
            id = UUID.randomUUID().toString(),
            peerId = groupId,
            text = "",
            timestamp = time,
            outgoing = true,
            status = ChatMessage.Status.SENDING,
            encrypted = true,
            timer = group.timer,
            expiresAt = listOfNotNull(group.timer?.sentMs, group.timer?.seenMs).minOrNull()?.let { time + it },
            capture = what,
            waiting = to,
        ))
        for (peerId in to) scope.launch { flushGroups(peerId, connect = true) }
    }

    /** Puts a new outgoing message at the end of the conversation; false if it may not go. */
    private fun file(
        peerId: String,
        text: String,
        attachment: Attachment? = null,
        capture: Capture? = null,
        once: Once? = null,
        reply: Reply? = null,
    ): Boolean {
        if (peerId in _blocked.value || text.length > MAX_TEXT) return false
        // Writing back to someone who asked is saying yes.
        acceptRequest(peerId)
        // An answer is to something that is there, and that is a message.
        val answered = reply?.takeIf { asked ->
            _messages.value[peerId].orEmpty().any { it.id == asked.msgId && it.outgoing == asked.outgoing && !it.isLine }
        }
        append(ChatMessage(
            id = UUID.randomUUID().toString(),
            peerId = peerId,
            text = text,
            timestamp = now(),
            outgoing = true,
            status = ChatMessage.Status.SENDING,
            timer = _peers.value[peerId]?.timer,
            attachment = attachment,
            capture = capture,
            once = once?.copy(opened = false),
            reply = answered,
        ))
        return true
    }

    /**
     * Deletes a message of the conversation with [peerId]. One written here goes here at once
     * and on the peer's device as soon as it can be told; one the peer wrote goes from this
     * device alone, and stays theirs. [outgoing] says which of the two wrote it, since each
     * side numbers its own messages.
     *
     * The peer's app does the deleting: nothing here can force a device that kept a copy, or
     * runs something else, to forget what it already received.
     */
    fun deleteMessage(peerId: String, msgId: String, outgoing: Boolean) {
        // Whoever captured a screen does not get to take back that it was said.
        if (outgoing && isCapture(peerId, msgId, outgoing = true)) return
        // What the peer has, or may have: a line says in its place that there was a message.
        val left = { message: ChatMessage ->
            message.outgoing && !message.isLine &&
                (message.status == ChatMessage.Status.SENT || message.status == ChatMessage.Status.DELIVERED)
        }
        if (entomb(peerId, msgId, outgoing, left)) {
            owe(peerId, listOf(Deletion(msgId, outgoing = true)))
            return
        }
        val gone = remove(peerId, msgId, outgoing) ?: return
        // One that never left may still have arrived: it goes without a word.
        if (gone.outgoing && !gone.isLine) owe(peerId, listOf(Deletion(msgId, outgoing = true, quiet = true)))
    }

    /** Leaves a line in the place of a message, see [ChatMessage.entombed]; false if it is not one that [only] lets go. */
    private fun entomb(peerId: String, msgId: String, outgoing: Boolean, only: (ChatMessage) -> Boolean): Boolean {
        var done = false
        _messages.update { all ->
            done = false
            val conversation = all[peerId] ?: return@update all
            val found = conversation.firstOrNull { it.id == msgId && it.outgoing == outgoing && only(it) } ?: return@update all
            done = true
            all + (peerId to conversation.map { if (it === found) it.entombed() else it })
        }
        return done
    }

    /**
     * Deletes all of the conversation with [peerId] from this device, and what was written
     * here from the peer's as well, as soon as it can be told: message by message, as
     * [deleteMessage] does. What says that this side captured a screen stays, as it does there.
     */
    fun clearConversation(peerId: String) {
        var gone = emptyList<ChatMessage>()
        _messages.update { all ->
            val (kept, removed) = all[peerId].orEmpty().partition { it.outgoing && it.capture != null }
            gone = removed
            if (removed.isEmpty()) all else all + (peerId to kept)
        }
        // A conversation that was emptied shows as much by itself: no line for each message.
        val unsaid = gone.filter { it.outgoing && !it.isLine }
        if (unsaid.isNotEmpty()) owe(peerId, unsaid.map { Deletion(it.id, outgoing = true, quiet = true) })
    }

    /** Has [peerId] told, as soon as it can be, that [deletions] were made here. */
    private fun owe(peerId: String, deletions: List<Deletion>) {
        if (Groups.isId(peerId)) {
            oweGroup(peerId, deletions)
            return
        }
        // Someone who only asked to be a contact is told nothing, this included.
        if (_peers.value[peerId]?.isContact != true) return
        _deletions.update { all ->
            val pending = all[peerId].orEmpty()
            val added = deletions.filterNot { it in pending }
            if (added.isEmpty()) all else all + (peerId to (pending + added).takeLast(MAX_PENDING_DELETIONS))
        }
        scope.launch { flush(peerId, connect = true) }
    }

    private fun isCapture(peerId: String, msgId: String, outgoing: Boolean) =
        _messages.value[peerId].orEmpty().any { it.id == msgId && it.outgoing == outgoing && it.capture != null }

    /**
     * Takes a message out of a conversation, and returns it; null if it was not there, or is
     * not one that [only] lets go.
     */
    private fun remove(peerId: String, msgId: String, outgoing: Boolean, only: (ChatMessage) -> Boolean = { true }): ChatMessage? {
        var removed: ChatMessage? = null
        _messages.update { all ->
            removed = null
            val conversation = all[peerId] ?: return@update all
            val found = conversation.firstOrNull { it.id == msgId && it.outgoing == outgoing && only(it) } ?: return@update all
            removed = found
            all + (peerId to conversation.filterNot { it === found })
        }
        return removed
    }

    /** One at a time per peer: whoever sends holds this, so nothing overtakes anything. */
    private val outboxes = ConcurrentHashMap<String, Mutex>()

    /**
     * Sends everything that waits for [peerId], in the order of the conversation: what was just
     * written and what could not leave before. With [connect], dials first if no link is up.
     * What cannot leave is marked as failed, and gets its next chance when a link opens.
     * Deletions the peer has not confirmed follow, so that one never overtakes its message,
     * then what was put on messages here that it does not know of.
     */
    private suspend fun flush(peerId: String, connect: Boolean) {
        outboxes.computeIfAbsent(peerId) { Mutex() }.withLock {
            val waiting = { message: ChatMessage ->
                message.outgoing &&
                    (message.status == ChatMessage.Status.SENDING || message.status == ChatMessage.Status.FAILED)
            }
            val texts = _messages.value[peerId].orEmpty().any(waiting)
            val reactions = _messages.value[peerId].orEmpty().any { owesReaction(it) || owesEdit(it) }
            if (!texts && !reactions && _deletions.value[peerId].orEmpty().none { it.group == null }) return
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
                    val attachment = message.attachment
                    val capture = message.capture
                    link.send(
                        if (capture != null) {
                            Frame.Captured(message.id, message.timestamp, message.timer, capture)
                        } else if (attachment == null) {
                            Frame.Text(message.id, message.text, message.timestamp, message.timer, message.once, message.reply)
                        } else {
                            Frame.Media(
                                message.id, message.timestamp, message.timer, attachment.kind, attachment.size,
                                attachment.hash, attachment.durationMs, attachment.width, attachment.height,
                                message.once, message.reply, attachment.name, attachment.imported,
                            )
                        }
                    )
                    true
                } catch (_: FrameTooLarge) {
                    // No link ever takes it: it must not keep what was written after it from leaving.
                    note("Message to ${label(peerId)} is too long to leave")
                    advance(peerId, message.id, ChatMessage.Status.FAILED)
                    continue
                } catch (_: IOException) {
                    false
                }
                note(if (sent) "Message handed to the link to ${label(peerId)}" else "Message to ${label(peerId)} could not leave")
                advance(peerId, message.id, if (sent) ChatMessage.Status.SENT else ChatMessage.Status.FAILED)
                if (sent) sentOver["$peerId/${message.id}"] = link
                if (!sent) broken = true
            }
            if (link == null) {
                if (texts) note("Message to ${label(peerId)} could not leave")
                return
            }
            if (broken) return
            for (deletion in _deletions.value[peerId].orEmpty().filter { it.group == null }) {
                try {
                    link.send(if (deletion.opened) Frame.Opened(deletion.msgId) else Frame.Delete(deletion.msgId, deletion.outgoing, deletion.quiet))
                } catch (_: IOException) {
                    return
                }
            }
            for (message in _messages.value[peerId].orEmpty().filter(::owesEdit)) {
                try {
                    link.send(Frame.Edit(message.id, message.text))
                } catch (_: FrameTooLarge) {
                    continue
                } catch (_: IOException) {
                    return
                }
            }
            for (message in _messages.value[peerId].orEmpty().filter(::owesReaction)) {
                try {
                    link.send(Frame.React(message.id, message.outgoing, message.reaction))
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

    /**
     * Threads of their own for what waits on the other side: a handshake for what it sends
     * next, a link for what it says next. Whoever dials in and then says nothing takes none
     * from what sends and saves.
     */
    private val handshakes = Dispatchers.IO.limitedParallelism(MAX_HANDSHAKES)
    private val reading = Dispatchers.IO.limitedParallelism(MAX_LINKS)

    /** How many of those who dialed in have yet to prove who they are. */
    private val knocking = AtomicInteger()

    /** Runs the handshake, giving up if the other side stalls. */
    private suspend fun handshake(
        duplex: Duplex,
        transport: Transport,
        initiatedByUs: Boolean,
        expected: String? = null,
        door: String? = null,
        line: String? = null,
    ): PeerLink =
        withContext(handshakes) {
            // Closing the stream is what unblocks a read that would otherwise wait forever.
            val watchdog = scope.launch {
                delay(HANDSHAKE_TIMEOUT_MS)
                duplex.close()
            }
            try {
                PeerLink.open(duplex, transport, signer, noiseStatic, name, initiatedByUs, now(), expected, line) { peerId ->
                    // Whoever comes by a way given out before the move knows the key of before.
                    moved?.takeIf { peerId in _untold.value || (door != null && door in movedDoors) }
                }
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
    private suspend fun adopt(link: PeerLink, dialed: Route?, invited: Boolean = false, member: Boolean = false): Boolean {
        val peerId = link.remote.id
        var replaced: PeerLink? = null
        // Whether this link is what made a contact of the peer: someone dialed without being added first.
        var fresh = false
        val kept = lock.withLock {
            if (peerId in _blocked.value) {
                note("Refused ${link.remote.name} (${peerId.take(6)}): blocked")
                return@withLock false
            }
            if (link.remote.was.any { it in _blocked.value }) {
                note("Refused ${link.remote.name} (${peerId.take(6)}): blocked under the key it had before")
                return@withLock false
            }
            // Someone that moved to another device comes back under another key, and stays who
            // it was here. The first to come is the one: a second finds nobody to follow.
            link.remote.was.lastOrNull { old ->
                old != id && old != peerId &&
                    (_peers.value[old]?.let { it.isContact || it.isRequest } == true || sharesGroup(old))
            }?.let { succeed(it, peerId, link.remote.name) }
            val before = _peers.value[peerId]
            val unknown = before?.isContact != true && before?.isRequest != true
            // Someone met in a group, here for the group: neither a contact nor someone who asks.
            val comember = member && unknown
            if (comember && !sharesGroup(peerId)) {
                note("Refused ${link.remote.name} (${peerId.take(6)}): in no group with this device")
                return@withLock false
            }
            val stranger = unknown && !link.initiatedByUs && !comember
            if (stranger && !acceptsRequests && !invited) {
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
                val contact = known?.isContact == true || (link.initiatedByUs && known?.isRequest != true && !comember)
                fresh = contact && known?.isContact != true
                peers + (peerId to (known ?: PeerInfo(peerId, link.remote.name)).copy(
                    name = link.remote.name,
                    state = LinkState.CONNECTED,
                    routes = routes,
                    linkedVia = link.transport,
                    isContact = contact,
                    isRequest = !contact && !comember,
                ))
            }
            true
        }
        replaced?.close()
        if (!kept) {
            link.close()
            return false
        }
        note("Linked to ${label(peerId)} by ${link.transport}, ${if (link.initiatedByUs) "dialed from here" else "dialed by them"}")
        scope.launch(reading) { readLoop(link) }
        scope.launch { pingLoop(link) }
        scope.launch { coverLoop(link) }
        if (_peers.value[peerId]?.isRequest == true) {
            // Told nothing until the user answers, not even where this device can be dialed.
            note("${label(peerId)} asks to be a contact")
            scope.launch { flushGroups(peerId, connect = false) }
            return true
        }
        if (fresh) startTimer(peerId)
        // Where this device is dialed and how long messages stay are between contacts.
        val contact = _peers.value[peerId]?.isContact == true
        scope.launch {
            if (contact) {
                sendAddress(link)
                sendTimer(link)
                resendFailed(link)
            }
            if (link.remote.was.isNotEmpty() && (contact || sharesGroup(peerId))) {
                try {
                    link.send(Frame.MovedSeen)
                } catch (_: IOException) {
                    // Said again the next time it shows its proof.
                }
            }
            flushGroups(peerId, connect = false)
        }
        return true
    }

    private suspend fun readLoop(link: PeerLink) {
        val peerId = link.remote.id
        try {
            while (true) {
                val frame = link.read()
                val known = _peers.value[peerId]
                // The bytes of an attachment are only taken, or given, for one that was announced.
                val heard = frame.isOfGroups || frame == Frame.Ping || frame == Frame.MovedSeen || frame is Frame.Want || frame is Frame.Chunk
                if (known?.isContact != true && known?.isRequest != true && !heard) {
                    // Someone met in a group is listened to about the group. Writing outside
                    // of it is asking to be a contact, where that is taken.
                    if (frame !is Frame.Text || !asks(peerId)) continue
                }
                when (frame) {
                    is Frame.Group -> if (rostered(peerId, frame)) link.send(Frame.GroupSeen(frame.id, frame.rev))
                    is Frame.GroupSeen -> rosterSeen(peerId, frame.id, frame.rev)
                    is Frame.GroupJoin -> joined(link, frame)
                    is Frame.GroupText -> if (receiveGroup(peerId, frame)) link.send(Frame.GroupAck(frame.group, frame.msgId))
                    is Frame.GroupCaptured -> {
                        val line = Frame.GroupText(frame.group, frame.msgId, "", frame.timestamp, timer = frame.timer)
                        if (receiveGroup(peerId, line, frame.what)) {
                            note("${label(peerId)} captured the screen")
                            link.send(Frame.GroupAck(frame.group, frame.msgId))
                        }
                    }
                    is Frame.GroupAck -> groupDelivered(peerId, frame.group, frame.msgId)
                    is Frame.GroupDelete -> {
                        val theirs = { message: ChatMessage -> message.author == peerId && !message.isLine }
                        if (frame.quiet) remove(frame.group, frame.msgId, outgoing = false, theirs)
                        else entomb(frame.group, frame.msgId, outgoing = false, theirs)
                        // Deleted by its writer while it was still arriving: the rest is not wanted.
                        dropReceptions(peerId, frame.msgId, frame.group)
                        link.send(Frame.GroupDeleted(frame.group, frame.msgId))
                    }
                    is Frame.GroupDeleted -> settle(peerId, Deletion(frame.msgId, outgoing = true, group = frame.group))
                    is Frame.GroupReact -> if (groupReacted(peerId, frame)) {
                        link.send(Frame.GroupReacted(frame.group, frame.msgId, frame.by, frame.emoji))
                    }
                    is Frame.GroupReacted -> groupReactionTold(peerId, frame)
                    is Frame.GroupEdit -> if (groupEdited(peerId, frame)) link.send(Frame.GroupEdited(frame.group, frame.msgId, frame.text))
                    is Frame.GroupEdited -> groupEditTold(peerId, frame)

                    is Frame.Text -> {
                        // What is not kept is not confirmed: its sender will offer it again.
                        if (receive(peerId, frame.msgId, frame.text, frame.timestamp, frame.timer, once = frame.once, reply = frame.reply)) {
                            link.send(Frame.Ack(frame.msgId))
                        }
                    }

                    is Frame.Captured -> {
                        if (receive(peerId, frame.msgId, "", frame.timestamp, frame.timer, capture = frame.what)) {
                            note("${label(peerId)} captured the screen")
                            link.send(Frame.Ack(frame.msgId))
                        }
                    }

                    is Frame.Media -> offer(link, frame)
                    is Frame.GroupMedia -> offer(link, frame.media, frame)
                    is Frame.Want -> startUpload(link, frame)
                    is Frame.Chunk -> take(peerId, frame)?.let { link.send(it) }

                    is Frame.Ack -> {
                        // The answer to a message, or to the word that one of theirs was opened.
                        if (!settle(peerId, Deletion(frame.msgId, outgoing = false, opened = true))) {
                            note("${label(peerId)} confirmed a message")
                            sentOver.remove("$peerId/${frame.msgId}")
                            advance(peerId, frame.msgId, ChatMessage.Status.DELIVERED)
                            // What was put on it while it was on its way can follow now.
                            if (_messages.value[peerId].orEmpty().any { it.outgoing && it.id == frame.msgId && (it.reactionOwed || it.unedited != null) }) {
                                scope.launch { flush(peerId, connect = false) }
                            }
                        }
                    }

                    is Frame.Opened -> {
                        markOpened(peerId, frame.msgId)
                        link.send(Frame.Ack(frame.msgId))
                    }
                    is Frame.Delete -> {
                        val gone = if (frame.mine && !frame.quiet) {
                            // What they wrote is theirs to take back, and a line says that they
                            // did; that they captured the screen stays written here, whatever they ask.
                            entomb(peerId, frame.msgId, outgoing = false) { !it.isLine }
                        } else if (frame.mine) {
                            remove(peerId, frame.msgId, outgoing = false) { it.capture == null } != null
                        } else {
                            // What was written here is not theirs to delete, save what was
                            // written to go once they saw it: that is them saying they did.
                            remove(peerId, frame.msgId, outgoing = true) { it.timer?.seenMs != null } != null
                        }
                        if (gone) note("${label(peerId)} deleted a message")
                        // Deleted by its writer while it was still arriving: the rest is not wanted.
                        if (frame.mine) dropReceptions(peerId, frame.msgId)
                        link.send(Frame.Deleted(frame.msgId, frame.mine))
                    }

                    is Frame.Edit -> link.send(Frame.Edited(frame.msgId, frame.text, edited(peerId, frame.msgId, frame.text)))
                    is Frame.Edited -> editTold(peerId, frame.msgId, frame.text, frame.done)

                    // One back, as a message gets a word that it arrived; and none to that one.
                    is Frame.Pad -> if (frame.answer) {
                        padsSeen.incrementAndGet()
                        link.send(Frame.Pad(answer = false, fill = Random.nextInt(COVER_ANSWER_FILL)))
                    }

                    is Frame.Deleted -> settle(peerId, Deletion(frame.msgId, frame.mine))

                    is Frame.React -> {
                        // What they wrote is what we received, and the other way round.
                        if (reacted(peerId, frame.msgId, outgoing = !frame.mine, frame.emoji)) {
                            note("${label(peerId)} ${if (frame.emoji == null) "took a reaction off" else "reacted to"} a message")
                        }
                        link.send(Frame.Reacted(frame.msgId, frame.mine, frame.emoji))
                    }

                    is Frame.Reacted -> reactionTold(peerId, frame.msgId, frame.mine, frame.emoji)

                    // Only from a contact: nobody else gets to ask.
                    is Frame.CallRing, is Frame.CallLine, is Frame.CallAccept, is Frame.CallOpen, is Frame.CallEnd, is Frame.CallSound ->
                        if (known?.isContact == true) calls.heard(link, frame)

                    is Frame.SessionAsk, is Frame.SessionJoin, is Frame.SessionSay, is Frame.SessionEnd ->
                        if (known?.isContact == true) sessions.heard(link, frame)

                    is Frame.Live -> {
                        // Only from a contact: someone who only asked shows nothing here.
                        if (_peers.value[peerId]?.isContact == true) {
                            val first = frame.text.isNotEmpty() && peerId !in _liveFrom.value
                            _liveFrom.update { if (frame.text.isEmpty()) it - peerId else it + (peerId to frame.text) }
                            if (first) link.send(Frame.LiveShown)
                        }
                    }

                    Frame.LiveShown -> if (peerId in liveWanted.value) _liveShownTo.update { it + peerId }

                    is Frame.Address -> setOnion(peerId, frame.onion, frame.invite)
                    is Frame.Timer -> adoptTimer(peerId, frame)
                    Frame.MovedSeen -> if (known?.isContact == true || sharesGroup(peerId)) _untold.update { it - peerId }
                    Frame.Ping -> link.send(Frame.Pong)
                    else -> Unit
                }
            }
        } catch (e: IOException) {
            note("Link to ${label(peerId)} by ${link.transport} ended: ${e.message ?: e.javaClass.simpleName}")
        } finally {
            link.close()
            sessions.linkEnded(link)
            calls.linkEnded(link)?.let { asked ->
                // Asked for and not answered yet: asked again over the link that took this one's place.
                scope.launch {
                    val next = linkFor(peerId)?.takeIf { it !== link && !it.isClosed }
                    if (next == null) calls.over(asked, Call.End.LOST) else calls.ring(asked, next, wayApart(next) != null)
                }
            }
            withContext(NonCancellable) {
                var replacement: PeerLink? = null
                lock.withLock {
                    replacement = links[peerId]
                    // A replaced link must not take its replacement down with it.
                    if (replacement === link) {
                        replacement = null
                        links.remove(peerId)
                        _peers.update { peers ->
                            val known = peers[peerId] ?: return@update peers
                            val left = known.copy(state = LinkState.DISCONNECTED, linkedVia = null)
                            // Someone met in a group and nowhere else is known by the group alone.
                            val forgettable = !left.isContact && !left.isRequest && left.routes.isEmpty() &&
                                _messages.value[peerId].isNullOrEmpty()
                            if (forgettable) peers - peerId else peers + (peerId to left)
                        }
                        groupHanded.keys.removeIf { it.startsWith("$peerId/") }
                        // What was written live was only ever on a screen: it goes with the link.
                        _liveFrom.update { it - peerId }
                        _liveShownTo.update { it - peerId }
                        liveWanted.update { it - peerId }
                    }
                }
                // What was on its way stopped there, and goes on with the next link; over the
                // link that took this one's place, it is on its way still.
                if (replacement == null) {
                    val arriving = synchronized(receptions) {
                        receptions.filterKeys { it.first == peerId }.map { (key, reception) -> Transfer.key(reception.talk(peerId), key.second, false) }
                    }
                    _transfers.update { all -> (all - arriving.toSet()).filterValues { it.peerId != peerId } }
                }
                // What left over this link without being confirmed may never have arrived.
                unconfirm(peerId, replacement)
                linkFor(peerId)?.let {
                    resendFailed(it)
                    flushGroups(peerId, connect = false)
                }
            }
        }
    }

    /**
     * Marks what was sent to [peerId] but never confirmed as not sent, to be sent again:
     * all of it but what left over [live], the link that is up now if there is one, which
     * answers for it when its own time comes.
     */
    private fun unconfirm(peerId: String, live: PeerLink?) {
        sentOver.entries.removeIf { it.key.startsWith("$peerId/") && it.value !== live }
        fun inDoubt(message: ChatMessage) = message.outgoing && message.status == ChatMessage.Status.SENT &&
            (live == null || sentOver["$peerId/${message.id}"] !== live)
        _messages.update { all ->
            val conversation = all[peerId] ?: return@update all
            if (conversation.none(::inDoubt)) return@update all
            all + (peerId to conversation.map { message ->
                if (inDoubt(message)) {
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

    private val covering = MutableStateFlow(false)
    private val padsSeen = java.util.concurrent.atomic.AtomicLong()

    /** How many times nothing arrived and asked for the same back, see [cover]: for whoever wants to check that it does. */
    val coverSeen: Long get() = padsSeen.get()

    /**
     * Whether nothing is sent to contacts now and then, at times and in sizes that say nothing,
     * so that someone watching the network cannot tell a message from none. It hides when
     * words are exchanged, not that something as large as a film is. It costs battery and data
     * for as long as a link is open.
     */
    var cover: Boolean
        get() = covering.value
        set(value) {
            covering.value = value
        }

    /** How long passes between two sendings of nothing over a link, picked anew each time. */
    @Volatile
    var coverPauseMs: LongRange = 2_000L..20_000L

    private suspend fun coverLoop(link: PeerLink) {
        while (!link.isClosed) {
            covering.first { it }
            delay(coverPauseMs.random())
            // Someone who only asked is told nothing, and nothing is not told them either.
            if (!covering.value || link.isClosed || _peers.value[link.remote.id]?.isContact != true) continue
            try {
                link.send(Frame.Pad(answer = true, fill = Random.nextInt(Wire.MAX_FILL)))
            } catch (_: IOException) {
                return
            }
        }
    }

    /**
     * Files a message that arrived, and returns whether it is kept. A stranger whose request
     * waits for an answer only gets to leave a few short ones: anyone can make up identities and
     * dial in, and none of them may fill this device up.
     */
    private fun receive(
        peerId: String,
        msgId: String,
        text: String,
        timestamp: Long,
        timer: MessageTimer?,
        attachment: Attachment? = null,
        capture: Capture? = null,
        once: Once? = null,
        reply: Reply? = null,
    ): Boolean {
        var kept = true
        _messages.update { all ->
            kept = true
            val conversation = all[peerId].orEmpty()
            // The same message can arrive twice if the sender never saw our ack: once more
            // while it is here, or after it went.
            if (conversation.any { !it.outgoing && it.id == msgId } || msgId in _gone.value[peerId].orEmpty()) return@update all
            val peer = _peers.value[peerId]
            val refused = peerId in _blocked.value || peer == null || (peer.isRequest &&
                (conversation.size >= MAX_REQUEST_MESSAGES || text.length > MAX_REQUEST_TEXT || attachment != null))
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
                id = msgId,
                peerId = peerId,
                text = text,
                timestamp = timestamp.coerceIn(minOf(earliest, latest), latest),
                outgoing = false,
                status = ChatMessage.Status.RECEIVED,
                // A frame only ever arrives over a link, and every link is encrypted.
                encrypted = true,
                timer = timer,
                // Counted from its arrival, by this device's clock alone; or from when it is seen.
                expiresAt = timer?.sentMs?.let { latest + it },
                seen = false,
                attachment = attachment,
                capture = capture,
                once = once?.copy(opened = false),
                // Theirs is what was received from them, and the other way round.
                reply = reply?.let { Reply(it.msgId, outgoing = !it.outgoing) },
            ))
        }
        return kept
    }

    /**
     * A peer announces a message with an attachment. It is told from where the bytes are
     * wanted: from the start, or from where an earlier attempt stopped. Only a contact is
     * listened to, or with [group] someone of that group, and only for what is not larger than
     * anything this app sends.
     */
    private suspend fun offer(link: PeerLink, frame: Frame.Media, group: Frame.GroupMedia? = null) {
        val peerId = link.remote.id
        // Where it is written: with the peer, or in the group it was announced for.
        val talk = group?.group ?: peerId
        // All here already, or here and gone since: the sender never saw that it was confirmed.
        if (_messages.value[talk].orEmpty().any { !it.outgoing && it.id == frame.msgId } || frame.msgId in _gone.value[talk].orEmpty()) {
            link.send(if (group == null) Frame.Ack(frame.msgId) else Frame.GroupAck(talk, frame.msgId))
            return
        }
        val store = attachments ?: return
        if (peerId in _blocked.value) return
        if (group == null) {
            if (_peers.value[peerId]?.isContact != true) return
        } else if (_groups.value[talk]?.takeIf { it.isLive }?.member(peerId) == null) {
            return
        }
        if (frame.size !in 1..Attachment.MAX_BYTES) {
            note("${label(peerId)} offered an attachment of ${frame.size} bytes, which is not taken")
            return
        }
        val key = peerId to frame.msgId
        val given = ArrayList<Pair<Pair<String, String>, Reception>>()
        val have = synchronized(receptions) {
            var reception = receptions[key]
            // Announced again as something else: what came of the first is of no use.
            if (reception != null && (reception.frame.size != frame.size || reception.frame.hash != frame.hash || reception.group?.group != group?.group)) {
                given += key to receptions.remove(key)!!
                reception = null
            }
            if (reception == null) {
                // A few at once from the same peer and no more: the oldest gives way.
                val theirs = receptions.filterKeys { it.first == peerId }
                if (theirs.size >= MAX_RECEPTIONS) {
                    val oldest = theirs.minByOrNull { it.value.startedAt }!!
                    given += oldest.key to receptions.remove(oldest.key)!!
                }
                val incoming = try {
                    store.receive()
                } catch (e: IOException) {
                    note("Cannot keep an attachment from ${label(peerId)}: ${e.message}")
                    null
                }
                reception = incoming?.let { Reception(frame, it, now(), group).also { made -> receptions[key] = made } }
            }
            reception?.have
        }
        given.forEach { it.second.incoming.discard() }
        _transfers.update { all -> all - given.map { Transfer.key(it.second.talk(it.first.first), it.first.second, false) }.toSet() }
        if (have == null) return
        progress(talk, frame.msgId, false, frame.kind, have, frame.size)
        link.send(Frame.Want(frame.msgId, have))
    }

    /**
     * A piece of an attachment arrived. Only the piece that comes next is taken, whole: anything
     * else belongs to another attempt. Returns, when it was the last one and the message is
     * kept, what tells its sender so.
     */
    private fun take(peerId: String, frame: Frame.Chunk): Frame? {
        val key = peerId to frame.msgId
        var failed: Reception? = null
        var talk = peerId
        val whole = synchronized(receptions) {
            val reception = receptions[key] ?: return null
            talk = reception.talk(peerId)
            // For a group this device is no longer in, or they are no longer of: not wanted.
            val group = reception.group?.group
            if (group != null && _groups.value[group]?.takeIf { it.isLive }?.member(peerId) == null) {
                receptions.remove(key)
                failed = reception
                return@synchronized null
            }
            val announced = reception.frame
            val end = frame.offset + frame.data.size
            val expected = frame.offset == reception.have && frame.data.isNotEmpty() && end <= announced.size &&
                (frame.data.size == Attachment.CHUNK_BYTES || end == announced.size)
            if (!expected) return null
            try {
                reception.incoming.append(frame.data)
            } catch (e: IOException) {
                note("Cannot keep an attachment from ${label(peerId)}: ${e.message}")
                receptions.remove(key)
                failed = reception
                return@synchronized null
            }
            reception.digest.update(frame.data)
            reception.have = end
            progress(talk, frame.msgId, false, announced.kind, end, announced.size)
            if (end < announced.size) return null
            receptions.remove(key)
            reception
        }
        _transfers.update { it - Transfer.key(talk, frame.msgId, false) }
        failed?.incoming?.discard()
        if (whole == null) return null
        val announced = whole.frame
        val hash = Keys.encode(whole.digest.digest())
        if (hash != announced.hash) {
            whole.incoming.discard()
            note("An attachment from ${label(peerId)} is not what was announced, and is not kept")
            return null
        }
        try {
            whole.incoming.finish()
        } catch (e: IOException) {
            note("Cannot keep an attachment from ${label(peerId)}: ${e.message}")
            whole.incoming.discard()
            return null
        }
        val attachment = Attachment(
            announced.kind, announced.size, hash, announced.durationMs, announced.width, announced.height,
            whole.incoming.file, whole.incoming.key, announced.name, announced.imported,
        )
        val group = whole.group
        val kept = if (group == null) {
            receive(
                peerId, announced.msgId, "", announced.timestamp, announced.timer, attachment,
                once = announced.once, reply = announced.reply,
            )
        } else {
            val words = Frame.GroupText(
                group.group, announced.msgId, "", announced.timestamp, announced.reply?.msgId, group.replyBy,
                announced.timer, announced.once != null,
            )
            receiveGroup(peerId, words, attachment = attachment)
        }
        if (kept) note("${label(peerId)} sent an attachment") else whole.incoming.discard()
        return if (!kept) null else if (group == null) Frame.Ack(frame.msgId) else Frame.GroupAck(group.group, frame.msgId)
    }

    /**
     * The peer says from where it wants the attachment of a message that was announced to it:
     * the bytes leave from there, in the background, and other messages go between the pieces.
     */
    private fun startUpload(link: PeerLink, frame: Frame.Want) {
        val peerId = link.remote.id
        val key = peerId to frame.msgId
        val job = scope.launch(start = CoroutineStart.LAZY) {
            uploadTurns.computeIfAbsent(peerId) { Mutex() }.withLock { upload(link, frame.msgId, frame.offset) }
        }
        // Asked again: the earlier attempt has nothing more to say.
        uploads.put(key, job)?.cancel()
        job.invokeOnCompletion {
            if (uploads.remove(key, job)) {
                _transfers.update { it - Transfer.key(peerId, frame.msgId, true) }
                groupProgress(frame.msgId, peerId, null)
                // Nothing was said again while it was leaving. If it stopped with the link it left
                // over and another is up, now is when it is announced there.
                if (groupPending(peerId, frame.msgId) != null) scope.launch { flushGroups(peerId, connect = false) }
            }
        }
        job.start()
    }

    /** The message [msgId] written here in a group that [peerId] is of and has yet to get, if it is one. */
    private fun groupPending(peerId: String, msgId: String): ChatMessage? {
        for ((talk, conversation) in _messages.value) {
            if (!Groups.isId(talk)) continue
            conversation.firstOrNull { it.outgoing && it.id == msgId && peerId in it.waiting }?.let { return it }
        }
        return null
    }

    private suspend fun upload(link: PeerLink, msgId: String, from: Long) {
        val peerId = link.remote.id
        val store = attachments ?: return
        // Written to them, or in a group to all of them.
        fun message() = _messages.value[peerId].orEmpty().firstOrNull { it.outgoing && it.id == msgId } ?: groupPending(peerId, msgId)
        // Only what was announced and not confirmed: nothing is handed out again on request.
        val announced = message()?.takeIf { it.isOnItsWay } ?: return
        val attachment = announced.attachment ?: return
        val group = announced.peerId.takeIf(Groups::isId)
        if (from < 0 || from > attachment.size || from % Attachment.CHUNK_BYTES != 0L) return
        var offset = from
        try {
            while (offset < attachment.size && !link.isClosed) {
                // A voice does not wait behind a file: the file waits for the call to be over.
                while (calls.talksWith(peerId) && !link.isClosed) delay(CallDesk.PAUSE_MS)
                // Deleted while it was leaving: the rest stays here.
                if (message() == null) return
                val length = minOf(Attachment.CHUNK_BYTES.toLong(), attachment.size - offset).toInt()
                val bytes = withContext(Dispatchers.IO) { store.read(attachment, offset, length) }
                link.send(Frame.Chunk(msgId, offset, bytes))
                offset += length
                if (group == null) progress(peerId, msgId, true, attachment.kind, offset, attachment.size) else groupProgress(msgId, peerId, offset, announced)
            }
            // All of it left: time for the answer to come before it is announced again.
            if (group != null && offset >= attachment.size) groupHanded["$peerId/$msgId"] = Handed(now(), link)
        } catch (e: IOException) {
            note("An attachment to ${label(peerId)} stopped on its way: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** How far the attachment of a message written in a group got, with each of those it is leaving for. */
    private class GroupUpload(val groupId: String, val kind: Attachment.Kind, val size: Long) {
        val done = HashMap<String, Long>()
    }

    /** By message. Guards itself, what it holds, and what is shown of it. */
    private val groupUploads = HashMap<String, GroupUpload>()

    /**
     * The attachment of [msgId], written in a group, got to [done] bytes on its way to
     * [peerId], or with null is no longer leaving for them. What shows is all of them
     * together: one bar for a message, however many it goes to. [from] is the message, for
     * the first to say anything of it.
     */
    private fun groupProgress(msgId: String, peerId: String, done: Long?, from: ChatMessage? = null) {
        synchronized(groupUploads) {
            val attachment = from?.attachment
            val upload = groupUploads[msgId]
                ?: if (done != null && attachment != null) GroupUpload(from.peerId, attachment.kind, attachment.size).also { groupUploads[msgId] = it } else return
            if (done == null) upload.done.remove(peerId) else upload.done[peerId] = done
            val key = Transfer.key(upload.groupId, msgId, true)
            if (upload.done.isEmpty()) {
                groupUploads.remove(msgId)
                _transfers.update { it - key }
            } else {
                val all = Transfer(upload.groupId, msgId, true, upload.kind, upload.done.values.sum(), upload.size * upload.done.size)
                _transfers.update { it + (key to all) }
            }
        }
    }

    private val _groups = MutableStateFlow<Map<String, Group>>(emptyMap())

    /**
     * The groups of this device, by id: those it is in, those it was invited to, and those it
     * left or deleted and still has someone to tell, see [Group.isShown]. What is written in
     * one is in [messages] under the id of the group.
     */
    val groups: StateFlow<Map<String, Group>> = _groups.asStateFlow()

    /** What this profile shows to prove it comes after the key it had on another device, see [Succession]. */
    @Volatile
    private var moved: JSONArray? = null
    private val _untold = MutableStateFlow<Set<String>>(emptySet())

    /** The ways in that were given out before the move, by name: who comes by one is shown the proof. */
    @Volatile
    private var movedDoors: Set<String> = emptySet()

    /** The way in named [door] was made anew: nobody who comes by it knows the old key. */
    fun closeMovedDoor(door: String) {
        movedDoors = movedDoors - door
    }

    /** Those who have yet to see that proof: they know this profile under its old key. */
    val untold: StateFlow<Set<String>> = _untold.asStateFlow()

    /**
     * This profile came from another device: [chain] proves it, and is shown to each of
     * [untold] when a link is made with them, until they say they took it; and to whoever
     * comes by one of [doors], ways in that were given out under the old key.
     */
    fun restoreSuccession(chain: JSONArray?, untold: Set<String>, doors: Set<String> = emptySet()) {
        moved = chain?.takeIf { it.length() > 0 }
        _untold.value = if (moved == null) emptySet() else untold
        movedDoors = if (moved == null) emptySet() else doors
    }

    /**
     * [old] moved to another device, where it is [new]: all that was kept under the one is
     * kept under the other from now on. Called under [lock].
     */
    private fun succeed(old: String, new: String, name: String) {
        val was = _peers.value[old]
        // Someone only met in a group has nothing here but its place in it.
        val known = was != null && (was.isContact || was.isRequest)
        _peers.update { peers ->
            val there = peers[new]
            if (was == null || !known) return@update peers - old
            (peers - old) + (new to was.copy(
                id = new,
                name = name,
                state = there?.state ?: LinkState.DISCONNECTED,
                routes = there?.routes.orEmpty(),
                linkedVia = there?.linkedVia,
                isContact = was.isContact || there?.isContact == true,
                isRequest = was.isRequest && there?.isContact != true,
                isVerified = was.isVerified || there?.isVerified == true,
            ))
        }
        // The address made for the old key is not handed to the new one: it gets its own.
        ownAddresses.update { it - old }
        val time = now()
        _messages.update { all ->
            val line = ChatMessage(
                id = UUID.randomUUID().toString(),
                peerId = new,
                text = "",
                timestamp = time,
                outgoing = false,
                status = ChatMessage.Status.RECEIVED,
                encrypted = null,
                movedNote = true,
            )
            val moved = (all[old].orEmpty().map { it.copy(peerId = new) } + all[new].orEmpty()).sortedBy { it.timestamp } +
                listOfNotNull(line.takeIf { was?.isContact == true })
            (if (known && moved.isNotEmpty()) (all - old) + (new to moved) else all - old).mapValues { (key, conversation) ->
                // In the groups, what it wrote is its own still, and what waits for it waits still.
                fun of(message: ChatMessage) = message.author == old || old in message.waiting || old in message.reactions ||
                    old in message.reactionWaiting || old in message.editWaiting
                if (!Groups.isId(key) || conversation.none(::of)) return@mapValues conversation
                conversation.map { message ->
                    if (!of(message)) return@map message
                    message.copy(
                        author = if (message.author == old) new else message.author,
                        waiting = if (old in message.waiting) message.waiting - old + new else message.waiting,
                        reactions = message.reactions[old]?.let { message.reactions - old + (new to it) } ?: message.reactions,
                        reactionWaiting = if (old in message.reactionWaiting) message.reactionWaiting - old + new else message.reactionWaiting,
                        editWaiting = if (old in message.editWaiting) message.editWaiting - old + new else message.editWaiting,
                    )
                }
            }
        }
        _deletions.update { all -> all[old]?.let { (all - old) + (new to it + all[new].orEmpty()) } ?: all }
        val retold = ArrayList<String>()
        _groups.update { all ->
            retold.clear()
            all.mapValues { (_, group) ->
                if (group.admin != old && group.member(old) == null && old !in group.told && old !in group.gone) return@mapValues group
                val members = group.members.map { if (it.id == old) it.copy(id = new, name = name) else it }.distinctBy { it.id }
                val next = group.copy(
                    admin = if (group.admin == old) new else group.admin,
                    members = members,
                    told = if (old in group.told) group.told - old + new else group.told,
                    gone = if (old in group.gone) group.gone - old + new else group.gone,
                )
                // Made here: the others of the group learn it from the list, as any change to it.
                if (group.admin == id && group.member(old) != null) next.changed().also { retold += group.id } else next
            }
        }
        note("${old.take(6)} moved to another device, where it is ${new.take(6)}")
        retold.forEach(::tellGroup)
    }

    /** Puts back the groups of a previous run. */
    fun restoreGroups(groups: Collection<Group>) {
        _groups.value = groups.filter { Groups.isId(it.id) }.associateBy { it.id }
    }

    /** Where the others of each group reach this device, see [setGroupAddress]. */
    private val groupAddresses = ConcurrentHashMap<String, String>()

    /** When a message of a group was last handed to the link to a peer, by "peer/message". */
    private val groupHanded = ConcurrentHashMap<String, Handed>()

    /** When something was handed to a link, and to which: another link knows nothing of it. */
    private class Handed(val at: Long, val link: PeerLink)
    private val groupOutboxes = ConcurrentHashMap<String, Mutex>()
    private val memberDialing: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val memberDialedAt = ConcurrentHashMap<String, Long>()

    /**
     * Makes a group called [name] with the contacts [memberIds], and returns its id; null if
     * it cannot be: no name, nobody, or too many. Each of them is asked, and is in it once
     * they said yes.
     */
    fun createGroup(name: String, memberIds: Collection<String>): String? {
        val called = Groups.cleanName(name) ?: return null
        val peers = _peers.value
        val invited = memberIds.distinct().mapNotNull { peers[it] }.filter { it.isContact }
        if (invited.isEmpty() || invited.size >= Groups.MAX_MEMBERS) return null
        if (_groups.value.size >= Groups.MAX_GROUPS) return null
        val groupId = Groups.newId()
        val own = GroupMember(id, this.name, joined = true)
        val group = Group(groupId, called, admin = id, members = listOf(own) + invited.map { GroupMember(it.id, it.name) }, joined = true)
        _groups.update { it + (groupId to group) }
        note("Made a group of ${group.members.size}")
        tellGroup(groupId)
        return groupId
    }

    /** Asks more contacts into a group made here; false if they do not fit, or it is not one. */
    fun inviteToGroup(groupId: String, memberIds: Collection<String>): Boolean {
        val peers = _peers.value
        var done = false
        _groups.update { all ->
            done = false
            val group = all[groupId]?.takeIf { it.admin == id && it.isLive } ?: return@update all
            val added = memberIds.distinct().mapNotNull { peers[it] }.filter { it.isContact && group.member(it.id) == null }
            if (added.isEmpty() || group.members.size + added.size > Groups.MAX_MEMBERS) return@update all
            done = true
            val next = group.changed(group.members + added.map { GroupMember(it.id, it.name) })
            all + (groupId to next.copy(gone = group.gone - added.map { it.id }.toSet()))
        }
        if (done) tellGroup(groupId)
        return done
    }

    /** Takes someone out of a group made here. They are told, and so are the others. */
    fun removeFromGroup(groupId: String, memberId: String) {
        if (memberId == id) return
        var done = false
        _groups.update { all ->
            done = false
            val group = all[groupId]?.takeIf { it.admin == id && it.isLive } ?: return@update all
            val member = group.member(memberId) ?: return@update all
            done = true
            all + (groupId to group.changed(group.members - member).copy(gone = group.gone + memberId))
        }
        if (!done) return
        settleWaiting()
        tellGroup(groupId)
    }

    /** Gives a group made here another name. */
    fun renameGroup(groupId: String, name: String): Boolean {
        val called = Groups.cleanName(name) ?: return false
        var done = false
        _groups.update { all ->
            done = false
            val group = all[groupId]?.takeIf { it.admin == id && it.isLive && it.name != called } ?: return@update all
            done = true
            all + (groupId to group.changed(name = called))
        }
        if (done) tellGroup(groupId)
        return done
    }

    /**
     * Chooses how long what is written in a group made here stays from now on, null for as
     * long as anyone likes; the others are told with the list. What was already written keeps
     * the time it was written with.
     */
    fun setGroupTimer(groupId: String, timer: MessageTimer?): Boolean {
        var done = false
        _groups.update { all ->
            done = false
            val group = all[groupId]?.takeIf { it.admin == id && it.isLive && it.timer != timer } ?: return@update all
            done = true
            all + (groupId to group.changed(timer = timer))
        }
        if (done) {
            noteTimer(groupId, timer, outgoing = true)
            tellGroup(groupId)
        }
        return done
    }

    /**
     * Says yes to a group this device was invited to. From then on the others of the group
     * can reach it, at an address made for that group alone, and learn its id and its name.
     */
    fun joinGroup(groupId: String) {
        var done = false
        _groups.update { all ->
            done = false
            val group = all[groupId]?.takeIf { it.admin != id && it.isShown && !it.joined } ?: return@update all
            done = true
            all + (groupId to group.copy(joined = true))
        }
        if (done) tellGroup(groupId)
    }

    /**
     * Leaves a group, or says no to an invitation: what was written in it goes from this
     * device, and whoever made the group is told. A group made here is over for everyone.
     */
    fun leaveGroup(groupId: String) {
        var over = false
        _groups.update { all ->
            over = false
            val group = all[groupId]?.takeIf { it.isShown } ?: return@update all
            val next = if (group.admin == id) {
                val others = group.members.map { it.id }.filter { it != id }
                group.copy(closed = true, gone = group.gone + others, members = group.members.filter { it.id == id })
            } else {
                group.copy(left = true)
            }
            over = next.closed && next.gone.isEmpty()
            if (over) all - groupId else all + (groupId to next)
        }
        forgetGroupTalk(groupId)
        if (!over) tellGroup(groupId)
    }

    /**
     * Records where the others of the group [groupId] reach this device, an address made for
     * that group alone, and has them told. Null when there is none any more.
     */
    fun setGroupAddress(groupId: String, onion: String?) {
        if (onion == null) {
            groupAddresses.remove(groupId)
            return
        }
        if (!Onion.isValid(onion)) return
        groupAddresses[groupId] = onion
        _groups.update { all ->
            val group = all[groupId]?.takeIf { it.admin == id && !it.closed } ?: return@update all
            if (group.member(id)?.onion == onion) return@update all
            all + (groupId to group.changed(group.members.map { if (it.id == id) it.copy(onion = onion) else it }))
        }
        tellGroup(groupId)
    }

    /**
     * Writes [text] in a group: it goes to each of the others who said yes, over the link this
     * device has with them, as soon as they can be reached. False if this device is not in it.
     * [reply] is the message of the group it answers, whoever wrote that one. With [once],
     * each of them looks at it once, and what it says goes from here when all of them have it.
     */
    fun postGroup(groupId: String, text: String, reply: Reply? = null, once: Once? = null, attachment: Attachment? = null): Boolean {
        val group = _groups.value[groupId]?.takeIf { it.isLive } ?: return false
        if ((text.isEmpty() && attachment == null) || text.length > MAX_TEXT) return false
        // An answer is to something that is there, and that is a message.
        val answered = reply?.takeIf { asked ->
            _messages.value[groupId].orEmpty().any { it.id == asked.msgId && it.outgoing == asked.outgoing && !it.isLine }
        }
        val blocked = _blocked.value
        val to = group.members.filter { it.id != id && it.joined && it.id !in blocked }.map { it.id }.toSet()
        append(ChatMessage(
            id = UUID.randomUUID().toString(),
            peerId = groupId,
            text = text,
            timestamp = now(),
            outgoing = true,
            status = if (to.isEmpty()) ChatMessage.Status.DELIVERED else ChatMessage.Status.SENDING,
            attachment = attachment,
            once = once?.copy(opened = false),
            // It only ever leaves over links, and every link is encrypted.
            encrypted = true,
            timer = group.timer,
            // Its writer saw it: both clocks run from now, and the first to run out takes it.
            expiresAt = listOfNotNull(group.timer?.sentMs, group.timer?.seenMs).minOrNull()?.let { now() + it },
            reply = answered,
            waiting = to,
            // Looked at once and with nobody to look at it: nothing to keep.
        ).let { if (it.isOver) it.spent() else it })
        for (peerId in to) scope.launch { flushGroups(peerId, connect = true) }
        return true
    }

    /** Who of [group] is told what is written and done in it: the others who said yes. */
    private fun others(group: Group): Set<String> {
        val blocked = _blocked.value
        return group.members.filter { it.id != id && it.joined && it.id !in blocked }.mapTo(HashSet()) { it.id }
    }

    /**
     * As [edit], in a group: each of the others is told, as soon as it can be. Someone who
     * read the message and hears of the change too late keeps what they read: several people
     * cannot be made to go back together, as two can.
     */
    private fun editGroup(groupId: String, msgId: String, text: String): Boolean {
        val group = _groups.value[groupId]?.takeIf { it.isLive } ?: return false
        if (text.isBlank() || text.length > MAX_TEXT) return false
        val to = others(group)
        var changed = false
        _messages.update { all ->
            changed = false
            val conversation = all[groupId] ?: return@update all
            val time = now()
            val next = conversation.map { message ->
                if (message.id != msgId || !message.canEditAt(time) || message.text == text) return@map message
                changed = true
                message.copy(text = text, edited = true, editWaiting = to)
            }
            if (changed) all + (groupId to next) else all
        }
        if (!changed) return false
        for (peerId in to) {
            groupHanded.remove("$peerId/e/$msgId")
            scope.launch { flushGroups(peerId, connect = true) }
        }
        return true
    }

    /**
     * [peerId] changed what its message of a group says. Returns whether there is nothing more
     * to say of it: not when the message itself has yet to arrive.
     */
    private fun groupEdited(peerId: String, frame: Frame.GroupEdit): Boolean {
        val group = _groups.value[frame.group]?.takeIf { it.isLive } ?: return false
        if (group.member(peerId) == null) return false
        fun meant(message: ChatMessage) = !message.outgoing && message.id == frame.msgId && message.author == peerId
        var known = false
        _messages.update { all ->
            val conversation = all[group.id].orEmpty()
            val message = conversation.firstOrNull(::meant)
            known = message != null || frame.msgId in _gone.value[group.id].orEmpty()
            if (message == null || message.isLine || message.attachment != null || message.once != null) return@update all
            if (frame.text.isBlank() || frame.text.length > MAX_TEXT) return@update all
            val same = message.text == frame.text
            if (same && message.edited) return@update all
            // Too late for what was read here; what nobody looked at yet may still change.
            val late = now() - message.timestamp > ChatMessage.EDIT_WINDOW_MS + ChatMessage.EDIT_LATE_MS
            if (!same && late && message.seen) return@update all
            all + (group.id to conversation.map { if (meant(it)) it.copy(text = frame.text, edited = true) else it })
        }
        return known
    }

    /** [peerId] heard that a message of a group written here says [frame]'s text now. */
    private fun groupEditTold(peerId: String, frame: Frame.GroupEdited) {
        groupHanded.remove("$peerId/e/${frame.msgId}")
        fun told(message: ChatMessage) =
            message.outgoing && message.id == frame.msgId && peerId in message.editWaiting && message.text == frame.text
        _messages.update { all ->
            val conversation = all[frame.group] ?: return@update all
            if (conversation.none(::told)) return@update all
            all + (frame.group to conversation.map { if (told(it)) it.copy(editWaiting = it.editWaiting - peerId) else it })
        }
    }

    /** As [react], in a group: each of the others is told, as soon as it can be. */
    private fun reactGroup(groupId: String, msgId: String, outgoing: Boolean, emoji: String?) {
        val group = _groups.value[groupId]?.takeIf { it.isLive } ?: return
        val clean = Reaction.clean(emoji)
        if (emoji != null && clean == null) return
        val to = others(group)
        var changed = false
        _messages.update { all ->
            changed = false
            val conversation = all[groupId] ?: return@update all
            val next = conversation.map { message ->
                val asked = message.id == msgId && message.outgoing == outgoing && !message.isLine
                if (!asked || message.reaction == clean) return@map message
                changed = true
                message.copy(reaction = clean, reactionWaiting = to, reactedAt = now())
            }
            if (changed) all + (groupId to next) else all
        }
        if (!changed) return
        for (peerId in to) {
            // What was handed a moment ago said something else: this one does not wait its turn.
            groupHanded.remove("$peerId/r/$msgId")
            scope.launch { flushGroups(peerId, connect = true) }
        }
    }

    /**
     * [peerId] put an emoji on a message of a group, or took off what it had put. Returns
     * whether that is known here now: not when the message itself has yet to arrive, in which
     * case [peerId] says it again later.
     */
    private fun groupReacted(peerId: String, frame: Frame.GroupReact): Boolean {
        val group = _groups.value[frame.group]?.takeIf { it.isLive } ?: return false
        if (group.member(peerId) == null) return false
        val own = frame.by == id
        fun meant(message: ChatMessage) = message.id == frame.msgId && message.outgoing == own && (own || message.author == frame.by)
        var known = false
        _messages.update { all ->
            val conversation = all[group.id].orEmpty()
            val message = conversation.firstOrNull(::meant)
            // Deleted here: nothing to put it on, and no reason to hear of it again.
            known = message != null || frame.msgId in _gone.value[group.id].orEmpty()
            if (message == null || message.isLine || message.reactions[peerId] == frame.emoji) return@update all
            all + (group.id to conversation.map {
                if (!meant(it)) it
                else it.copy(reactions = if (frame.emoji == null) it.reactions - peerId else it.reactions + (peerId to frame.emoji))
            })
        }
        return known
    }

    /** [peerId] knows what stands on a message of a group from here: unless it changed since. */
    private fun groupReactionTold(peerId: String, frame: Frame.GroupReacted) {
        groupHanded.remove("$peerId/r/${frame.msgId}")
        val own = frame.by == id
        fun told(message: ChatMessage) =
            message.id == frame.msgId && message.outgoing == own && peerId in message.reactionWaiting && message.reaction == frame.emoji
        _messages.update { all ->
            val conversation = all[frame.group] ?: return@update all
            if (conversation.none(::told)) return@update all
            all + (frame.group to conversation.map { if (told(it)) it.copy(reactionWaiting = it.reactionWaiting - peerId) else it })
        }
    }

    /** Whether [peerId] and this device have a group to talk about. */
    private fun sharesGroup(peerId: String) = _groups.value.values.any { group ->
        (group.isLive && group.member(peerId) != null) || (group.admin == id && peerId in group.gone) ||
            (group.left && group.admin == peerId)
    }

    /** Has everyone of a group told what they are owed, dialing those who are not linked. */
    private fun tellGroup(groupId: String) {
        val group = _groups.value[groupId] ?: return
        for (peerId in (group.members.map { it.id } + group.gone + group.admin).distinct()) {
            if (peerId != id) scope.launch { flushGroups(peerId, connect = true) }
        }
    }

    /** What is written in a group that is no more, and what was owed about it, goes. */
    private fun forgetGroupTalk(groupId: String) {
        _messages.update { it - groupId }
        dropReceptions(null, group = groupId)
        _deletions.update { all ->
            if (all.values.none { pending -> pending.any { it.group == groupId } }) return@update all
            all.mapValues { (_, pending) -> pending.filterNot { it.group == groupId } }.filterValues { it.isNotEmpty() }
        }
        groupAddresses.remove(groupId)
    }

    /** Has the others of a group told that messages written here were deleted. */
    private fun oweGroup(groupId: String, deletions: List<Deletion>) {
        val group = _groups.value[groupId]?.takeIf { it.isLive } ?: return
        val blocked = _blocked.value
        val to = group.members.filter { it.id != id && it.joined && it.id !in blocked }.map { it.id }
        if (to.isEmpty()) return
        val owed = deletions.map { it.copy(group = groupId) }
        _deletions.update { all ->
            var next = all
            for (peerId in to) {
                val pending = next[peerId].orEmpty()
                next = next + (peerId to (pending + owed.filterNot { it in pending }).takeLast(MAX_PENDING_DELETIONS))
            }
            next
        }
        for (peerId in to) scope.launch { flushGroups(peerId, connect = true) }
    }

    /** Everything about groups that [peerId] is owed right now, in the order it is to be said. */
    private fun groupFrames(peerId: String, over: PeerLink? = null): List<Frame> {
        val groups = _groups.value
        if (groups.isEmpty() || peerId in _blocked.value) return emptyList()
        val frames = ArrayList<Frame>()
        val time = now()
        for (group in groups.values) {
            if (group.admin == id) {
                if (peerId in group.gone) {
                    frames += Frame.Group(group.id, "", Groups.OVER, emptyList(), closed = true)
                } else if (!group.closed && group.member(peerId) != null && peerId !in group.told) {
                    frames += Frame.Group(group.id, group.name, group.rev, group.members, timer = group.timer)
                }
            } else if (group.admin == peerId) {
                val own = group.member(id)
                val address = groupAddresses[group.id]
                if (group.left) {
                    frames += Frame.GroupJoin(group.id, accept = false, onion = null)
                } else if (group.joined && own != null && (!own.joined || (address != null && own.onion != address))) {
                    frames += Frame.GroupJoin(group.id, accept = true, onion = address)
                }
            }
            if (!group.isLive || group.member(peerId) == null) continue
            val conversation = _messages.value[group.id].orEmpty()
            for (message in conversation) {
                // What was put on a message is said to whoever has the message: of one written
                // here, once it arrived there.
                if (peerId in message.reactionWaiting && !(message.outgoing && peerId in message.waiting)) {
                    val by = if (message.outgoing) id else message.author
                    if (by != null && !inHand("$peerId/r/${message.id}", time, over)) {
                        frames += Frame.GroupReact(group.id, message.id, by, message.reaction)
                    }
                }
                // A change, like an emoji, is for whoever has the message already: the others
                // get it as it reads now.
                if (message.outgoing && peerId in message.editWaiting && peerId !in message.waiting &&
                    !inHand("$peerId/e/${message.id}", time, over)
                ) {
                    frames += Frame.GroupEdit(group.id, message.id, message.text)
                }
                if (!message.outgoing || peerId !in message.waiting) continue
                // Handed to this link a moment ago: its answer may still be on its way.
                if (inHand("$peerId/${message.id}", time, over)) continue
                val capture = message.capture
                if (capture != null) {
                    frames += Frame.GroupCaptured(group.id, message.id, message.timestamp, message.timer, capture)
                    continue
                }
                // Who wrote what it answers: this device, or whoever it has it from.
                val answered = message.reply
                val by = when {
                    answered == null -> null
                    answered.outgoing -> id
                    else -> conversation.firstOrNull { !it.outgoing && it.id == answered.msgId }?.author
                }
                val attachment = message.attachment
                if (attachment != null) {
                    // Its bytes are leaving for them, or waiting their turn: nothing to say again.
                    if (uploads.containsKey(peerId to message.id)) continue
                    frames += Frame.GroupMedia(
                        group.id,
                        Frame.Media(
                            message.id, message.timestamp, message.timer, attachment.kind, attachment.size,
                            attachment.hash, attachment.durationMs, attachment.width, attachment.height,
                            message.once, answered?.msgId?.takeIf { by != null }?.let { Reply(it, outgoing = false) },
                            attachment.name, attachment.imported,
                        ),
                        by,
                    )
                    continue
                }
                frames += Frame.GroupText(
                    group.id, message.id, message.text, message.timestamp, answered?.msgId?.takeIf { by != null }, by, message.timer,
                    message.once != null,
                )
            }
        }
        for (deletion in _deletions.value[peerId].orEmpty()) {
            deletion.group?.let { frames += Frame.GroupDelete(it, deletion.msgId, deletion.quiet) }
        }
        return frames
    }

    /**
     * Whether what goes by [key] was handed a moment ago to the link that is to carry it now,
     * [over], or to any when that is not known: its answer may still be on its way.
     */
    private fun inHand(key: String, time: Long, over: PeerLink?): Boolean {
        val handed = groupHanded[key] ?: return false
        return time - handed.at < GROUP_RESEND_MS && (over == null || handed.link === over)
    }

    /** Sends [peerId] what it is owed about groups. With [connect], dials first if no link is up. */
    private suspend fun flushGroups(peerId: String, connect: Boolean) {
        groupOutboxes.computeIfAbsent(peerId) { Mutex() }.withLock {
            // What was handed to a link that another took the place of is owed still.
            val live = linkFor(peerId)
            if (groupFrames(peerId, live).isEmpty()) return
            val link = live ?: run {
                if (connect) reachMember(peerId)
                linkFor(peerId)
            } ?: return
            for (frame in groupFrames(peerId, link)) {
                try {
                    link.send(frame)
                } catch (_: FrameTooLarge) {
                    continue
                } catch (_: IOException) {
                    return
                }
                if (frame is Frame.GroupText) groupHanded["$peerId/${frame.msgId}"] = Handed(now(), link)
                if (frame is Frame.GroupMedia) groupHanded["$peerId/${frame.media.msgId}"] = Handed(now(), link)
                if (frame is Frame.GroupReact) groupHanded["$peerId/r/${frame.msgId}"] = Handed(now(), link)
                if (frame is Frame.GroupEdit) groupHanded["$peerId/e/${frame.msgId}"] = Handed(now(), link)
            }
        }
    }

    /**
     * Links to someone of a group: as to any contact if it is one, and otherwise at the
     * address it gave the group, for the group and nothing else.
     */
    private suspend fun reachMember(peerId: String): Boolean {
        if (linkFor(peerId) != null) return true
        val peer = _peers.value[peerId]
        if (peer?.isContact == true) return connectTo(peerId)
        if (peer?.isRequest == true) return false
        val route = routeByOnion ?: return false
        val onions = _groups.value.values.mapNotNull { it.member(peerId)?.onion }.distinct()
        if (onions.isEmpty()) return false
        // One attempt at a time, and not right after one that failed.
        val last = memberDialedAt[peerId]
        if (last != null && now() - last < AUTO_DIAL_INTERVAL_MS) return false
        if (!memberDialing.add(peerId)) return false
        try {
            memberDialedAt[peerId] = now()
            for (onion in onions) {
                val way = route(onion) ?: continue
                note("Dialing ${peerId.take(6)} of a group by ${describe(way)}")
                try {
                    connect(way, expected = peerId, member = true)
                } catch (e: IOException) {
                    note("${describe(way)} to ${peerId.take(6)} failed: ${e.message ?: e.javaClass.simpleName}")
                }
                if (linkFor(peerId) != null) return true
            }
        } finally {
            memberDialing.remove(peerId)
        }
        return false
    }

    /** Someone met in a group writes outside of it: that makes a request, where those are taken. */
    private fun asks(peerId: String): Boolean {
        if (!acceptsRequests) return false
        var asked = false
        _peers.update { peers ->
            asked = false
            val known = peers[peerId] ?: return@update peers
            if (known.isContact || known.isRequest || peers.values.count { it.isRequest } >= MAX_REQUESTS) return@update peers
            asked = true
            peers + (peerId to known.copy(isRequest = true))
        }
        if (asked) note("${label(peerId)} asks to be a contact")
        return asked
    }

    /**
     * [peerId] says who is in a group. Taken from whoever made the group and nobody else; for
     * a group not known here, from a contact, and then it is an invitation to answer. Returns
     * whether to say that it was read.
     */
    private fun rostered(peerId: String, frame: Frame.Group): Boolean {
        var answer = false
        var over = false
        var fresh = false
        var timed = false
        _groups.update { all ->
            answer = false
            over = false
            fresh = false
            timed = false
            val known = all[frame.id]
            if (known != null) {
                // A group made here is nobody else's to change.
                if (known.admin != peerId) return@update all
                answer = true
                if (frame.closed || frame.members.none { it.id == id }) {
                    over = true
                    return@update all - frame.id
                }
                if (frame.rev < known.rev || frame.name.isEmpty()) return@update all
                // Said in the conversation, for whoever reads it there.
                timed = known.joined && known.timer != frame.timer
                all + (frame.id to known.copy(name = frame.name, members = frame.members, rev = frame.rev, timer = frame.timer))
            } else {
                answer = frame.closed
                if (frame.closed) return@update all
                val asked = _peers.value[peerId]?.isContact == true && frame.name.isNotEmpty() &&
                    frame.members.any { it.id == id } && frame.members.any { it.id == peerId } &&
                    all.size < Groups.MAX_GROUPS
                if (!asked) return@update all
                answer = true
                fresh = true
                all + (frame.id to Group(frame.id, frame.name, admin = peerId, members = frame.members, rev = frame.rev, timer = frame.timer))
            }
        }
        if (over) {
            forgetGroupTalk(frame.id)
            note("A group is over for this device")
        } else if (answer && !frame.closed) {
            settleWaiting()
            tellGroup(frame.id)
        }
        if (fresh) note("${label(peerId)} invites this device to a group")
        if (timed) noteTimer(frame.id, frame.timer, outgoing = false, author = peerId)
        return answer
    }

    /** [peerId] read what it was told of a group made here, as it stood at [rev]. */
    private fun rosterSeen(peerId: String, groupId: String, rev: Long) {
        var over = false
        _groups.update { all ->
            over = false
            val group = all[groupId]?.takeIf { it.admin == id } ?: return@update all
            if (rev == Groups.OVER) {
                if (peerId !in group.gone) return@update all
                val next = group.copy(gone = group.gone - peerId)
                over = next.closed && next.gone.isEmpty()
                if (over) all - groupId else all + (groupId to next)
            } else if (rev == group.rev && group.member(peerId) != null && peerId !in group.told) {
                all + (groupId to group.copy(told = group.told + peerId))
            } else {
                all
            }
        }
        if (over) forgetGroupTalk(groupId)
    }

    /** Someone answers an invitation to a group made here, says where it is reached, or leaves. */
    private suspend fun joined(link: PeerLink, frame: Frame.GroupJoin) {
        val peerId = link.remote.id
        var over = false
        var changed = false
        _groups.update { all ->
            over = false
            changed = false
            val group = all[frame.id]?.takeIf { it.admin == id && !it.closed }
            val member = group?.member(peerId)
            if (group == null || member == null) {
                // Not in it, whatever it believes: it is told so.
                over = true
                return@update all
            }
            if (!frame.accept) {
                // Told that it is over like anyone taken out: after whatever is on its way to it.
                changed = true
                return@update all + (group.id to group.changed(group.members - member).copy(gone = group.gone + peerId))
            }
            val next = member.copy(joined = true, onion = frame.onion ?: member.onion, name = link.remote.name)
            if (next == member) return@update all
            changed = true
            all + (group.id to group.changed(group.members.map { if (it.id == peerId) next else it }))
        }
        if (over) {
            try {
                link.send(Frame.Group(frame.id, "", Groups.OVER, emptyList(), closed = true))
            } catch (_: IOException) {
                // Said again the next time it asks.
            }
        }
        if (changed) {
            note("${label(peerId)} ${if (frame.accept) "is in" else "left"} a group")
            settleWaiting()
            tellGroup(frame.id)
        } else if (!over) {
            scope.launch { flushGroups(peerId, connect = false) }
        }
    }

    /** Something written in a group arrives from [peerId]; returns whether it is kept. */
    private fun receiveGroup(peerId: String, frame: Frame.GroupText, capture: Capture? = null, attachment: Attachment? = null): Boolean {
        val group = _groups.value[frame.group]?.takeIf { it.isLive } ?: return false
        if (group.member(peerId) == null) return false
        _messages.update { all ->
            val conversation = all[group.id].orEmpty()
            // The same message can arrive twice if its writer never saw the answer.
            if (conversation.any { !it.outgoing && it.id == frame.msgId } || frame.msgId in _gone.value[group.id].orEmpty()) return@update all
            val latest = now()
            all + (group.id to conversation + ChatMessage(
                id = frame.msgId,
                peerId = group.id,
                text = frame.text,
                timestamp = frame.timestamp.coerceAtMost(latest),
                outgoing = false,
                status = ChatMessage.Status.RECEIVED,
                encrypted = true,
                timer = frame.timer,
                // Counted from its arrival, by this device's clock alone; or from when it is seen.
                expiresAt = frame.timer?.sentMs?.let { latest + it },
                seen = false,
                attachment = attachment,
                capture = capture,
                once = if (frame.once) Once() else null,
                // Theirs to whoever reads it, unless it is one written here.
                reply = frame.reply?.let { Reply(it, outgoing = frame.replyBy == id) },
                author = peerId,
            ))
        }
        return true
    }

    /** [peerId] has the message [msgId] of a group: one less to wait for. */
    private fun groupDelivered(peerId: String, groupId: String, msgId: String) {
        groupHanded.remove("$peerId/$msgId")
        _messages.update { all ->
            val conversation = all[groupId] ?: return@update all
            if (conversation.none { it.outgoing && it.id == msgId && peerId in it.waiting }) return@update all
            all + (groupId to conversation.map { message ->
                if (!message.outgoing || message.id != msgId || peerId !in message.waiting) return@map message
                val left = message.waiting - peerId
                val moved = message.copy(waiting = left, status = if (left.isEmpty()) ChatMessage.Status.DELIVERED else ChatMessage.Status.SENT)
                // One to be looked at once reached all its readers: its writer keeps nothing of it.
                if (moved.isOver) moved.spent() else moved
            })
        }
    }

    /**
     * Stops waiting, for what was written in groups, for those who are no longer in them, and
     * for anyone once [Groups.WAIT_MS] went by.
     */
    private fun settleWaiting() {
        val groups = _groups.value
        _messages.update { all ->
            if (all.keys.none(Groups::isId)) return@update all
            val time = now()
            var changed = false
            val next = all.mapValues { (key, conversation) ->
                if (!Groups.isId(key) || conversation.none { it.waiting.isNotEmpty() || it.reactionWaiting.isNotEmpty() || it.editWaiting.isNotEmpty() }) {
                    return@mapValues conversation
                }
                val members = groups[key]?.members?.mapTo(HashSet()) { it.id }.orEmpty()
                conversation.map { message ->
                    var next = message
                    if (message.outgoing && message.waiting.isNotEmpty()) {
                        val left = if (time - message.timestamp > Groups.WAIT_MS) emptySet() else message.waiting.filterTo(HashSet()) { it in members }
                        if (left.size != message.waiting.size) {
                            next = next.copy(waiting = left, status = if (left.isEmpty()) ChatMessage.Status.DELIVERED else message.status)
                            if (next.isOver) next = next.spent()
                        }
                    }
                    if (message.reactionWaiting.isNotEmpty()) {
                        val left = if (time - message.reactedAt > Groups.WAIT_MS) emptySet() else message.reactionWaiting.filterTo(HashSet()) { it in members }
                        if (left.size != message.reactionWaiting.size) next = next.copy(reactionWaiting = left)
                    }
                    if (message.editWaiting.isNotEmpty()) {
                        val left = if (time - message.timestamp > Groups.WAIT_MS) emptySet() else message.editWaiting.filterTo(HashSet()) { it in members }
                        if (left.size != message.editWaiting.size) next = next.copy(editWaiting = left)
                    }
                    if (next !== message) changed = true
                    next
                }
            }
            if (changed) next else all
        }
    }

    private val Frame.isOfGroups: Boolean
        get() = this is Frame.Group || this is Frame.GroupSeen || this is Frame.GroupJoin || this is Frame.GroupText ||
            this is Frame.GroupCaptured || this is Frame.GroupMedia ||
            this is Frame.GroupAck || this is Frame.GroupDelete || this is Frame.GroupDeleted ||
            this is Frame.GroupReact || this is Frame.GroupReacted || this is Frame.GroupEdit || this is Frame.GroupEdited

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
                val moved = message.copy(status = status, encrypted = message.encrypted?.let { true }, expiresAt = expiresAt)
                // One to be looked at once reached its reader: its writer keeps nothing of it.
                if (moved.isOver) moved.spent() else moved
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
        // What is written live leaves in the order it was written; when several wait, only
        // the latest does, which is all that is still worth showing.
        scope.launch {
            var before = _messages.value
            _messages.collect { now ->
                noteGone(before, now)
                before = now
            }
        }
        scope.launch {
            var shown = emptyMap<String, String>()
            liveWanted.collect { wanted ->
                for (peerId in shown.keys + wanted.keys) {
                    val text = wanted[peerId].orEmpty()
                    if (text == shown[peerId].orEmpty()) continue
                    if (text.isEmpty()) _liveShownTo.update { it - peerId }
                    if (_peers.value[peerId]?.isContact != true) continue
                    try {
                        linkFor(peerId)?.send(Frame.Live(text))
                    } catch (_: IOException) {
                        // The link is going: what it carried goes with it.
                    }
                }
                shown = wanted
            }
        }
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

        /** How many of those who dialed in are heard at once before they proved who they are. */
        private const val MAX_KNOCKING = 64
        private const val MAX_HANDSHAKES = 96

        /** More links than anyone has contacts and people in groups to be linked to. */
        private const val MAX_LINKS = 1024
        private const val RACE_WINDOW_MS = 5_000L
        private const val AUTO_DIAL_INTERVAL_MS = 10_000L
        private const val LINK_CHECK_MS = 4_000L

        /** A message of a group handed to a link and not answered is handed to it again after this long. */
        private const val GROUP_RESEND_MS = 45_000L

        /**
         * How many strangers can wait for an answer at once; the next ones are turned away.
         * Kept low: each open link holds a thread that reads from it, and those are not endless.
         */
        const val MAX_REQUESTS = 20

        /** How many messages a stranger can leave before being answered, and how long each. */
        const val MAX_REQUEST_MESSAGES = 20
        const val MAX_REQUEST_TEXT = 2_000

        /** How many of the messages that are gone are remembered, for each conversation. */
        const val MAX_GONE = 256

        /** How long what is written in one message can be: far below what a link carries at once. */
        const val MAX_TEXT = 20_000
        const val MAX_NICKNAME_LENGTH = 40

        /** For this long after saying that the screen was captured, the same is not said again. */
        const val CAPTURE_QUIET_MS = 3_000L

        /** How many attachments can be arriving from one peer at once; a new one pushes the oldest out. */
        const val MAX_RECEPTIONS = 2

        /** How many deletions can wait for a peer that stays out of reach; the oldest go first. */
        const val MAX_PENDING_DELETIONS = 5000

        /** The most nothing sent back for a [Frame.Pad]: what a word that something arrived takes. */
        private const val COVER_ANSWER_FILL = 100

        /** A peer's word on when a timer was chosen is taken up to here: room is left to choose after it. */
        private const val MAX_TIMER_SET_AT = Long.MAX_VALUE / 2

        private val KEEP_ALL = Retention()

        /** Between two looks at what is due: not in a loop, and not so far apart that a clock set forward goes unnoticed. */
        private const val SWEEP_MIN_MS = 200L
        private const val SWEEP_MAX_MS = 60_000L
    }
}
