package io.github.usernamealreadytakensht.messagesapp.p2p

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ContactLinkTest {
    private val id = Keys.fingerprint(Keys.generate().publicKey)

    @Test
    fun `a link survives a QR code, name and all`() {
        val link = ContactLink(id, "Éloïse & Cie ?")
        assertEquals(link, ContactLink.parse(link.toString()))
        assertEquals(ContactLink(id), ContactLink.parse(ContactLink(id).toString()))
    }

    @Test
    fun `a link carries the onion address, and drops one that is not an address`() {
        val onion = "abcdefghijklmnopqrstuvwxyz234567abcdefghijklmnopqrstuvwx"
        val link = ContactLink(id, "Bob", onion)
        assertEquals(link, ContactLink.parse(link.toString()))
        assertEquals(ContactLink(id, onion = onion), ContactLink.parse("messagesapp:$id?o=${onion.uppercase()}"))
        assertEquals(ContactLink(id, "Bob"), ContactLink.parse("messagesapp:$id?n=Bob&o=example.com"))
    }

    @Test
    fun `an id typed by hand is accepted with spaces and capitals`() {
        val typed = "  " + id.uppercase().chunked(4).joinToString(" ") + "\n"
        assertEquals(ContactLink(id), ContactLink.parse(typed))
    }

    @Test
    fun `anything without a valid id is refused`() {
        assertNull(ContactLink.parse(""))
        assertNull(ContactLink.parse("https://example.com"))
        assertNull(ContactLink.parse("messagesapp:pas-un-id?n=Bob"))
        assertNull(ContactLink.parse(id.dropLast(1)))
        assertNull(ContactLink.parse("messagesapp:$id".replace(id, id.dropLast(1) + "z")))
        assertEquals(ContactLink(id), ContactLink.parse("messagesapp:$id?n=%"))
    }
}
