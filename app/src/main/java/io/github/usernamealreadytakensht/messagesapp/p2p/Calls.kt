package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * A call with one contact, as this device knows it. There is one at most.
 *
 * @property outgoing made here, or received.
 * @property startedAt when the two started to hear each other, once they do.
 * @property code what both screens show once they do, see [CallCode]; null before.
 * @property end why it is over, once it is.
 */
data class Call(
    val peerId: String,
    val id: String,
    val outgoing: Boolean,
    val state: State,
    val startedAt: Long? = null,
    val code: String? = null,
    val end: End? = null,
) {
    enum class State {
        /** Asked, and no answer yet: it rings there, or here. */
        RINGING,

        /** Answered here, and the two do not hear each other yet. */
        ANSWERED,

        /** The two hear each other. */
        OPEN,
        OVER,
    }

    enum class End {
        HUNG_UP,
        DECLINED,

        /** Whoever was called was in another call. */
        BUSY,

        /** Made here, and nobody answered in time. */
        NO_ANSWER,

        /** Received here, and not answered before whoever called gave up. */
        MISSED,

        /** The link it was on went down. */
        LOST,

        /** No link to whoever was called could be opened. */
        UNREACHABLE,

        /** Whoever called said a number that is not the one it was bound to: see [CallCode]. */
        UNSAFE,
    }

    val isOver: Boolean get() = state == State.OVER
}

/**
 * What the two in a call can read to each other to know nobody sits between them.
 *
 * A call goes over a link that is encrypted for the two devices alone, and each proved who it
 * is when the link was made. What that does not rule out is that the identity taken for the
 * contact's was someone else's from the first day: whoever handed it over could have put its
 * own in its place, on both sides, and now sit in the middle of two links. Such a link has
 * two different handshakes, where a direct one has a single handshake that both ends know.
 *
 * So both ends show six digits made from the handshake of the link. Heard in the voice of the
 * contact, and the same on both screens: the link is one, and ends in their device.
 *
 * Six digits are few enough to be found by trying, for whoever gets to choose last what goes
 * in. Nobody does: each side adds a number of its own, and whoever calls is bound to its
 * number, by [commit], before it learns the other's. Someone in the middle has one try in a
 * million, and a failed try is heard.
 *
 * The handshake must be over before either number is said, too: whoever dials ends it, and
 * could otherwise end it again and again until the digits suit. So when a link is opened for
 * the call alone, see [CallDesk.Lines], both numbers wait for it.
 */
object CallCode {
    const val NONCE_BYTES = 32
    private const val COMMIT_PURPOSE = "MessagesApp call commit v1"
    private const val CODE_PURPOSE = "MessagesApp call code v1"
    private const val DIGITS = 1_000_000L

    fun nonce(random: SecureRandom): ByteArray = ByteArray(NONCE_BYTES).also(random::nextBytes)

    /** What binds whoever calls to [nonce] without saying it, for the call [callId]. */
    fun commit(nonce: ByteArray, callId: String): ByteArray =
        sha256(Keys.statement(COMMIT_PURPOSE, callId.toByteArray(Charsets.UTF_8), nonce))

    fun keeps(commit: ByteArray, nonce: ByteArray, callId: String): Boolean =
        nonce.size == NONCE_BYTES && MessageDigest.isEqual(commit, commit(nonce, callId))

    /**
     * The six digits, in two groups of three. [binding] is the handshake hash of the link the
     * call is on; [callerNonce] and [calleeNonce] what each side added.
     */
    fun of(binding: ByteArray, callId: String, callerNonce: ByteArray, calleeNonce: ByteArray): String {
        val hash = sha256(Keys.statement(CODE_PURPOSE, binding, callId.toByteArray(Charsets.UTF_8), callerNonce, calleeNonce))
        var number = 0L
        for (i in 0 until 8) number = (number shl 8) or (hash[i].toLong() and 0xff)
        val digits = java.lang.Long.remainderUnsigned(number, DIGITS).toString().padStart(6, '0')
        return "${digits.take(3)} ${digits.drop(3)}"
    }

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)
}

/**
 * The one call this device may be in: who asked, who answered, and when it is over.
 *
 * Once the two hear each other, a call lives on the link it is on and ends with it. A link
 * that takes the place of another has another handshake, and the code shown would no longer
 * speak of what carries the voices. Before that nothing was shown: a call that is only asked
 * for goes on over the link that took the place of the one it was asked on.
 *
 * Over Tor, once the answer is yes, whoever called opens a second link for the call alone, on
 * circuits nothing else is on: neither the voices nor how long they last show on those the
 * messages take. The whole call moves there. If it cannot be opened, the call goes on over
 * the link there is.
 *
 * @param ended told once a call that rang or was open is over, for a line in the conversation.
 */
internal class CallDesk(
    private val scope: CoroutineScope,
    private val now: () -> Long,
    private val lines: Lines? = null,
    tick: () -> Long = ::steadyMs,
    private val ended: (Call) -> Unit,
) {
    /** Links opened for one call and nothing else. */
    interface Lines {
        /** Opens one to [peerId] for the call [id]; null if it could not be. */
        suspend fun dial(peerId: String, id: String): PeerLink?

        /** From here on, what comes over [line] is to be given to [heard], and its end to [linkEnded]. */
        fun listen(line: PeerLink)
    }

    private val random = SecureRandom()
    private val often = Often(Often.MOST, Often.WINDOW_MS, tick)
    private val _call = MutableStateFlow<Call?>(null)

    /** The call that rings or is open, or the last one for as long as its end is shown. */
    val call: StateFlow<Call?> = _call.asStateFlow()

    /** What goes on behind [call] and is not shown. Guarded by the desk itself. */
    private class Live(
        val id: String,
        /** Null while the link is still being opened, for a call made here. */
        var link: PeerLink?,
        /** Ours, once chosen: at once for whoever calls, on answering for whoever is called. */
        var nonce: ByteArray?,
        /** What whoever called is bound to, when that is the other side. */
        val commit: ByteArray?,
        var wait: Job? = null,
        /** Yes was said here while the link was down: to be said as soon as the call is asked again. */
        var answered: Boolean = false,
        /** Whether the call is to have a link of its own. */
        var apart: Boolean = false,
    ) {
        /** That link, once it is there: it goes with the call. */
        var line: PeerLink? = null

        /** While it is being opened from here. */
        var dialing = false

        /**
         * What the microphone took and has yet to leave. A link that is slow for a moment
         * does not make the voice late for good: past a second of it, the oldest goes.
         */
        val outbox = Channel<Frame.CallSound>(OUTBOX_FRAMES, BufferOverflow.DROP_OLDEST)
        var pump: Job? = null
    }

    /** Told what the other side's microphone took, as it arrives, while a call is open. */
    @Volatile
    var onSound: ((List<ByteArray>) -> Unit)? = null

    /** Whether the two hear each other right now, [peerId] being the other. */
    fun talksWith(peerId: String): Boolean = _call.value?.let { it.peerId == peerId && it.state == Call.State.OPEN } == true

    /** Says [packets], what the microphone took, in the call that is open; lost if there is none. */
    @Synchronized
    fun say(packets: List<ByteArray>) {
        val mine = live ?: return
        if (_call.value?.state == Call.State.OPEN) mine.outbox.trySend(Frame.CallSound(packets))
    }

    /** Sends [first] if there is one, then what [say] hands over, in order, until the call is over. */
    private fun Live.pump(link: PeerLink, first: Frame?) {
        pump = scope.launch {
            try {
                first?.let { link.send(it) }
                for (sound in outbox) link.send(sound)
            } catch (_: IOException) {
                // The link is going down, and the call with it.
            }
        }
    }

    private var live: Live? = null

    private fun send(link: PeerLink, frame: Frame) {
        scope.launch {
            try {
                link.send(frame)
            } catch (_: IOException) {
                // The link is going down, and the call with it.
            }
        }
    }

    /** Gives up on the call [id] after [ms], if it is still as it was: [then] says how. */
    private fun Live.giveUpAfter(ms: Long, state: Call.State, then: () -> Unit) {
        wait?.cancel()
        wait = scope.launch {
            delay(ms)
            val still = synchronized(this@CallDesk) { live === this@giveUpAfter && _call.value?.state == state }
            if (still) then()
        }
    }

    /**
     * Starts a call to [peerId], whose link is yet to be found; false if there is a call already.
     * [ring] comes next, or [over] if no link could be opened.
     */
    @Synchronized
    fun reserve(peerId: String): String? {
        if (live != null) return null
        val id = UUID.randomUUID().toString()
        live = Live(id, link = null, nonce = CallCode.nonce(random), commit = null)
        _call.value = Call(peerId, id, outgoing = true, state = Call.State.RINGING)
        return id
    }

    /**
     * Asks over [link], for the call [id] that [reserve] started, if it was not given up since.
     * With [apart], a link of its own can be opened for it.
     */
    @Synchronized
    fun ring(id: String, link: PeerLink, apart: Boolean = false) {
        val mine = live?.takeIf { it.id == id && it.link == null } ?: return
        mine.link = link
        mine.apart = apart && lines != null
        send(link, Frame.CallRing(id, Keys.encode(CallCode.commit(mine.nonce!!, id)), mine.apart))
        mine.giveUpAfter(RING_MS, Call.State.RINGING) {
            send(link, Frame.CallEnd(id, Call.End.HUNG_UP))
            over(id, Call.End.NO_ANSWER)
        }
    }

    /** Says yes to the call that rings here, if it still is [id]: whichever it is when null. */
    @Synchronized
    fun answer(id: String? = null) {
        val mine = live?.takeIf { id == null || it.id == id } ?: return
        val call = _call.value?.takeIf { !it.outgoing && it.state == Call.State.RINGING } ?: return
        val link = mine.link
        if (link != null) return accept(mine, call, link)
        // Answered from here on, for whoever leaves or locks the app before it is asked again.
        mine.answered = true
        _call.value = call.copy(state = Call.State.ANSWERED)
        mine.giveUpAfter(REPLACED_MS, Call.State.ANSWERED) { over(mine.id, Call.End.LOST) }
    }

    private fun accept(mine: Live, call: Call, link: PeerLink) {
        _call.value = call.copy(state = Call.State.ANSWERED)
        if (mine.apart) {
            // Our number waits for the line, see [CallCode].
            send(link, Frame.CallLine(mine.id))
            mine.giveUpAfter(LINE_MS, Call.State.ANSWERED) { over(mine.id, Call.End.LOST) }
        } else {
            sayNumber(mine, link)
        }
    }

    /** Says yes over [link], the one the call will be on, with the number this side adds to the code. */
    private fun sayNumber(mine: Live, link: PeerLink) {
        val nonce = CallCode.nonce(random).also { mine.nonce = it }
        send(link, Frame.CallAccept(mine.id, Keys.encode(nonce)))
        mine.giveUpAfter(OPEN_MS, Call.State.ANSWERED) { over(mine.id, Call.End.LOST) }
    }

    /** Opens a link for the call [mine] made here, or has it go on over [link], the one there is. */
    private suspend fun openLine(mine: Live, peerId: String, link: PeerLink) {
        val line = lines?.dial(peerId, mine.id)
        val taken = synchronized(this) {
            if (live !== mine) return@synchronized false
            mine.dialing = false
            mine.giveUpAfter(OPEN_MS, Call.State.ANSWERED) { over(mine.id, Call.End.LOST) }
            if (line == null) {
                send(link, Frame.CallLine(mine.id))
                return@synchronized false
            }
            mine.link = line
            mine.line = line
            true
        }
        if (line != null) if (taken) lines.listen(line) else line.close()
    }

    /** The other side opened [line] for the call it names; false if that is not the one that waits for it. */
    @Synchronized
    fun lineOpened(line: PeerLink): Boolean {
        val mine = live?.takeIf { it.id == line.line && it.apart && it.line == null } ?: return false
        val call = _call.value ?: return false
        if (call.outgoing || call.state != Call.State.ANSWERED || call.peerId != line.remote.id) return false
        mine.link = line
        mine.line = line
        sayNumber(mine, line)
        return true
    }

    /** Ends the call there is at once, with nobody told. */
    @Synchronized
    fun drop() {
        val mine = live ?: return
        val line = mine.line
        over(mine.id, Call.End.LOST)
        line?.close()
    }

    /** The same if it is with [peerId], who is known here no more: not even how it ended is left. */
    @Synchronized
    fun forget(peerId: String) {
        if (_call.value?.peerId != peerId) return
        drop()
        _call.value = null
    }

    /** Ends the call there is, or says no to the one that rings. */
    @Synchronized
    fun hangUp() {
        val mine = live ?: return
        val call = _call.value ?: return
        val declined = !call.outgoing && call.state == Call.State.RINGING
        mine.link?.let { send(it, Frame.CallEnd(mine.id, if (declined) Call.End.DECLINED else Call.End.HUNG_UP)) }
        over(mine.id, if (declined) Call.End.DECLINED else Call.End.HUNG_UP)
    }

    /** Takes what [end] says off the screen: a call that is over shows until then, or until the next. */
    @Synchronized
    fun dismiss() {
        if (_call.value?.isOver == true) _call.value = null
    }

    /** The call [id] is over, for [end], if it is the one there is. */
    @Synchronized
    fun over(id: String, end: Call.End) {
        val mine = live?.takeIf { it.id == id } ?: return
        val call = _call.value ?: return
        mine.wait?.cancel()
        mine.pump?.cancel()
        mine.outbox.close()
        mine.nonce?.fill(0)
        live = null
        // Its own link goes with it, once the last word had time to leave.
        mine.line?.let { line ->
            scope.launch {
                try {
                    delay(LINGER_MS)
                } finally {
                    line.close()
                }
            }
        }
        val last = call.copy(state = Call.State.OVER, end = end)
        _call.value = last
        ended(last)
    }

    /**
     * [link] is no more: a call that was open on it is over. One that was only asked for here
     * is to be asked again, over the link that took its place if there is one: its id is
     * returned, for [ring] or [over].
     */
    @Synchronized
    fun linkEnded(link: PeerLink): String? {
        val mine = live?.takeIf { it.link === link } ?: return null
        val call = _call.value ?: return null
        if (call.state != Call.State.RINGING) {
            over(mine.id, Call.End.LOST)
            return null
        }
        mine.link = null
        if (call.outgoing) return mine.id
        // Asked for there: time for it to be asked again, or it is as if they had given up.
        mine.giveUpAfter(REPLACED_MS, Call.State.RINGING) { over(mine.id, Call.End.MISSED) }
        return null
    }

    /** What a contact says of a call, over [link]. */
    @Synchronized
    fun heard(link: PeerLink, frame: Frame) {
        val peerId = link.remote.id
        val mine = live
        val call = _call.value
        when (frame) {
            is Frame.CallRing -> {
                val commit = Keys.decode(frame.commit)?.takeIf { it.size == COMMIT_BYTES } ?: return
                if (mine != null) {
                    if (mine.id != frame.id) {
                        if (!often.allows(peerId)) return
                        // While another call is on: this one cannot be taken.
                        send(link, Frame.CallEnd(frame.id, Call.End.BUSY))
                        ended(Call(peerId, frame.id, outgoing = false, state = Call.State.OVER, end = Call.End.MISSED))
                    } else if (call != null && !call.outgoing && (call.state == Call.State.RINGING || mine.answered) &&
                        call.peerId == peerId && mine.link !== link && MessageDigest.isEqual(mine.commit, commit)
                    ) {
                        // Asked again over the link that took the place of the first: it goes on there.
                        mine.link = link
                        mine.apart = frame.line && lines != null
                        mine.giveUpAfter(RING_MS + RING_SLACK_MS, Call.State.RINGING) { over(frame.id, Call.End.MISSED) }
                        if (mine.answered) {
                            mine.answered = false
                            accept(mine, call, link)
                        }
                    }
                    return
                }
                if (!often.allows(peerId)) return
                val next = Live(frame.id, link, nonce = null, commit = commit, apart = frame.line && lines != null)
                live = next
                _call.value = Call(peerId, frame.id, outgoing = false, state = Call.State.RINGING)
                next.giveUpAfter(RING_MS + RING_SLACK_MS, Call.State.RINGING) { over(frame.id, Call.End.MISSED) }
            }

            is Frame.CallLine -> {
                if (mine == null || call == null || mine.id != frame.id || mine.link !== link || !mine.apart) return
                if (call.outgoing && call.state == Call.State.RINGING) {
                    mine.wait?.cancel()
                    mine.dialing = true
                    _call.value = call.copy(state = Call.State.ANSWERED)
                    scope.launch { openLine(mine, call.peerId, link) }
                } else if (!call.outgoing && call.state == Call.State.ANSWERED && mine.line == null) {
                    // It could not be opened from there. Once only: our number is said once.
                    mine.apart = false
                    sayNumber(mine, link)
                }
            }

            is Frame.CallAccept -> {
                if (mine == null || call == null || mine.id != frame.id || mine.link !== link || mine.dialing) return
                // Said at once by a version that opens no line, or over the line that was opened.
                if (!call.outgoing || (call.state != Call.State.RINGING && call.state != Call.State.ANSWERED)) return
                val theirs = Keys.decode(frame.nonce)?.takeIf { it.size == CallCode.NONCE_BYTES }
                if (theirs == null) {
                    send(link, Frame.CallEnd(frame.id, Call.End.HUNG_UP))
                    over(frame.id, Call.End.UNSAFE)
                    return
                }
                val nonce = mine.nonce!!
                mine.wait?.cancel()
                _call.value = call.copy(
                    state = Call.State.OPEN, startedAt = now(),
                    code = CallCode.of(link.binding, frame.id, callerNonce = nonce, calleeNonce = theirs),
                )
                // Only now, once theirs is known, is ours said: see [CallCode]. Voices come after.
                mine.pump(link, Frame.CallOpen(frame.id, Keys.encode(nonce)))
            }

            is Frame.CallOpen -> {
                if (mine == null || call == null || mine.id != frame.id || mine.link !== link) return
                if (call.outgoing || call.state != Call.State.ANSWERED) return
                val theirs = Keys.decode(frame.nonce)
                if (theirs == null || !CallCode.keeps(mine.commit!!, theirs, frame.id)) {
                    // Not the number it was bound to: someone is choosing what the code says.
                    send(link, Frame.CallEnd(frame.id, Call.End.HUNG_UP))
                    over(frame.id, Call.End.UNSAFE)
                    return
                }
                mine.wait?.cancel()
                _call.value = call.copy(
                    state = Call.State.OPEN, startedAt = now(),
                    code = CallCode.of(link.binding, frame.id, callerNonce = theirs, calleeNonce = mine.nonce!!),
                )
                mine.pump(link, null)
            }

            // Only in a call that is open, and over the link it is on.
            is Frame.CallSound -> if (mine != null && mine.link === link && call?.state == Call.State.OPEN) onSound?.invoke(frame.packets)

            is Frame.CallEnd -> {
                if (mine == null || call == null || mine.id != frame.id || mine.link !== link) return
                val end = when {
                    frame.why == Call.End.BUSY || frame.why == Call.End.DECLINED -> if (call.outgoing) frame.why else Call.End.HUNG_UP
                    // Whoever called gave up before an answer.
                    !call.outgoing && call.state == Call.State.RINGING -> Call.End.MISSED
                    else -> Call.End.HUNG_UP
                }
                over(frame.id, end)
            }

            else -> Unit
        }
    }

    companion object {
        /** How long a call rings before whoever made it gives up. */
        const val RING_MS = 45_000L

        /** What whoever is called waits on top of that, for the word that the caller gave up. */
        const val RING_SLACK_MS = 15_000L

        /** How long whoever answered waits to hear that the call is open. */
        const val OPEN_MS = 20_000L

        /** How long whoever answered waits for a link of the call's own, or for word that there is none. */
        const val LINE_MS = 50_000L

        /** How long that link outlives the call, for the last word to leave. */
        const val LINGER_MS = 2_000L

        /** How long a call asked for over a link that went down waits to be asked again over the next. */
        const val REPLACED_MS = 5_000L

        /** How many frames of sound wait for a slow link before the oldest is let go: about a second. */
        private const val OUTBOX_FRAMES = 12

        /** How often a file that waits for a call to be over looks again. */
        const val PAUSE_MS = 500L
        private const val COMMIT_BYTES = 32
    }
}
