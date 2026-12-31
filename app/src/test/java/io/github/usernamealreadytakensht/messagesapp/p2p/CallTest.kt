package io.github.usernamealreadytakensht.messagesapp.p2p

import java.io.DataInputStream
import java.io.IOException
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
    private fun links(line: String? = null): Pair<PeerLink, PeerLink> {
        val (near, far) = ServerSocket(0).use { server ->
            val near = Socket("127.0.0.1", server.localPort)
            SocketDuplex(near) to SocketDuplex(server.accept())
        }
        open += near
        open += far
        var theirs: PeerLink? = null
        val other = thread { theirs = PeerLink.open(far, Transport.LAN, farKey, NoiseKeyPair.generate(), "Far", line != null, 0, line = line) }
        val ours = PeerLink.open(near, Transport.LAN, nearKey, NoiseKeyPair.generate(), "Near", line == null, 0, line = null)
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
        desk.answer("another")
        assertEquals(Call.State.RINGING, desk.call.value!!.state)
        desk.answer("call-1")
        // Shown as answered from then on: whoever leaves the app meanwhile ends it.
        assertEquals(Call.State.ANSWERED, desk.call.value!!.state)
        firstFar.close()

        // Asked again over the next link, by the same and bound to the same: yes is said there.
        val (second, secondFar) = links()
        desk.heard(second, Frame.CallRing("call-1", Keys.encode(CallCode.commit(CallCode.nonce(random), "call-1"))))
        assertFalse(secondFar.isClosed)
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

    /** What each stream through [fakeTor] said to be set apart, in order; empty for one that said nothing. */
    private val marks = CopyOnWriteArrayList<String>()

    /** Stands in for Tor: takes every stream to [port], but for those set apart when [apart] is false. */
    private fun fakeTor(port: Int, apart: Boolean = true): Int {
        val server = ServerSocket(0)
        thread(isDaemon = true) {
            while (true) {
                val client = try { server.accept() } catch (_: IOException) { return@thread }
                open += SocketDuplex(client)
                thread(isDaemon = true) {
                    try {
                        val input = DataInputStream(client.getInputStream())
                        val output = client.getOutputStream()
                        input.readUnsignedByte()
                        val method = ByteArray(input.readUnsignedByte()).also(input::readFully).single()
                        output.write(byteArrayOf(5, method))
                        var mark = ""
                        if (method.toInt() == 2) {
                            assertEquals(1, input.readUnsignedByte())
                            mark = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                            ByteArray(input.readUnsignedByte()).also(input::readFully)
                            output.write(byteArrayOf(1, 0))
                        }
                        marks += mark
                        input.skipBytes(4)
                        input.skipBytes(input.readUnsignedByte() + 2)
                        if (mark.isNotEmpty() && !apart) {
                            output.write(byteArrayOf(5, 4, 0, 1, 0, 0, 0, 0, 0, 0))
                            client.close()
                            return@thread
                        }
                        val upstream = Socket("127.0.0.1", port)
                        output.write(byteArrayOf(5, 0, 0, 1, 0, 0, 0, 0, 0, 0))
                        thread(isDaemon = true) {
                            runCatching { upstream.getInputStream().copyTo(output) }
                            client.close()
                        }
                        runCatching { input.copyTo(upstream.getOutputStream()) }
                        upstream.close()
                    } catch (_: IOException) {
                        client.close()
                    }
                }
            }
        }
        return server.localPort
    }

    /** Alice linked to Bob through [fakeTor], dialed from her side. */
    private suspend fun befriendByTor(apart: Boolean = true) {
        val proxy = fakeTor(bob.start(), apart)
        alice.routeByOnion = { SocksRoute(proxy, "$it.onion", Onion.PORT) }
        bob.addContact(alice.id)
        alice.addContact(bob.id, onion = "b".repeat(56))
        alice.connectTo(bob.id)
        withTimeout(5_000) { alice.peers.first { it[bob.id]?.state == LinkState.CONNECTED } }
        withTimeout(5_000) { bob.peers.first { it[alice.id]?.state == LinkState.CONNECTED } }
    }

    private suspend fun talk() {
        assertTrue(alice.call(bob.id))
        bob.awaitCall { it?.state == Call.State.RINGING }
        bob.answerCall()
        val hers = alice.awaitCall { it?.state == Call.State.OPEN }!!
        val his = bob.awaitCall { it?.state == Call.State.OPEN }!!
        assertEquals(hers.code, his.code)
    }

    @Test
    fun `over Tor each call is on circuits of its own, and the link of the messages stays as it was`(): Unit = runBlocking {
        befriendByTor()
        assertEquals(listOf(""), marks.toList())
        val heard = CopyOnWriteArrayList<List<ByteArray>>()
        bob.onCallSound = { heard += it }
        talk()
        assertEquals(2, marks.size)
        assertTrue(marks[1].isNotEmpty())
        alice.sayInCall(listOf(byteArrayOf(1, 2, 3)))
        withTimeout(5_000) { while (heard.isEmpty()) delay(10) }
        assertTrue(heard.single().single().contentEquals(byteArrayOf(1, 2, 3)))
        // The messages go on where they were, during the call and after.
        alice.sendText(bob.id, "meanwhile")
        withTimeout(5_000) { bob.messages.first { all -> all[alice.id].orEmpty().any { it.text == "meanwhile" } } }

        bob.endCall()
        assertEquals(Call.End.HUNG_UP, alice.awaitCall { it?.isOver == true }!!.end)
        assertEquals(LinkState.CONNECTED, alice.peers.value[bob.id]!!.state)
        assertEquals(LinkState.CONNECTED, bob.peers.value[alice.id]!!.state)

        // The next one is on others still.
        alice.dismissCall()
        bob.dismissCall()
        talk()
        assertEquals(3, marks.size)
        assertEquals(3, marks.toSet().size)
    }

    @Test
    fun `a call whose own circuits cannot be opened goes on over the link there is`(): Unit = runBlocking {
        befriendByTor(apart = false)
        talk()
        assertEquals(2, marks.size)
        alice.endCall()
        assertEquals(Call.End.HUNG_UP, bob.awaitCall { it?.isOver == true }!!.end)
    }

    @Test
    fun `a call on circuits of its own ends at once when the contact is removed or blocked`(): Unit = runBlocking {
        befriendByTor()
        talk()
        alice.removeContact(bob.id)
        assertNull(alice.call.value)
        // Nothing of it is left where the conversation was.
        assertTrue(alice.messages.value[bob.id].isNullOrEmpty())
        withTimeout(5_000) { bob.call.first { it?.isOver == true } }
    }

    @Test
    fun `whoever answers says its number only once the line of the call is there, and only that line will do`(): Unit = runBlocking {
        val (near, far) = links()
        val lines = object : CallDesk.Lines {
            override suspend fun dial(peerId: String, id: String): PeerLink? = null
            override fun listen(line: PeerLink) = Unit
        }
        val desk = CallDesk(scope, System::currentTimeMillis, lines) {}
        val bound = CallCode.nonce(SecureRandom())
        desk.heard(near, Frame.CallRing("call-1", Keys.encode(CallCode.commit(bound, "call-1")), line = true))
        val (early, _) = links(line = "call-1")
        // Not before yes is said here.
        assertFalse(desk.lineOpened(early))
        desk.answer()
        assertEquals(Frame.CallLine("call-1"), far.read())

        val (other, _) = links(line = "call-2")
        assertFalse(desk.lineOpened(other))
        val (line, lineFar) = links(line = "call-1")
        assertTrue(desk.lineOpened(line))
        val accept = lineFar.read() as Frame.CallAccept
        // A second line, or word that there is none, comes too late: the number is said once.
        assertFalse(desk.lineOpened(early))
        desk.heard(near, Frame.CallLine("call-1"))
        // The first link has no more to say in this call either.
        desk.heard(near, Frame.CallOpen("call-1", Keys.encode(bound)))
        assertEquals(Call.State.ANSWERED, desk.call.value!!.state)
        desk.linkEnded(near)
        desk.heard(line, Frame.CallOpen("call-1", Keys.encode(bound)))
        assertEquals(CallCode.of(line.binding, "call-1", bound, Keys.decode(accept.nonce)!!), desk.call.value!!.code)
        assertNull(desk.linkEnded(line))
        assertEquals(Call.End.LOST, desk.call.value!!.end)
    }

    @Test
    fun `a contact on a version that opens no line is answered as before`(): Unit = runBlocking {
        val (near, far) = links()
        val lines = object : CallDesk.Lines {
            override suspend fun dial(peerId: String, id: String): PeerLink? = error("Not asked for")
            override fun listen(line: PeerLink) = Unit
        }
        val desk = CallDesk(scope, System::currentTimeMillis, lines) {}
        val id = desk.reserve(near.remote.id)!!
        desk.ring(id, near, apart = true)
        assertTrue((far.read() as Frame.CallRing).line)
        desk.heard(near, Frame.CallAccept(id, Keys.encode(CallCode.nonce(SecureRandom()))))
        assertEquals(Call.State.OPEN, desk.call.value!!.state)
        assertTrue(far.read() is Frame.CallOpen)
    }

    @Test
    fun `yes said while the link was down opens nothing once it was taken back`(): Unit = runBlocking {
        val (first, _) = links()
        val desk = CallDesk(scope, System::currentTimeMillis) {}
        val bound = CallCode.nonce(SecureRandom())
        val ring = Frame.CallRing("call-1", Keys.encode(CallCode.commit(bound, "call-1")))
        desk.heard(first, ring)
        desk.linkEnded(first)
        desk.answer("call-1")
        // Left, or locked: the same call asked again is one more call to answer, and no more.
        desk.hangUp()
        assertTrue(desk.call.value!!.isOver)
        val (second, _) = links()
        desk.heard(second, ring)
        assertEquals(Call.State.RINGING, desk.call.value!!.state)
    }

    @Test
    fun `whoever calls again and again leaves a few lines and is no longer heard for a while`() {
        val (link, _) = links()
        val ended = CopyOnWriteArrayList<Call>()
        var time = 0L
        val desk = CallDesk(scope, System::currentTimeMillis, tick = { time }) { ended += it }
        val commit = Keys.encode(CallCode.commit(CallCode.nonce(SecureRandom()), "x"))
        repeat(50) {
            desk.heard(link, Frame.CallRing("call-$it", commit))
            desk.heard(link, Frame.CallEnd("call-$it", Call.End.HUNG_UP))
        }
        assertEquals(Often.MOST, ended.size)
        time += Often.WINDOW_MS
        // The same while one rings already.
        repeat(50) { desk.heard(link, Frame.CallRing("again-$it", commit)) }
        assertEquals(Often.MOST + Often.MOST - 1, ended.size)
        assertEquals("again-0", desk.call.value!!.id)
    }

    @Test
    fun `blocking whoever calls takes the call off the screen and leaves no line`(): Unit = runBlocking {
        befriend(alice, bob)
        alice.call(bob.id)
        bob.awaitCall { it?.state == Call.State.RINGING }
        bob.block(alice.id)
        assertNull(bob.call.value)
        assertTrue(bob.messages.value[alice.id].isNullOrEmpty())
        alice.awaitCall { it?.isOver == true }
        delay(300)
        assertTrue(bob.messages.value[alice.id].isNullOrEmpty())
    }
}
