package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.delay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class CallTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nodes = CopyOnWriteArrayList<P2pNode>()
    private val open = CopyOnWriteArrayList<Duplex>()

    private fun node(name: String) = P2pNode(Keys.generate(), name, scope).also { nodes += it }

    private val alice = node("Alice")
    private val bob = node("Bob")
    private val carol = node("Carol")

    @After
    fun tearDown(): Unit = runBlocking {
        open.forEach(Duplex::close)
        nodes.forEach { it.stop() }
        scope.cancel()
    }

    private fun routeTo(node: P2pNode) = TcpRoute(Endpoint("127.0.0.1", node.start()), Transport.LAN)

    /** One link between the two, dialed from one side alone: two dialing at once make two, and one of them goes. */
    private suspend fun befriend(one: P2pNode, other: P2pNode) {
        one.addContact(other.id)
        other.addContact(one.id)
        one.onPeerDiscovered(other.id, "other", routeTo(other))
        one.connectTo(other.id)
        withTimeout(5_000) { one.peers.first { it[other.id]?.state == LinkState.CONNECTED } }
        withTimeout(5_000) { other.peers.first { it[one.id]?.state == LinkState.CONNECTED } }
    }

    private suspend fun P2pNode.awaitCall(predicate: (Call?) -> Boolean): Call? = withTimeout(5_000) { call.first(predicate) }

    @Test
    fun `a call is asked for, answered, and both read the same code until one hangs up`(): Unit = runBlocking {
        befriend(alice, bob)
        assertTrue(alice.call(bob.id))
        val asked = bob.awaitCall { it?.state == Call.State.RINGING }!!
        assertEquals(alice.id, asked.peerId)
        assertFalse(asked.outgoing)
        // Nothing to compare before the two hear each other.
        assertNull(asked.code)
        assertNull(alice.call.value!!.code)

        bob.answerCall()
        val hers = alice.awaitCall { it?.state == Call.State.OPEN }!!
        val his = bob.awaitCall { it?.state == Call.State.OPEN }!!
        assertTrue(hers.code!!, Regex("\\d{3} \\d{3}").matches(hers.code!!))
        assertEquals(hers.code, his.code)
        assertEquals(hers.id, his.id)

        alice.endCall()
        assertEquals(Call.End.HUNG_UP, alice.awaitCall { it?.isOver == true }!!.end)
        assertEquals(Call.End.HUNG_UP, bob.awaitCall { it?.isOver == true }!!.end)
        // Over, and room for the next one: another code, since each call adds its own numbers.
        assertTrue(bob.call(alice.id))
        alice.awaitCall { it?.state == Call.State.RINGING && !it.outgoing }
        alice.answerCall()
        val next = bob.awaitCall { it?.state == Call.State.OPEN }!!
        assertEquals(next.code, alice.awaitCall { it?.state == Call.State.OPEN }!!.code)
        assertNotEquals(hers.id, next.id)
    }

    @Test
    fun `what one says in a call is heard by the other in order, and nothing is heard outside of one`(): Unit = runBlocking {
        befriend(alice, bob)
        val atBob = CopyOnWriteArrayList<Byte>()
        val atAlice = CopyOnWriteArrayList<Byte>()
        bob.onCallSound = { packets -> packets.forEach { atBob += it[0] } }
        alice.onCallSound = { packets -> packets.forEach { atAlice += it[0] } }
        // No call: said to nobody.
        alice.sayInCall(listOf(byteArrayOf(99)))
        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        alice.sayInCall(listOf(byteArrayOf(98)))
        bob.answerCall()
        alice.awaitCall { it?.state == Call.State.OPEN }
        bob.awaitCall { it?.state == Call.State.OPEN }

        for (i in 1..8) alice.sayInCall(listOf(byteArrayOf(i.toByte()), byteArrayOf((i + 50).toByte())))
        bob.sayInCall(listOf(byteArrayOf(7)))
        withTimeout(5_000) { while (atBob.size < 16 || atAlice.isEmpty()) delay(20) }
        assertEquals((1..8).flatMap { listOf(it.toByte(), (it + 50).toByte()) }, atBob.toList())
        assertEquals(listOf<Byte>(7), atAlice.toList())

        bob.endCall()
        alice.awaitCall { it?.isOver == true }
        alice.sayInCall(listOf(byteArrayOf(97)))
        delay(300)
        assertEquals(16, atBob.size)
    }

    @Test
    fun `a call leaves a line on each side, and one that was not taken is something to come and see`(): Unit = runBlocking {
        befriend(alice, bob)
        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        bob.answerCall()
        alice.awaitCall { it?.state == Call.State.OPEN }
        bob.awaitCall { it?.state == Call.State.OPEN }
        alice.endCall()
        bob.awaitCall { it?.isOver == true }
        val hers = alice.messages.value[bob.id]!!.single()
        val his = bob.messages.value[alice.id]!!.single()
        assertTrue(hers.isLine && hers.outgoing && hers.call!!.lastedMs != null)
        assertTrue(his.isLine && !his.outgoing && his.seen && his.call!!.lastedMs != null)

        // Given up before an answer: missed there, and marked as not seen.
        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        alice.endCall()
        bob.awaitCall { it?.isOver == true }
        val missed = bob.messages.value[alice.id]!!.last()
        assertEquals(CallNote(Call.End.MISSED), missed.call)
        assertFalse(missed.seen)
        assertEquals(CallNote(Call.End.HUNG_UP), alice.messages.value[bob.id]!!.last().call)
        // A line of this device alone: deleted here, nobody is told.
        bob.deleteMessage(alice.id, missed.id, outgoing = false)
        assertEquals(1, bob.messages.value[alice.id]!!.size)
        assertTrue(bob.deletions.value[alice.id].isNullOrEmpty())
    }

    @Test
    fun `a call can be turned down, or given up before an answer`(): Unit = runBlocking {
        befriend(alice, bob)
        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        bob.endCall()
        assertEquals(Call.End.DECLINED, alice.awaitCall { it?.isOver == true }!!.end)
        assertEquals(Call.End.DECLINED, bob.call.value!!.end)
        bob.dismissCall()
        assertNull(bob.call.value)

        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        alice.endCall()
        assertEquals(Call.End.MISSED, bob.awaitCall { it?.isOver == true }!!.end)
        assertEquals(Call.End.HUNG_UP, alice.call.value!!.end)
    }

    @Test
    fun `whoever is in a call is busy for anyone else, and only a contact with a link gets to ask`(): Unit = runBlocking {
        befriend(alice, bob)
        befriend(carol, bob)
        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        bob.answerCall()
        bob.awaitCall { it?.state == Call.State.OPEN }

        carol.call(bob.id)
        assertEquals(Call.End.BUSY, carol.awaitCall { it?.isOver == true }!!.end)
        // The call that was on goes on, and no second one starts from here.
        assertEquals(Call.State.OPEN, bob.call.value!!.state)
        assertEquals(alice.id, bob.call.value!!.peerId)
        assertFalse(bob.call(carol.id))

        // Nobody to ask: someone who is no contact, and a contact with no link.
        assertFalse(carol.call(alice.id))
        val dave = node("Dave")
        carol.dismissCall()
        carol.addContact(dave.id)
        assertTrue(carol.call(dave.id))
        assertEquals(Call.End.UNREACHABLE, carol.awaitCall { it?.isOver == true }!!.end)
    }

    @Test
    fun `a call ends with the link it is on`(): Unit = runBlocking {
        befriend(alice, bob)
        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        bob.answerCall()
        alice.awaitCall { it?.state == Call.State.OPEN }
        bob.awaitCall { it?.state == Call.State.OPEN }
        bob.stop()
        assertEquals(Call.End.LOST, alice.awaitCall { it?.isOver == true }!!.end)
        assertEquals(Call.End.LOST, bob.awaitCall { it?.isOver == true }!!.end)
    }

    @Test
    fun `the code speaks of one link and one call, and whoever calls cannot choose its number last`() {
        val random = SecureRandom()
        val binding = ByteArray(32).also(random::nextBytes)
        val caller = CallCode.nonce(random)
        val callee = CallCode.nonce(random)
        val code = CallCode.of(binding, "call-1", caller, callee)
        assertTrue(code, Regex("\\d{3} \\d{3}").matches(code))
        assertEquals(code, CallCode.of(binding.copyOf(), "call-1", caller.copyOf(), callee.copyOf()))

        // Bound to its number before the other's is known: no other number is taken after.
        val commit = CallCode.commit(caller, "call-1")
        assertTrue(CallCode.keeps(commit, caller, "call-1"))
        assertFalse(CallCode.keeps(commit, callee, "call-1"))
        assertFalse(CallCode.keeps(commit, caller, "call-2"))
        assertFalse(CallCode.keeps(commit, caller.copyOf(31), "call-1"))

        // Anything that changes gives other digits, but for one time in a million: over many
        // tries, nearly all differ.
        var same = 0
        repeat(200) {
            val other = ByteArray(32).also(random::nextBytes)
            if (CallCode.of(other, "call-1", caller, callee) == code) same++
            if (CallCode.of(binding, "call-1", CallCode.nonce(random), callee) == code) same++
            if (CallCode.of(binding, "call-1", caller, CallCode.nonce(random)) == code) same++
            if (CallCode.of(binding, "call-$it", caller, callee) == code && it != 1) same++
        }
        assertTrue("$same", same <= 1)
    }

    private val nearKey = Keys.generate()
    private val farKey = Keys.generate()

    /** Two ends of one link, made as two devices make it: the same two devices each time. */
    private fun links(): Pair<PeerLink, PeerLink> {
        val (near, far) = ServerSocket(0).use { server ->
            val near = Socket("127.0.0.1", server.localPort)
            SocketDuplex(near) to SocketDuplex(server.accept())
        }
        open += near
        open += far
        var theirs: PeerLink? = null
        val other = thread { theirs = PeerLink.open(far, Transport.LAN, farKey, NoiseKeyPair.generate(), "Far", false, 0) }
        val ours = PeerLink.open(near, Transport.LAN, nearKey, NoiseKeyPair.generate(), "Near", true, 0)
        other.join()
        return ours to theirs!!
    }

    @Test
    fun `a call that is only asked for goes on over the link that takes the place of its own`(): Unit = runBlocking {
        val (first, firstFar) = links()
        val desk = CallDesk(scope, System::currentTimeMillis) {}
        val random = SecureRandom()
        val bound = CallCode.nonce(random)
        val ring = Frame.CallRing("call-1", Keys.encode(CallCode.commit(bound, "call-1")))
        desk.heard(first, ring)
        // The link goes down, and yes is said before the call was asked again: it waits.
        assertNull(desk.linkEnded(first))
        desk.answer()
        assertEquals(Call.State.RINGING, desk.call.value!!.state)
        firstFar.close()

        // Asked again over the next link, by the same and bound to the same: yes is said there.
        val (second, secondFar) = links()
        desk.heard(second, Frame.CallRing("call-1", Keys.encode(CallCode.commit(CallCode.nonce(random), "call-1"))))
        assertEquals(Call.State.RINGING, desk.call.value!!.state)
        desk.heard(second, ring)
        assertEquals(Call.State.ANSWERED, desk.call.value!!.state)
        val accept = withTimeout(5_000) { generateSequence { secondFar.read() }.first { it is Frame.CallAccept } } as Frame.CallAccept
        desk.heard(second, Frame.CallOpen("call-1", Keys.encode(bound)))
        // The code speaks of the link the voices are on, not of the one that went down.
        assertEquals(CallCode.of(second.binding, "call-1", bound, Keys.decode(accept.nonce)!!), desk.call.value!!.code)

        // Once the two hear each other, the call ends with its link.
        assertNull(desk.linkEnded(second))
        assertEquals(Call.End.LOST, desk.call.value!!.end)
    }

    @Test
    fun `both ends of a link know what binds it, and no other link has the same`() {
        val (ours, theirs) = links()
        val (other, _) = links()
        assertTrue(ours.binding.contentEquals(theirs.binding))
        assertFalse(ours.binding.contentEquals(other.binding))
    }

    @Test
    fun `whoever calls and then says another number than the one it was bound to is not heard`(): Unit = runBlocking {
        val (ours, theirs) = links()
        val ended = CopyOnWriteArrayList<Call>()
        val desk = CallDesk(scope, System::currentTimeMillis) { ended += it }
        val random = SecureRandom()
        val bound = CallCode.nonce(random)

        // The far end calls, bound to one number...
        desk.heard(ours, Frame.CallRing("call-1", Keys.encode(CallCode.commit(bound, "call-1"))))
        assertEquals(Call.State.RINGING, desk.call.value!!.state)
        desk.answer()
        val accept = withTimeout(5_000) { generateSequence { theirs.read() }.first { it is Frame.CallAccept } } as Frame.CallAccept
        assertEquals(CallCode.NONCE_BYTES, Keys.decode(accept.nonce)!!.size)
        // ... and, now that it knows ours, says another: one picked to make the code say what it wants.
        desk.heard(ours, Frame.CallOpen("call-1", Keys.encode(CallCode.nonce(random))))
        assertEquals(Call.End.UNSAFE, desk.call.value!!.end)
        assertNull(desk.call.value!!.code)
        assertEquals(listOf(Call.End.UNSAFE), ended.map { it.end })

        // With the number it was bound to, the call opens.
        desk.heard(ours, Frame.CallRing("call-2", Keys.encode(CallCode.commit(bound, "call-2"))))
        desk.answer()
        val again = withTimeout(5_000) { generateSequence { theirs.read() }.first { it is Frame.CallAccept } } as Frame.CallAccept
        desk.heard(ours, Frame.CallOpen("call-2", Keys.encode(bound)))
        val open = desk.call.value!!
        assertEquals(Call.State.OPEN, open.state)
        assertEquals(CallCode.of(theirs.binding, "call-2", bound, Keys.decode(again.nonce)!!), open.code)
    }
}
