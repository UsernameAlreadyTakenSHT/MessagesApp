package io.github.usernamealreadytakensht.messagesapp.p2p

import org.junit.Assert.assertEquals
import org.junit.Test

class WireTest {
    private fun text(extra: String) = Wire.decode("""{"t":"text","id":"a","text":"b","ts":1$extra}""".toByteArray()) as Frame.Text

    @Test
    fun `a timer from a peer is brought within what makes sense`() {
        assertEquals(null, text("").timer)
        assertEquals(null, text(""","ttl":0""").timer)
        assertEquals(null, text(""","ttl":-5,"ttl_seen":0""").timer)
        assertEquals(MessageTimer(MessageTimer.MIN_MS), text(""","ttl":1""").timer)
        assertEquals(MessageTimer(seenMs = MessageTimer.MAX_MS), text(""","ttl_seen":9223372036854775807""").timer)
        assertEquals(MessageTimer(300_000), text(""","ttl":300000,"ttl_seen":0""").timer)
        // The two clocks are apart: each has its own time, and a wrong one leaves the other be.
        assertEquals(MessageTimer(604_800_000, 300_000), text(""","ttl":604800000,"ttl_seen":300000""").timer)
        assertEquals(MessageTimer(seenMs = MessageTimer.MIN_MS), text(""","ttl":-1,"ttl_seen":5""").timer)
    }

    @Test
    fun `no timer is said as a time of zero`() {
        val off = Wire.decode(Wire.encode(Frame.Timer(null, 42))) as Frame.Timer
        assertEquals(Frame.Timer(null, 42), off)
    }

    @Test
    fun `a timer says each of its two clocks`() {
        for (timer in listOf(MessageTimer(60_000), MessageTimer(seenMs = 30_000), MessageTimer(604_800_000, 300_000))) {
            assertEquals(Frame.Timer(timer, 7), Wire.decode(Wire.encode(Frame.Timer(timer, 7))))
            assertEquals(Frame.Text("m", "x", 1, timer), Wire.decode(Wire.encode(Frame.Text("m", "x", 1, timer))))
        }
    }
}
