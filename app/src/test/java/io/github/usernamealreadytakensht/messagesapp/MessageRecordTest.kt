package io.github.usernamealreadytakensht.messagesapp

import io.github.usernamealreadytakensht.messagesapp.p2p.ChatMessage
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
    fun `what is not a message is refused`() {
        for (record in listOf("", "{}", "[]", "not json", """{"p":"a","i":"b","o":true,"x":"t","t":1,"s":"NO_SUCH_STATUS"}""")) {
            assertTrue(record, runCatching { MessageRecord.decode(record) }.isFailure)
        }
    }
}
