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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

class SessionTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val nodes = CopyOnWriteArrayList<P2pNode>()

    /** How far ahead of the real one the clock of the devices of this test is. */
    private val ahead = AtomicLong(0)

    private fun node(name: String) =
        P2pNode(Keys.generate(), name, scope, tick = { steadyMs() + ahead.get() }).also { nodes += it }

    private val alice = node("Alice")
    private val bob = node("Bob")
    private val carol = node("Carol")

    @After
    fun tearDown(): Unit = runBlocking {
        nodes.forEach { it.stop() }
        scope.cancel()
    }

    private fun routeTo(node: P2pNode) = TcpRoute(Endpoint("127.0.0.1", node.start()), Transport.LAN)

    /** One link between the two, dialed from one side alone. */
    private suspend fun befriend(one: P2pNode, other: P2pNode) {
        one.addContact(other.id)
        other.addContact(one.id)
        one.onPeerDiscovered(other.id, "other", routeTo(other))
        one.connectTo(other.id)
        withTimeout(5_000) { one.peers.first { it[other.id]?.state == LinkState.CONNECTED } }
        withTimeout(5_000) { other.peers.first { it[one.id]?.state == LinkState.CONNECTED } }
    }

    private suspend fun P2pNode.awaitSession(predicate: (LiveSession?) -> Boolean): LiveSession? =
        withTimeout(5_000) { session.first(predicate) }

    private fun LiveSession.words() = said.map { (if (it.outgoing) "> " else "< ") + it.text }

    private suspend fun open(one: P2pNode, other: P2pNode, ttlMs: Long = 30_000) {
        assertTrue(one.openSession(other.id, ttlMs))
        other.awaitSession { it?.state == LiveSession.State.ASKED && !it.outgoing }
        other.joinSession()
        one.awaitSession { it?.state == LiveSession.State.OPEN }
        other.awaitSession { it?.state == LiveSession.State.OPEN }
    }

    @Test
    fun `what is said in a live session is in memory alone, in order, and gone when one leaves`(): Unit = runBlocking {
        befriend(alice, bob)
        assertTrue(alice.openSession(bob.id, 120_000))
        val asked = bob.awaitSession { it?.state == LiveSession.State.ASKED }!!
        assertEquals(alice.id, asked.peerId)
        assertFalse(asked.outgoing)
        assertEquals(120_000, asked.ttlMs)
        // Nothing is said before the two are in.
        assertFalse(alice.sayInSession("too early"))

        bob.joinSession()
        alice.awaitSession { it?.state == LiveSession.State.OPEN }
        for (n in 1..20) assertTrue(alice.sayInSession("a$n"))
        assertTrue(bob.sayInSession("b"))
        val his = bob.awaitSession { it!!.said.size == 21 }!!
        assertEquals((1..20).map { "< a$it" }, his.words().filter { it.startsWith("<") })
        val hers = alice.awaitSession { it!!.said.size == 21 }!!
        assertEquals("< b", hers.words().single { it.startsWith("<") })
        // In no conversation on either side, and never where a state is printed.
        assertTrue(alice.messages.value[bob.id].orEmpty().isEmpty())
        assertTrue(bob.messages.value[alice.id].orEmpty().isEmpty())
        assertFalse(his.toString().replace(his.id, "").contains("a1"))
        assertFalse(Frame.SessionSay("s", "m", "secret").toString().contains("secret"))

        // Whoever leaves keeps nothing, not even that there was one; the other is told, and keeps nothing either.
        alice.closeSession()
        assertNull(alice.session.value)
        val over = bob.awaitSession { it?.isOver == true }!!
        assertEquals(LiveSession.End.CLOSED, over.end)
        assertTrue(over.said.isEmpty())
        bob.closeSession()
        assertNull(bob.session.value)
        // Room for the next, the other way round.
        open(bob, alice)
    }

    @Test
    fun `what is said in a live session goes when its time is up, on both sides`(): Unit = runBlocking {
        befriend(alice, bob)
        open(alice, bob, ttlMs = 10_000)
        assertTrue(alice.sayInSession("first"))
        bob.awaitSession { it!!.said.size == 1 }
        ahead.addAndGet(6_000)
        assertTrue(bob.sayInSession("second"))
        alice.awaitSession { it!!.said.size == 2 }
        // Ten seconds after the first, four before the second is due.
        ahead.addAndGet(5_000)
        assertEquals(listOf("< second"), alice.awaitSession { it!!.said.size == 1 }!!.words())
        assertEquals(listOf("> second"), bob.awaitSession { it!!.said.size == 1 }!!.words())
        ahead.addAndGet(6_000)
        alice.awaitSession { it!!.said.isEmpty() }
        bob.awaitSession { it!!.said.isEmpty() }
        // The session itself goes on.
        assertEquals(LiveSession.State.OPEN, alice.session.value!!.state)
    }

    @Test
    fun `a live session can be turned down, and only a contact with a link gets asked`(): Unit = runBlocking {
        befriend(alice, bob)
        befriend(carol, bob)
        // Only the times that are offered.
        assertFalse(alice.openSession(bob.id, 5_000))
        assertFalse(alice.openSession(bob.id, 3_600_000))

        assertTrue(alice.openSession(bob.id, 10_000))
        bob.awaitSession { it?.state == LiveSession.State.ASKED }
        // Asked into one already: anyone else is left waiting, and is not told why.
        assertTrue(carol.openSession(bob.id, 10_000))
        delay(500)
        assertEquals(LiveSession.State.ASKED, carol.session.value!!.state)
        assertFalse(bob.openSession(carol.id, 10_000))
        assertEquals(alice.id, bob.session.value!!.peerId)

        // Yes to one that is no longer the one there is opens nothing.
        bob.joinSession("another")
        assertEquals(LiveSession.State.ASKED, bob.session.value!!.state)
        bob.closeSession()
        assertNull(bob.session.value)
        assertEquals(LiveSession.End.DECLINED, alice.awaitSession { it?.isOver == true }!!.end)
        alice.closeSession()
        assertNull(alice.session.value)

        // Given up before an answer: nothing is left where it was asked.
        assertTrue(alice.openSession(bob.id, 10_000))
        bob.awaitSession { it?.state == LiveSession.State.ASKED }
        alice.closeSession()
        bob.awaitSession { it == null }

        // Nobody to ask: someone who is no contact, and a contact with no link.
        assertFalse(carol.openSession(alice.id, 10_000))
        val dave = node("Dave")
        carol.closeSession()
        carol.addContact(dave.id)
        assertTrue(carol.openSession(dave.id, 10_000))
        assertEquals(LiveSession.End.UNREACHABLE, carol.awaitSession { it?.isOver == true }!!.end)
    }

    @Test
    fun `whoever asks again and again is no longer heard for a while`(): Unit = runBlocking {
        befriend(alice, bob)
        repeat(Often.MOST) {
            assertTrue(alice.openSession(bob.id, 10_000))
            bob.awaitSession { it != null }
            alice.closeSession()
            bob.awaitSession { it == null }
        }
        assertTrue(alice.openSession(bob.id, 10_000))
        delay(500)
        assertNull(bob.session.value)
        alice.closeSession()
        ahead.addAndGet(Often.WINDOW_MS)
        assertTrue(alice.openSession(bob.id, 10_000))
        bob.awaitSession { it?.state == LiveSession.State.ASKED }
        // Blocked or removed, whoever asked is gone from the screen at once.
        bob.removeContact(alice.id)
        assertNull(bob.session.value)
    }

    @Test
    fun `a live session ends with the link it is on, and nothing said is left`(): Unit = runBlocking {
        befriend(alice, bob)
        open(alice, bob)
        assertTrue(alice.sayInSession("soon gone"))
        bob.awaitSession { it!!.said.size == 1 }
        bob.stop()
        val hers = alice.awaitSession { it?.isOver == true }!!
        assertEquals(LiveSession.End.LOST, hers.end)
        assertTrue(hers.said.isEmpty())
        assertTrue(bob.awaitSession { it?.isOver == true }!!.said.isEmpty())
    }

    @Test
    fun `live session frames are said as they are, and bad ones are brought within what makes sense`() {
        val frames = listOf(
            Frame.SessionAsk("s-1", 30_000),
            Frame.SessionJoin("s-1"),
            Frame.SessionSay("s-1", "m-1", "hello \uD83D\uDE00"),
            Frame.SessionEnd("s-1", LiveSession.End.DECLINED),
            Frame.SessionEnd("s-1", LiveSession.End.BUSY),
            Frame.SessionEnd("s-1", LiveSession.End.CLOSED),
        )
        for (frame in frames) assertEquals(frame, Wire.decode(Wire.encode(frame)))
        // An end said in words this version does not know is an end all the same.
        val odd = String(Wire.encode(Frame.SessionEnd("s-1", LiveSession.End.CLOSED))).replace("closed", "whatever")
        assertEquals(Frame.SessionEnd("s-1", LiveSession.End.CLOSED), Wire.decode(odd.toByteArray()))
    }
}
