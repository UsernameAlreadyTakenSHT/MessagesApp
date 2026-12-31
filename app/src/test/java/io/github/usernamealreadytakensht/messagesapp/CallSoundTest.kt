package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.Frame
import io.github.usernamealreadytakensht.messagesapp.p2p.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.concurrent.thread

class CallSoundTest {
    @Test
    fun `packets of sound leave a few at a time, and never more than one round size of the link`() {
        var time = 0L
        val sent = ArrayList<List<ByteArray>>()
        val bundler = SoundBundler(clock = { time }, out = { sent += it })

        // Four of a voice at its usual rate: one frame, when the fourth is there.
        repeat(3) { bundler.add(ByteArray(40)) }
        assertTrue(sent.isEmpty())
        bundler.add(ByteArray(40))
        assertEquals(listOf(4), sent.map { it.size })

        // Larger ones go before they would spill over what a record of the link holds.
        sent.clear()
        repeat(4) { bundler.add(ByteArray(100)) }
        assertEquals(listOf(2), sent.map { it.size })
        bundler.flush()
        for (frame in sent) assertTrue(Wire.encode(Frame.CallSound(frame)).size <= SoundBundler.ROOM_BYTES + 1)

        // A packet that comes long after the first of its frame does not make it wait more.
        sent.clear()
        bundler.add(ByteArray(40))
        time += 200
        bundler.add(ByteArray(40))
        assertEquals(listOf(2), sent.map { it.size })

        // Nothing, and what no frame could carry, is no sound.
        sent.clear()
        bundler.add(ByteArray(0))
        bundler.add(ByteArray(Wire.MAX_SOUND_BYTES + 1))
        bundler.flush()
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `sound gathers a little before it is played, and again each time there was none left`() {
        val queue = SoundQueue(start = 3, most = 10)
        fun packet(n: Int) = byteArrayOf(n.toByte())
        queue.put(listOf(packet(1), packet(2)))
        // Not enough yet: silence.
        assertNull(queue.take(10))
        queue.put(listOf(packet(3)))
        assertEquals(listOf(1, 2, 3), List(3) { queue.take(10)!![0].toInt() })
        // Ran dry: one alone does not start it again.
        assertNull(queue.take(10))
        queue.put(listOf(packet(4)))
        assertNull(queue.take(10))
        queue.put(listOf(packet(5), packet(6)))
        assertEquals(4, queue.take(10)!![0].toInt())
    }

    @Test
    fun `sound that was held back and comes all at once is not played late`() {
        val queue = SoundQueue(start = 3, most = 10)
        queue.put(List(25) { byteArrayOf(it.toByte()) })
        // Only the latest are kept: what is heard is what was just said.
        assertEquals(listOf(22, 23, 24), List(3) { queue.take(10)!![0].toInt() })
        assertNull(queue.take(10))
    }

    @Test
    fun `whoever waits for sound is let go when there will be none`() {
        val queue = SoundQueue()
        var taken: ByteArray? = byteArrayOf(1)
        val waiting = thread { taken = queue.take(30_000) }
        Thread.sleep(100)
        queue.close()
        waiting.join(5_000)
        assertTrue(!waiting.isAlive)
        assertNull(taken)
        queue.put(listOf(byteArrayOf(1)))
        assertNull(queue.take(10))
    }
}
