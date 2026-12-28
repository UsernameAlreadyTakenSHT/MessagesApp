package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class SuccessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nodes = CopyOnWriteArrayList<P2pNode>()
    private val servers = CopyOnWriteArrayList<ServerSocket>()

    private fun node(name: String, signer: Signer = Keys.generate()) = P2pNode(signer, name, scope).also { nodes += it }

    @After
    fun tearDown(): Unit = runBlocking {
        servers.forEach { it.close() }
        nodes.forEach { it.stop() }
        scope.cancel()
    }

    private fun routeTo(node: P2pNode) = TcpRoute(Endpoint("127.0.0.1", node.start()), Transport.LAN)

    private suspend fun befriend(one: P2pNode, other: P2pNode) {
        one.addContact(other.id)
        other.addContact(one.id)
        one.onPeerDiscovered(other.id, "other", routeTo(other))
        other.onPeerDiscovered(one.id, "one", routeTo(one))
        one.connectTo(other.id)
        withTimeout(5_000) { one.peers.first { it[other.id]?.state == LinkState.CONNECTED } }
        withTimeout(5_000) { other.peers.first { it[one.id]?.state == LinkState.CONNECTED } }
    }

    /** The profile of [old] as it is on the device it moved to: another key, and the proof. */
    private fun moved(old: Signer, name: String, vararg untold: String, doors: Set<String> = emptySet()): P2pNode {
        val key = Keys.generate()
        val step = Succession.claim(Succession.ticket(old), key.publicKey)!!
        return node(name, key).also { it.restoreSuccession(JSONArray().put(step), untold.toSet(), doors) }
    }

    /** As Tor does on a phone: a way into [node] that is not the one found nearby. */
    private fun door(node: P2pNode, expected: String? = null, member: Boolean = false, name: String? = null): Route {
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        servers += server
        thread(isDaemon = true) {
            while (true) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    return@thread
                }
                scope.launch { node.accept(SocketDuplex(socket), Transport.TOR, expected = expected, member = member, door = name) }
            }
        }
        return TcpRoute(Endpoint("127.0.0.1", server.localPort), Transport.TOR)
    }

    private suspend fun P2pNode.awaitTexts(peerId: String, texts: List<String>) = withTimeout(5_000) {
        messages.first { all -> all[peerId].orEmpty().filterNot { it.isLine }.map { it.text } == texts }[peerId].orEmpty()
    }

    @Test
    fun `a ticket used for a key proves that key comes after, and no other`() {
        val old = Keys.generate()
        val new = Keys.generate()
        val other = Keys.generate()
        val ticket = Succession.ticket(old)
        val step = Succession.claim(ticket, new.publicKey)!!
        assertFalse("the key of the ticket stays behind", step.has("secret"))

        val chain = JSONArray().put(step)
        assertEquals(listOf(Keys.fingerprint(old.publicKey)), Succession.verify(chain, new.publicKey))
        assertEquals(emptyList<String>(), Succession.verify(chain, other.publicKey))
        assertEquals(emptyList<String>(), Succession.verify(JSONArray(), new.publicKey))

        // Someone else's word that the old key hands over is no word of the old key.
        val forged = Succession.ticket(other).put("key", Keys.encode(old.publicKey))
        assertNull(Succession.claim(forged, new.publicKey))
        val stolen = JSONArray().put(org.json.JSONObject(step.toString()).put("via", Succession.ticket(other).getString("via")))
        assertEquals(emptyList<String>(), Succession.verify(stolen, new.publicKey))
    }

    @Test
    fun `a profile that moved twice shows both moves, in order`() {
        val first = Keys.generate()
        val second = Keys.generate()
        val third = Keys.generate()
        val one = Succession.claim(Succession.ticket(first), second.publicKey)!!
        val two = Succession.claim(Succession.ticket(second), third.publicKey)!!

        val chain = Succession.extend(JSONArray().put(one), two)
        assertEquals(
            listOf(Keys.fingerprint(first.publicKey), Keys.fingerprint(second.publicKey)),
            Succession.verify(chain, third.publicKey),
        )
        assertEquals(emptyList<String>(), Succession.verify(JSONArray().put(two).put(one), third.publicKey))
        // The first move alone does not lead to the third key.
        assertEquals(emptyList<String>(), Succession.verify(JSONArray().put(one), third.publicKey))

        var long = JSONArray()
        repeat(Succession.MAX_STEPS + 2) { long = Succession.extend(long, one) }
        assertEquals(Succession.MAX_STEPS, long.length())
    }

    @Test
    fun `a contact follows a profile to the device it moved to`() = runBlocking {
        val alice = node("Alice")
        val key = Keys.generate()
        val before = node("Bob", key)
        befriend(alice, before)
        before.post(alice.id, "from the old phone")
        alice.awaitTexts(before.id, listOf("from the old phone"))
        alice.setNickname(before.id, "Bobby")
        alice.setVerified(before.id, true)
        before.stop()
        withTimeout(5_000) { alice.peers.first { it[before.id]?.state != LinkState.CONNECTED } }

        val after = moved(key, "Bob", alice.id)
        after.addContact(alice.id)
        after.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        after.connectTo(alice.id)
        withTimeout(5_000) { alice.peers.first { it[after.id]?.state == LinkState.CONNECTED } }

        val peer = alice.peers.value.getValue(after.id)
        assertTrue(peer.isContact)
        assertFalse(peer.isRequest)
        assertTrue(peer.isVerified)
        assertEquals("Bobby", peer.nickname)
        assertNull(alice.peers.value[before.id])
        assertNull(alice.messages.value[before.id])
        val kept = alice.messages.value.getValue(after.id)
        assertEquals(listOf("from the old phone"), kept.filterNot { it.isLine }.map { it.text })
        assertEquals("one line says that it moved", 1, kept.count { it.movedNote })
        assertTrue(kept.all { it.peerId == after.id })

        // Once the contact took it, the proof is shown to it no more.
        withTimeout(5_000) { after.untold.first { it.isEmpty() } }

        after.post(alice.id, "from the new phone")
        alice.awaitTexts(after.id, listOf("from the old phone", "from the new phone"))
        alice.post(after.id, "welcome back")
        after.awaitTexts(alice.id, listOf("from the new phone", "welcome back"))
        Unit
    }

    @Test
    fun `the way kept for a contact lets in the device it moved to, and nobody else`() = runBlocking {
        val alice = node("Alice")
        val key = Keys.generate()
        val oldId = Keys.fingerprint(key.publicKey)
        alice.addContact(oldId, "Bob")
        // As Tor does on a phone: an address that only this contact was given.
        val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        servers += server
        thread(isDaemon = true) {
            while (true) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    return@thread
                }
                scope.launch { alice.accept(SocketDuplex(socket), Transport.TOR, expected = oldId) }
            }
        }
        val door = TcpRoute(Endpoint("127.0.0.1", server.localPort), Transport.TOR)

        val stranger = node("Mallory")
        try {
            stranger.connect(door, expected = alice.id)
        } catch (_: IOException) {
            // Turned away before or after it thought it was in.
        }
        delay(300)
        assertNull(alice.peers.value[stranger.id])
        assertTrue(alice.peers.value.getValue(oldId).isContact)

        val after = moved(key, "Bob", alice.id)
        after.addContact(alice.id)
        after.connect(door, expected = alice.id)
        withTimeout(5_000) { alice.peers.first { it[after.id]?.state == LinkState.CONNECTED } }
        assertTrue(alice.peers.value.getValue(after.id).isContact)
        assertNull(alice.peers.value[oldId])
    }

    @Test
    fun `a link given out before the move still leads to the profile, and one made since says nothing of before`() = runBlocking {
        val key = Keys.generate()
        val oldId = Keys.fingerprint(key.publicKey)
        val after = moved(key, "Bob", doors = setOf("invite"))
        val old = door(after, name = "invite")
        val since = door(after, name = "once_since")

        // Carol holds a code printed before Bob changed phones: it names the key of before.
        val carol = node("Carol")
        carol.addContact(oldId, "Bob")
        try {
            carol.connect(since, expected = oldId)
            org.junit.Assert.fail("nothing there says it comes after the key expected")
        } catch (_: IOException) {
        }
        assertTrue(carol.peers.value.getValue(oldId).isContact)

        carol.connect(old, expected = oldId)
        withTimeout(5_000) { carol.peers.first { it[after.id]?.state == LinkState.CONNECTED } }
        assertTrue(carol.peers.value.getValue(after.id).isContact)
        assertNull(carol.peers.value[oldId])

        // Made anew, the link is as any made since.
        carol.stop()
        after.closeMovedDoor("invite")
        val dave = node("Dave")
        dave.addContact(oldId, "Bob")
        try {
            dave.connect(old, expected = oldId)
            org.junit.Assert.fail("the proof is no longer shown there")
        } catch (_: IOException) {
        }
    }

    @Test
    fun `someone of a group who is no contact follows the one that moved as well`() = runBlocking {
        val alice = node("Alice")
        val key = Keys.generate()
        val before = node("Bob", key)
        val carol = node("Carol")
        befriend(alice, before)
        befriend(alice, carol)
        val groupId = alice.createGroup("Three", listOf(before.id, carol.id))!!
        withTimeout(5_000) { before.groups.first { it[groupId] != null } }
        withTimeout(5_000) { carol.groups.first { it[groupId] != null } }
        before.joinGroup(groupId)
        carol.joinGroup(groupId)
        withTimeout(5_000) { carol.groups.first { it[groupId]?.member(before.id)?.joined == true && it[groupId]?.isLive == true } }
        withTimeout(5_000) { before.groups.first { it[groupId]?.member(carol.id)?.joined == true } }
        val kept = before.groups.value.values.toList()
        before.stop()
        assertTrue(carol.peers.value[before.id]?.isContact != true)

        val after = moved(key, "Bob", alice.id, carol.id)
        after.restoreGroups(kept.map { it.replacing(before.id, after.id) })
        after.connect(door(carol, member = true), expected = carol.id, member = true)
        withTimeout(5_000) { carol.groups.first { it[groupId]?.member(after.id) != null } }
        val group = carol.groups.value.getValue(groupId)
        assertNull(group.member(before.id))
        assertTrue(group.member(after.id)!!.joined)
        assertTrue("no contact was made of it", carol.peers.value[after.id]?.isContact != true)
        assertNull(carol.peers.value[before.id])
        withTimeout(5_000) { after.untold.first { carol.id !in it } }
        assertTrue(alice.id in after.untold.value)
    }

    @Test
    fun `a proof made for another key takes nobody's place`() = runBlocking {
        val alice = node("Alice")
        val key = Keys.generate()
        val oldId = Keys.fingerprint(key.publicKey)
        alice.addContact(oldId, "Bob")
        // The proof of the real move, shown by someone it was not made for.
        val step = Succession.claim(Succession.ticket(key), Keys.generate().publicKey)!!
        val thief = node("Bob")
        thief.restoreSuccession(JSONArray().put(step), setOf(alice.id))
        thief.addContact(alice.id)
        thief.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        thief.connectTo(alice.id)
        withTimeout(5_000) { alice.peers.first { it[thief.id] != null } }

        assertFalse(alice.peers.value.getValue(thief.id).isContact)
        assertTrue(alice.peers.value.getValue(oldId).isContact)
    }

    @Test
    fun `someone blocked stays blocked on the device it moved to`() = runBlocking {
        val alice = node("Alice")
        val key = Keys.generate()
        val before = node("Bob", key)
        befriend(alice, before)
        alice.block(before.id)
        before.stop()

        val after = moved(key, "Bob", alice.id)
        after.addContact(alice.id)
        after.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        try {
            after.connectTo(alice.id)
        } catch (_: IOException) {
            // Refused.
        }
        delay(500)
        assertNull(alice.peers.value[after.id])
    }

    @Test
    fun `a group keeps whoever moved, under its new key`() = runBlocking {
        val alice = node("Alice")
        val key = Keys.generate()
        val before = node("Bob", key)
        befriend(alice, before)
        val groupId = alice.createGroup("Two", listOf(before.id))!!
        withTimeout(5_000) { before.groups.first { it[groupId] != null } }
        before.joinGroup(groupId)
        withTimeout(5_000) { alice.groups.first { it[groupId]?.member(before.id)?.joined == true } }
        before.postGroup(groupId, "in the group")
        withTimeout(5_000) { alice.messages.first { all -> all[groupId].orEmpty().any { it.text == "in the group" } } }
        val rev = alice.groups.value.getValue(groupId).rev
        before.stop()
        withTimeout(5_000) { alice.peers.first { it[before.id]?.state != LinkState.CONNECTED } }

        val after = moved(key, "Bob", alice.id)
        after.addContact(alice.id)
        after.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        after.connectTo(alice.id)
        withTimeout(5_000) { alice.peers.first { it[after.id]?.state == LinkState.CONNECTED } }

        val group = alice.groups.value.getValue(groupId)
        assertNull(group.member(before.id))
        assertTrue(group.member(after.id)!!.joined)
        assertTrue("the others are told as of any change to the list", group.rev > rev)
        assertEquals(after.id, alice.messages.value.getValue(groupId).single { it.text == "in the group" }.author)
    }
}
