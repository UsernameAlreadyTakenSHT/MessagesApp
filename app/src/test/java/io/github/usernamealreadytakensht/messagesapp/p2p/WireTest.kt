package io.github.usernamealreadytakensht.messagesapp.p2p

import org.junit.Assert.assertEquals
import org.junit.Test

class WireTest {
    private fun text(extra: String) = Wire.decode("""{"t":"text","id":"a","text":"b","ts":1$extra}""".toByteArray()) as Frame.Text

    @Test
    fun `a timer from a peer is brought within what makes sense`() {
        assertEquals(null, text("").timer)
        assertEquals(null, text(""","ttl":0""").timer)
        assertEquals(null, text(""","ttl":-5,"seen":true""").timer)
        assertEquals(MessageTimer(MessageTimer.MIN_MS), text(""","ttl":1""").timer)
        assertEquals(MessageTimer(MessageTimer.MAX_MS, afterSeen = true), text(""","ttl":9223372036854775807,"seen":true""").timer)
        assertEquals(MessageTimer(300_000), text(""","ttl":300000,"seen":false""").timer)
    }

    @Test
    fun `no timer is said as a time of zero`() {
        val off = Wire.decode(Wire.encode(Frame.Timer(null, 42))) as Frame.Timer
        assertEquals(Frame.Timer(null, 42), off)
    }
}
