package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.Wire
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Gathers the packets the microphone makes into what goes over the link at once.
 *
 * A link pads what it carries to a round size, so that its size says nothing: a packet alone
 * would travel mostly as padding. A few together fill one such round size, and all of them
 * look the same from outside, whether someone speaks or not.
 *
 * @param most how many packets go together at most.
 * @param maxMs how long the first of them waits for the others.
 * @param room how many bytes of sound fit in one round size of the link.
 */
internal class SoundBundler(
    private val most: Int = 4,
    private val maxMs: Long = 80,
    private val room: Int = ROOM_BYTES,
    private val clock: () -> Long,
    private val out: (List<ByteArray>) -> Unit,
) {
    private var pending = ArrayList<ByteArray>()
    private var bytes = 0
    private var since = 0L

    fun add(packet: ByteArray) {
        if (packet.isEmpty() || packet.size > Wire.MAX_SOUND_BYTES) return
        // One more would spill over: what waits leaves first.
        if (pending.isNotEmpty() && bytes + packet.size + LENGTH_BYTES > room) flush()
        if (pending.isEmpty()) since = clock()
        pending += packet
        bytes += packet.size + LENGTH_BYTES
        if (pending.size >= most || clock() - since >= maxMs) flush()
    }

    fun flush() {
        if (pending.isEmpty()) return
        out(pending)
        pending = ArrayList()
        bytes = 0
    }

    companion object {
        private const val LENGTH_BYTES = 2

        /** What a record of the link holds, less what says it is a record, and that it is sound. */
        const val ROOM_BYTES = 256 - 3 - 1
    }
}

/**
 * The packets of sound that arrived and wait to be played.
 *
 * What comes through Tor comes in bursts: nothing for a moment, then all of it at once.
 * Played as it comes, a voice would stop and start all the time. So a little is let to gather
 * before any of it is played, again each time there was none left; and when too much has
 * gathered, the oldest goes, so that what is heard never falls far behind what was said.
 *
 * @param start how many packets gather before the first is played.
 * @param most how many wait at most; past that, only the latest [start] are kept.
 */
internal class SoundQueue(private val start: Int = 15, private val most: Int = 100) {
    private val lock = ReentrantLock()
    private val arrived = lock.newCondition()
    private val packets = ArrayDeque<ByteArray>()
    private var gathering = true
    private var closed = false

    fun put(more: List<ByteArray>) = lock.withLock {
        if (closed) return@withLock
        packets.addAll(more)
        if (packets.size > most) repeat(packets.size - start) { packets.removeFirst() }
        arrived.signalAll()
    }

    /** The next packet to play, waited for up to [waitMs]; null when there is none to play yet. */
    fun take(waitMs: Long): ByteArray? = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(waitMs)
        while (!closed && left > 0 && (if (gathering) packets.size < start else packets.isEmpty())) {
            left = arrived.awaitNanos(left)
        }
        if (closed) return@withLock null
        if (gathering && packets.size < start) return@withLock null
        gathering = false
        packets.removeFirstOrNull() ?: run {
            // Ran dry: a little gathers again before the voice goes on.
            gathering = true
            null
        }
    }

    /** Nothing more comes or is wanted: whoever waits is let go. */
    fun close() = lock.withLock {
        closed = true
        packets.clear()
        arrived.signalAll()
    }
}
