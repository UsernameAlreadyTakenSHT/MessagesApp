package io.github.usernamealreadytakensht.messagesapp.p2p

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NamesTest {
    @Test
    fun `names that read the same are alike, however they are typed`() {
        assertTrue(Names.alike("Alice", "alice"))
        assertTrue(Names.alike("Alice Martin", " alice  martin "))
        // Letters of another width are the same letters to the eye.
        assertTrue(Names.alike("Alice", "\uFF21lice"))
        assertFalse(Names.alike("Alice", "Alicia"))
        assertFalse(Names.alike("", " "))
    }

    @Test
    fun `someone who goes by the name of a contact is told from them`() {
        val alice = PeerInfo("a".repeat(64), "Alice", isContact = true)
        val bob = PeerInfo("b".repeat(64), "Robert", isContact = true, nickname = "Bob")
        val seen = PeerInfo("c".repeat(64), "Carol")
        val peers = listOf(alice, bob, seen)

        assertEquals(alice, Names.namesake(peers, PeerInfo("d".repeat(64), "ALICE", isRequest = true)))
        // The name the user gave a contact is the one they would be fooled by.
        assertEquals(bob, Names.namesake(peers, PeerInfo("d".repeat(64), "bob", isRequest = true)))
        // Not oneself, and not someone who is no contact.
        assertNull(Names.namesake(peers, alice))
        assertNull(Names.namesake(peers, PeerInfo("d".repeat(64), "Carol", isRequest = true)))
        assertNull(Names.namesake(peers, PeerInfo("d".repeat(64), "Dave", isRequest = true)))
    }
}
