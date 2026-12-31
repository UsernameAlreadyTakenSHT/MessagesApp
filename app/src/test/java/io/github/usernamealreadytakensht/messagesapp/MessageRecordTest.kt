package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.Call
import io.github.usernamealreadytakensht.messagesapp.p2p.CallNote
import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
import io.github.usernamealreadytakensht.messagesapp.p2p.Attachment
import io.github.usernamealreadytakensht.messagesapp.p2p.Capture
import io.github.usernamealreadytakensht.messagesapp.p2p.Once
import io.github.usernamealreadytakensht.messagesapp.p2p.Reply
import io.github.usernamealreadytakensht.messagesapp.p2p.MessageTimer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageRecordTest {
    private fun message(text: String, encrypted: Boolean?, status: ChatMessage.Status, outgoing: Boolean) = ChatMessage(
        id = "3f0c2a1e-0000-4000-8000-000000000001",
        peerId = "a".repeat(64),
        text = text,
        timestamp = 1_766_500_000_123,
        outgoing = outgoing,
        status = status,
        encrypted = encrypted,
    )

    @Test
    fun `a message written down reads back the same, whatever it holds`() {
        for (text in listOf("", "bonjour", "é€😀 \"quoted\" \\ and\nlines\u0000", "x".repeat(50_000))) {
            for (encrypted in listOf(true, false, null)) {
                for (status in ChatMessage.Status.entries) {
                    for (outgoing in listOf(true, false)) {
                        val message = message(text, encrypted, status, outgoing)
                        assertEquals(message, MessageRecord.decode(MessageRecord.encode(message)))
                    }
                }
            }
        }
    }

    @Test
    fun `a message to look at once and the message it answers are written down`() {
        val base = message("secret", true, ChatMessage.Status.RECEIVED, outgoing = false)
        for (message in listOf(
            base.copy(once = Once()),
            base.copy(once = Once(10_000, opened = true)),
            base.copy(reply = Reply("another", outgoing = true)),
            base.copy(once = Once(5_000), reply = Reply("another", outgoing = false)),
        )) {
            assertEquals(message, MessageRecord.decode(MessageRecord.encode(message)))
        }
    }

    @Test
    fun `what was put on a message is written down, and whether the peer knows`() {
        val base = message("hello", true, ChatMessage.Status.RECEIVED, outgoing = false)
        for (message in listOf(
            base.copy(reaction = "\uD83D\uDC4D", reactionOwed = true),
            base.copy(peerReaction = "\u2764\uFE0F"),
            base.copy(reaction = "\uD83D\uDE02", peerReaction = "\uD83D\uDE02"),
            base.copy(reactionOwed = true),
        )) {
            assertEquals(message, MessageRecord.decode(MessageRecord.encode(message)))
        }
    }

    @Test
    fun `a change of timer, and a message that was changed, are written down`() {
        val base = message("hello", true, ChatMessage.Status.DELIVERED, outgoing = true)
        for (message in listOf(
            base.copy(text = "", timerNote = true, timer = MessageTimer(60_000, 5_000), encrypted = null),
            base.copy(text = "", timerNote = true, encrypted = null),
            base.copy(text = "", encrypted = null, call = CallNote(Call.End.HUNG_UP, 65_000)),
            base.copy(text = "", encrypted = null, outgoing = false, seen = false, call = CallNote(Call.End.MISSED)),
            base.copy(edited = true),
            base.copy(unedited = "helo"),
            base.copy(edited = true, unedited = ""),
            base.copy(text = "", deleted = true),
            base.copy(peerId = "g:3f0c2a1e-0000-4000-8000-000000000001", waiting = setOf("b".repeat(64), "c".repeat(64))),
            base.copy(peerId = "g:3f0c2a1e-0000-4000-8000-000000000001", outgoing = false, author = "b".repeat(64)),
            base.copy(
                peerId = "g:3f0c2a1e-0000-4000-8000-000000000001", outgoing = false, author = "b".repeat(64), reaction = "\uD83D\uDC4D",
                reactions = mapOf("c".repeat(64) to "\u2764"), reactionWaiting = setOf("b".repeat(64)), reactedAt = 1_766_500_000_123,
                edited = true, editWaiting = setOf("c".repeat(64)),
            ),
        )) {
            assertEquals(message, MessageRecord.decode(MessageRecord.encode(message)))
        }
    }

    @Test
    fun `that a screen was captured is written down`() {
        for (what in Capture.entries) {
            val message = message("", true, ChatMessage.Status.RECEIVED, outgoing = false).copy(capture = what)
            assertEquals(message, MessageRecord.decode(MessageRecord.encode(message)))
        }
    }

    @Test
    fun `what a message carries is written down with it, and where it is kept`() {
        val attachment = Attachment(
            Attachment.Kind.VIDEO, 1_234_567, "c2hhMjU2", durationMs = 12_000, width = 640, height = 480,
            file = "0123456789abcdef0123456789abcdef", key = "a2V5",
        )
        val file = Attachment(Attachment.Kind.FILE, 9, "h", file = "f", key = "k", name = "notes.pdf", imported = true)
        for (carried in listOf(attachment, Attachment(Attachment.Kind.AUDIO, 1, "h", file = "f", key = "k"), file, attachment.copy(imported = true))) {
            val message = message("", true, ChatMessage.Status.RECEIVED, outgoing = false).copy(attachment = carried)
            assertEquals(message, MessageRecord.decode(MessageRecord.encode(message)))
        }
    }

    @Test
    fun `when a message goes and whether it was seen are written down with it`() {
        val plain = message("bonjour", true, ChatMessage.Status.RECEIVED, outgoing = false)
        for (timer in listOf(null, MessageTimer(30_000), MessageTimer(seenMs = 604_800_000), MessageTimer(86_400_000, 300_000))) {
            for (expiresAt in listOf(null, 1_766_500_030_123)) {
                for (seen in listOf(true, false)) {
                    val message = plain.copy(timer = timer, expiresAt = expiresAt, seen = seen)
                    assertEquals(message, MessageRecord.decode(MessageRecord.encode(message)))
                }
            }
        }
        // Written when a timer was one time and what started it.
        val single = """{"p":"a","i":"b","o":false,"x":"t","t":1,"s":"RECEIVED","e":true,"l":60000,"a":true}"""
        assertEquals(MessageTimer(seenMs = 60_000), MessageRecord.decode(single).timer)
        assertEquals(MessageTimer(60_000), MessageRecord.decode(single.replace("true}", "false}")).timer)
        // Written by a version that knew none of this: a message that stays, and was seen.
        val old = MessageRecord.decode("""{"p":"a","i":"b","o":false,"x":"t","t":1,"s":"RECEIVED","e":true}""")
        assertEquals(null, old.timer)
        assertEquals(null, old.expiresAt)
        assertTrue(old.seen)
    }

    @Test
    fun `what is not a message is refused`() {
        for (record in listOf("", "{}", "[]", "not json", """{"p":"a","i":"b","o":true,"x":"t","t":1,"s":"NO_SUCH_STATUS"}""")) {
            assertTrue(record, runCatching { MessageRecord.decode(record) }.isFailure)
        }
    }
}
