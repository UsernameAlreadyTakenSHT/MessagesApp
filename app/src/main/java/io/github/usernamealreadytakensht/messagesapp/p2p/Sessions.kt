package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.util.UUID

/**
 * A live session with one contact, as this device knows it. There is one at most.
 *
 * What is said in one is in no conversation and is written nowhere: it is here, in memory,
 * until its time is up, and all of it goes the moment either of the two leaves.
 *
 * @property outgoing asked for here, or by the other.
 * @property ttlMs how long each thing said stays, on each device, from when it got there.
 * @property said what was said and has not gone yet, oldest first.
 * @property end why it is over, once it is.
 */
data class LiveSession(
    val peerId: String,
    val id: String,
    val outgoing: Boolean,
    val state: State,
    val ttlMs: Long,
    val said: List<Said> = emptyList(),
    val end: End? = null,
) {
    enum class State {
        /** Asked, and the other is not in yet. */
        ASKED,

        /** The two are in. */
        OPEN,
        OVER,
    }

    enum class End {
        /** The other left. */
        CLOSED,
        DECLINED,

        /** Whoever was asked was in another one. */
        BUSY,
        NO_ANSWER,

        /** The link it was on went down. */
        LOST,

        /** There was no link to whoever was asked. */
        UNREACHABLE,
    }

    /** Something said in a session. [goesAt] is when this device lets go of it. */
    class Said(val id: String, val outgoing: Boolean, val text: String, val goesAt: Long)

    val isOver: Boolean get() = state == State.OVER

    /** Never what was said: this ends up wherever a state is printed. */
    override fun toString(): String = "LiveSession($id, $state, ${said.size} said)"

    companion object {
        /** The clock [Said.goesAt] is read on: one that setting the time of the phone does not move. */
        fun clock(): Long = steadyMs()

        /** How long what is said can stay: nothing else is taken. */
        val TTLS = listOf(10_000L, 30_000L, 120_000L, 600_000L)

        /** How many things said are held at once; past that, the oldest goes before its time. */
        const val MAX_SAID = 500
    }
}

/**
 * The one live session this device may be in. Nothing of it leaves this object except to
 * the screen and to the link: no conversation, no store, no notification, no journal.
 *
 * A session lives on the link it was asked on and ends with it: what was said to someone
 * is not said again to whatever comes next.
 */
internal class SessionDesk(private val scope: CoroutineScope, private val now: () -> Long) {
    private val often = Often(Often.MOST, Often.WINDOW_MS, now)
    private val _session = MutableStateFlow<LiveSession?>(null)

    /** The session that is asked for or open, or the last one for as long as its end is shown. */
    val session: StateFlow<LiveSession?> = _session.asStateFlow()

    /** The link the session is on; null for none, and while the link is still being found. */
    private var link: PeerLink? = null

    /** What has yet to leave for the other side, in the order it was said. */
    private var outbox: Channel<Frame>? = null
    private var wait: Job? = null
    private var sweep: Job? = null

    private fun current(): LiveSession? = _session.value?.takeUnless { it.isOver }

    /** From here on the session is on [on], and what [put] hands over leaves in order. */
    private fun bind(on: PeerLink) {
        val box = Channel<Frame>(Channel.UNLIMITED)
        link = on
        outbox = box
        scope.launch {
            try {
                for (frame in box) on.send(frame)
            } catch (_: IOException) {
                // The link is going down, and the session with it.
            }
        }
    }

    private fun put(frame: Frame) {
        outbox?.trySend(frame)
    }

    /** Lets go of the link: what was handed over still leaves, nothing more does. */
    private fun unbind() {
        outbox?.close()
        outbox = null
        link = null
        wait?.cancel()
        wait = null
        sweep?.cancel()
        sweep = null
    }

    private fun giveUpAfter(id: String, ms: Long, then: () -> Unit) {
        wait?.cancel()
        wait = scope.launch {
            delay(ms)
            synchronized(this@SessionDesk) {
                if (current()?.let { it.id == id && it.state == LiveSession.State.ASKED } == true) then()
            }
        }
    }

    /** While the two are in: what was said goes when its time is up. */
    private fun watch() {
        sweep?.cancel()
        sweep = scope.launch {
            while (true) {
                delay(SWEEP_MS)
                prune()
            }
        }
    }

    @Synchronized
    fun prune() {
        val mine = current() ?: return
        val time = now()
        val kept = mine.said.filter { it.goesAt > time }
        if (kept.size != mine.said.size) _session.value = mine.copy(said = kept)
    }

    /**
     * Starts a session with [peerId], whose link is yet to be found; null if there is one
     * already or [ttlMs] is not one of [LiveSession.TTLS]. [ask] comes next, or [over].
     */
    @Synchronized
    fun reserve(peerId: String, ttlMs: Long): String? {
        if (current() != null || ttlMs !in LiveSession.TTLS) return null
        val id = UUID.randomUUID().toString()
        _session.value = LiveSession(peerId, id, outgoing = true, state = LiveSession.State.ASKED, ttlMs = ttlMs)
        return id
    }

    /** Asks over [on], for the session [id] that [reserve] started, if it was not given up since. */
    @Synchronized
    fun ask(id: String, on: PeerLink) {
        val mine = current()?.takeIf { it.id == id && it.outgoing && it.state == LiveSession.State.ASKED } ?: return
        bind(on)
        put(Frame.SessionAsk(id, mine.ttlMs))
        giveUpAfter(id, ASK_MS) {
            put(Frame.SessionEnd(id, LiveSession.End.CLOSED))
            over(id, LiveSession.End.NO_ANSWER)
        }
    }

    /** Says yes to the session that is asked for here, if it still is [id]: whichever it is when null. */
    @Synchronized
    fun join(id: String? = null) {
        val mine = current()?.takeIf { !it.outgoing && it.state == LiveSession.State.ASKED && (id == null || it.id == id) } ?: return
        wait?.cancel()
        _session.value = mine.copy(state = LiveSession.State.OPEN)
        put(Frame.SessionJoin(mine.id))
        watch()
    }

    /** Says [text] in the session that is open; false if there is none, or nothing to say. */
    @Synchronized
    fun say(text: String): Boolean {
        val mine = current()?.takeIf { it.state == LiveSession.State.OPEN } ?: return false
        if (text.isBlank() || text.length > P2pNode.MAX_TEXT) return false
        val said = LiveSession.Said(UUID.randomUUID().toString(), outgoing = true, text = text, goesAt = now() + mine.ttlMs)
        _session.value = mine.copy(said = (mine.said + said).takeLast(LiveSession.MAX_SAID))
        put(Frame.SessionSay(mine.id, said.id, text))
        return true
    }

    /**
     * Leaves the session there is, or says no to the one that is asked for: nothing of it is
     * left here, not even that there was one. Also takes off the screen how the last one ended.
     */
    @Synchronized
    fun close() {
        val mine = current()
        if (mine != null) {
            val declined = !mine.outgoing && mine.state == LiveSession.State.ASKED
            put(Frame.SessionEnd(mine.id, if (declined) LiveSession.End.DECLINED else LiveSession.End.CLOSED))
            unbind()
        }
        _session.value = null
    }

    /** Forgets the session there is, or how it ended, if it is with [peerId]. */
    @Synchronized
    fun drop(peerId: String) {
        if (_session.value?.peerId == peerId) close()
    }

    /** The session [id] is over, for [end], if it is the one there is. Nothing said outlives it. */
    @Synchronized
    fun over(id: String, end: LiveSession.End) {
        val mine = current()?.takeIf { it.id == id } ?: return
        unbind()
        _session.value = mine.copy(state = LiveSession.State.OVER, end = end, said = emptyList())
    }

    /** [ended] is no more, and the session that was on it with it. */
    @Synchronized
    fun linkEnded(ended: PeerLink) {
        val mine = current() ?: return
        if (link !== ended) return
        if (!mine.outgoing && mine.state == LiveSession.State.ASKED) {
            // Only asked for, from there: as if it never was.
            unbind()
            _session.value = null
        } else {
            over(mine.id, LiveSession.End.LOST)
        }
    }

    /** What a contact says of a session, over [from]. */
    @Synchronized
    fun heard(from: PeerLink, frame: Frame) {
        val mine = current()
        when (frame) {
            is Frame.SessionAsk -> {
                if (frame.ttlMs !in LiveSession.TTLS) return
                // While another one is on, or asked for, this one is left without an answer: that
                // there is another is nobody's to know.
                if (mine != null || !often.allows(from.remote.id)) return
                bind(from)
                _session.value = LiveSession(from.remote.id, frame.id, outgoing = false, state = LiveSession.State.ASKED, ttlMs = frame.ttlMs)
                // Not taken in time: as if it never was.
                giveUpAfter(frame.id, ASK_MS + ASK_SLACK_MS) {
                    unbind()
                    _session.value = null
                }
            }

            is Frame.SessionJoin -> {
                if (mine == null || mine.id != frame.id || link !== from) return
                if (!mine.outgoing || mine.state != LiveSession.State.ASKED) return
                wait?.cancel()
                _session.value = mine.copy(state = LiveSession.State.OPEN)
                watch()
            }

            is Frame.SessionSay -> {
                if (mine == null || mine.id != frame.id || link !== from || mine.state != LiveSession.State.OPEN) return
                if (frame.text.isBlank() || mine.said.any { it.id == frame.msgId }) return
                val said = LiveSession.Said(frame.msgId, outgoing = false, text = frame.text, goesAt = now() + mine.ttlMs)
                _session.value = mine.copy(said = (mine.said + said).takeLast(LiveSession.MAX_SAID))
            }

            is Frame.SessionEnd -> {
                if (mine == null || mine.id != frame.id || link !== from) return
                when {
                    // Whoever asked gave up before an answer.
                    !mine.outgoing && mine.state == LiveSession.State.ASKED -> {
                        unbind()
                        _session.value = null
                    }
                    mine.state == LiveSession.State.ASKED ->
                        over(mine.id, if (frame.why == LiveSession.End.BUSY) LiveSession.End.BUSY else LiveSession.End.DECLINED)
                    else -> over(mine.id, LiveSession.End.CLOSED)
                }
            }

            else -> Unit
        }
    }

    companion object {
        /** How long whoever asks waits for the other to come in. */
        const val ASK_MS = 60_000L

        /** What whoever is asked waits on top of that, for the word that the other gave up. */
        const val ASK_SLACK_MS = 15_000L

        /** How often what was said is looked at, for what has had its time. */
        const val SWEEP_MS = 250L
    }
}
