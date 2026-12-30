package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import io.github.usernamealreadytakensht.messagesapp.MediaFiles
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/** Real nodes talking over loopback TCP. */
class P2pNodeTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val alice = P2pNode(Keys.generate(), "Alice", scope)
    private val bob = P2pNode(Keys.generate(), "Bob", scope)

    @After
    fun tearDown(): Unit = runBlocking {
        alice.stop()
        bob.stop()
        scope.cancel()
    }

    private fun routeTo(node: P2pNode, transport: Transport = Transport.LAN) =
        TcpRoute(Endpoint("127.0.0.1", node.start()), transport)

    /** A route to a port where nothing listens. */
    private fun deadRoute(transport: Transport = Transport.LAN): Route {
        val port = ServerSocket(0).use { it.localPort }
        return TcpRoute(Endpoint("127.0.0.1", port), transport)
    }

    private suspend fun P2pNode.awaitState(peerId: String, state: LinkState) = withTimeout(5_000) {
        peers.first { it[peerId]?.state == state }[peerId]!!
    }

    private suspend fun P2pNode.awaitMessage(peerId: String, predicate: (ChatMessage) -> Boolean) =
        withTimeout(5_000) {
            messages.first { all -> all[peerId].orEmpty().any(predicate) }[peerId]!!.first(predicate)
        }

    /** One more node, with a key of its own. */
    private fun node(name: String) = P2pNode(Keys.generate(), name, scope)

    @Test
    fun `a dialed peer shows as connected on both sides, under its own name and key`(): Unit = runBlocking {
        alice.start()
        val answeredBy = alice.connect(routeTo(bob))

        assertEquals(bob.id, answeredBy)
        assertTrue(Keys.isValidId(bob.id))
        val seenByAlice = alice.awaitState(bob.id, LinkState.CONNECTED)
        val seenByBob = bob.awaitState(alice.id, LinkState.CONNECTED)
        assertEquals("Bob", seenByAlice.name)
        assertEquals("Alice", seenByBob.name)
        assertEquals(Transport.LAN, seenByAlice.linkedVia)
        // Whoever dialed has a contact; whoever was dialed only has someone asking.
        assertTrue(seenByAlice.isContact && !seenByAlice.isRequest)
        assertTrue(seenByBob.isRequest && !seenByBob.isContact)
    }

    @Test
    fun `a text reaches the peer and comes back acknowledged`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))

        alice.sendText(bob.id, "salut")

        val received = bob.awaitMessage(alice.id) { it.text == "salut" }
        assertFalse(received.outgoing)
        assertEquals(ChatMessage.Status.RECEIVED, received.status)
        val sent = alice.awaitMessage(bob.id) { it.status == ChatMessage.Status.DELIVERED }
        assertEquals(received.id, sent.id)

        bob.sendText(alice.id, "ça va ?")
        assertEquals("ça va ?", alice.awaitMessage(bob.id) { !it.outgoing }.text)
    }

    @Test
    fun `sending to a discovered peer connects first`(): Unit = runBlocking {
        alice.start()
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        assertEquals(LinkState.DISCONNECTED, alice.peers.value[bob.id]?.state)

        alice.sendText(bob.id, "coucou")

        bob.awaitMessage(alice.id) { it.text == "coucou" }
        alice.awaitState(bob.id, LinkState.CONNECTED)
    }

    @Test
    fun `when the preferred route fails the next one is used`(): Unit = runBlocking {
        alice.onPeerDiscovered(bob.id, "Bob", deadRoute(Transport.LAN))
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob, Transport.BLUETOOTH))
        assertEquals(setOf(Transport.LAN, Transport.BLUETOOTH), alice.peers.value[bob.id]?.routes?.keys)

        alice.sendText(bob.id, "par l'autre chemin")

        bob.awaitMessage(alice.id) { it.text == "par l'autre chemin" }
        assertEquals(Transport.BLUETOOTH, alice.awaitState(bob.id, LinkState.CONNECTED).linkedVia)
    }

    @Test
    fun `a name hint does not replace a name already known`(): Unit = runBlocking {
        alice.onPeerDiscovered(bob.id, "Bob le bricoleur", routeTo(bob))
        alice.onPeerDiscovered(bob.id, "Bob le b", deadRoute(Transport.BLUETOOTH), nameIsHint = true)
        assertEquals("Bob le bricoleur", alice.peers.value[bob.id]?.name)

        val carol = Keys.fingerprint(Keys.generate().publicKey)
        alice.onPeerDiscovered(carol, "Carol", deadRoute(Transport.BLUETOOTH), nameIsHint = true)
        assertEquals("Carol", alice.peers.value[carol]?.name)
    }

    @Test
    fun `two devices dialing each other at once end up with one working link`(): Unit = runBlocking {
        val toAlice = routeTo(alice)
        val toBob = routeTo(bob)
        repeat(10) { round ->
            listOf(
                async(Dispatchers.IO) { runCatching { alice.connect(toBob) } },
                async(Dispatchers.IO) { runCatching { bob.connect(toAlice) } },
            ).awaitAll()

            // Whichever link survived, it carries messages both ways.
            alice.sendText(bob.id, "a$round")
            bob.sendText(alice.id, "b$round")
            bob.awaitMessage(alice.id) { it.text == "a$round" }
            alice.awaitMessage(bob.id) { it.text == "b$round" }
            alice.awaitState(bob.id, LinkState.CONNECTED)
            bob.awaitState(alice.id, LinkState.CONNECTED)
        }
    }

    @Test
    fun `a peer that goes away shows as disconnected and messages to it fail`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        alice.awaitState(bob.id, LinkState.CONNECTED)
        bob.awaitState(alice.id, LinkState.CONNECTED)

        bob.stop()

        assertEquals(null, alice.awaitState(bob.id, LinkState.DISCONNECTED).linkedVia)
        alice.sendText(bob.id, "tu es là ?")
        assertEquals(ChatMessage.Status.FAILED, alice.messages.value[bob.id]!!.single().status)
    }

    @Test
    fun `a message that could not leave is sent when the contact comes within reach`(): Unit = runBlocking {
        // Bob was added from his QR code, and nothing sees him yet.
        alice.addContact(bob.id, "Bob", verified = true)
        alice.sendText(bob.id, "tu es là ?")
        assertEquals(ChatMessage.Status.FAILED, alice.messages.value[bob.id]!!.single().status)

        // Discovery finds him: nobody has to ask for the link or send again.
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))

        bob.awaitMessage(alice.id) { it.text == "tu es là ?" }
        alice.awaitMessage(bob.id) { it.status == ChatMessage.Status.DELIVERED }
        assertEquals(1, bob.messages.value[alice.id]!!.size)
    }

    @Test
    fun `a message sent while a connection is under way waits for it`(): Unit = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val toBob = routeTo(bob)
        val slow = object : Route {
            override val transport get() = Transport.BLUETOOTH
            override suspend fun dial(): Duplex {
                gate.await()
                return toBob.dial()
            }
        }
        alice.onPeerDiscovered(bob.id, "Bob", slow)
        val opening = async { alice.connectTo(bob.id) }
        alice.awaitState(bob.id, LinkState.CONNECTING)

        val sending = async { alice.sendText(bob.id, "patience") }
        gate.complete(Unit)
        opening.await()
        sending.await()

        bob.awaitMessage(alice.id) { it.text == "patience" }
        alice.awaitMessage(bob.id) { it.status == ChatMessage.Status.DELIVERED }
    }

    @Test
    fun `a stranger within reach is not dialed without being asked`(): Unit = runBlocking {
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        delay(300)
        assertEquals(LinkState.DISCONNECTED, alice.peers.value[bob.id]?.state)
    }

    @Test
    fun `conversations of a previous run come back, and what was not confirmed is sent again`(): Unit = runBlocking {
        fun message(id: String, outgoing: Boolean, status: ChatMessage.Status) =
            ChatMessage(id, bob.id, "msg $id", 1L, outgoing, status)
        alice.addContact(bob.id, "Bob")
        alice.restoreMessages(
            mapOf(
                bob.id to listOf(
                    message("1", true, ChatMessage.Status.DELIVERED),
                    message("2", false, ChatMessage.Status.RECEIVED),
                    message("3", true, ChatMessage.Status.SENT),
                    message("4", true, ChatMessage.Status.SENDING),
                    message("5", true, ChatMessage.Status.FAILED),
                )
            )
        )
        assertEquals(5, alice.messages.value[bob.id]!!.size)

        alice.connect(routeTo(bob))

        withTimeout(5_000) {
            alice.messages.first { all -> all[bob.id]!!.count { it.status == ChatMessage.Status.DELIVERED } == 4 }
        }
        assertEquals(listOf("msg 3", "msg 4", "msg 5"), bob.messages.value[alice.id]!!.map { it.text })
        assertEquals(listOf("1", "2", "3", "4", "5"), alice.messages.value[bob.id]!!.map { it.id })
    }

    /**
     * Stands in for Tor: a SOCKS5 proxy that connects each host name it is asked for to the
     * local port given for it, and refuses the others.
     */
    private fun fakeTor(hosts: Map<String, Int>): Int {
        val server = ServerSocket(0)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.invokeOnCompletion { server.close() }
        thread(isDaemon = true) {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    return@thread
                }
                thread(isDaemon = true) {
                    try {
                        val input = DataInputStream(client.getInputStream())
                        val output = client.getOutputStream()
                        input.readUnsignedByte()
                        input.skipBytes(input.readUnsignedByte())
                        output.write(byteArrayOf(5, 0))
                        input.skipBytes(4)
                        val host = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                        val port = input.readUnsignedShort()
                        val target = hosts[host].takeIf { port == Onion.PORT }
                        if (target == null) {
                            output.write(byteArrayOf(5, 4, 0, 1, 0, 0, 0, 0, 0, 0))
                            client.close()
                            return@thread
                        }
                        val upstream = Socket("127.0.0.1", target)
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

    private val bobOnion = "b".repeat(56)

    @Test
    fun `a contact out of reach is dialed at its onion address`(): Unit = runBlocking {
        val proxy = fakeTor(mapOf("$bobOnion.onion" to bob.start()))
        alice.routeByOnion = { SocksRoute(proxy, "$it.onion", Onion.PORT) }
        alice.addContact(bob.id, "Bob", verified = true, onion = bobOnion)

        alice.sendText(bob.id, "par Tor")

        bob.awaitMessage(alice.id) { it.text == "par Tor" }
        alice.awaitMessage(bob.id) { it.status == ChatMessage.Status.DELIVERED }
        assertEquals(Transport.TOR, alice.awaitState(bob.id, LinkState.CONNECTED).linkedVia)
    }

    @Test
    fun `an onion address that leads nowhere fails the message, and one that leads to someone else too`(): Unit =
        runBlocking {
            val carol = node("Carol")
            try {
                val proxy = fakeTor(mapOf("${"c".repeat(56)}.onion" to carol.start()))
                alice.routeByOnion = { SocksRoute(proxy, "$it.onion", Onion.PORT) }

                alice.addContact(bob.id, "Bob", verified = true, onion = bobOnion)
                alice.sendText(bob.id, "personne")
                assertEquals(ChatMessage.Status.FAILED, alice.messages.value[bob.id]!!.single().status)

                // Carol answers at the address given for Bob: she proves she is Carol, not Bob.
                alice.addContact(bob.id, onion = "c".repeat(56))
                alice.sendText(bob.id, "pas pour Carol")
                assertTrue(alice.messages.value[bob.id]!!.all { it.status == ChatMessage.Status.FAILED })
                assertTrue(carol.messages.value[alice.id].isNullOrEmpty())
            } finally {
                carol.stop()
            }
        }

    @Test
    fun `peers tell each other their onion address, when linked and when it changes`(): Unit = runBlocking {
        alice.announceOnion("a".repeat(56))
        alice.connect(routeTo(bob))
        withTimeout(5_000) { bob.peers.first { it[alice.id]?.onion == "a".repeat(56) } }

        bob.acceptRequest(alice.id)
        bob.announceOnion(bobOnion)
        withTimeout(5_000) { alice.peers.first { it[bob.id]?.onion == bobOnion } }

        // Nonsense is not kept.
        alice.announceOnion("pas une adresse")
        bob.announceOnion("b".repeat(55) + "c")
        withTimeout(5_000) { alice.peers.first { it[bob.id]?.onion == "b".repeat(55) + "c" } }
        assertEquals("a".repeat(56), bob.peers.value[alice.id]?.onion)
    }

    private val bobInvite = "d".repeat(56)

    @Test
    fun `someone who only asked is told no address, a contact is told both`(): Unit = runBlocking {
        bob.announceOnion(bobOnion, bobInvite)
        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "bonjour")
        bob.awaitMessage(alice.id) { it.text == "bonjour" }
        // Still told nothing when the addresses change.
        bob.announceOnion(bobOnion, bobInvite)
        delay(300)
        assertEquals(null, alice.peers.value[bob.id]?.onion)
        assertEquals(null, alice.peers.value[bob.id]?.invite)

        bob.acceptRequest(alice.id)
        val told = withTimeout(5_000) { alice.peers.first { it[bob.id]?.onion == bobOnion } }[bob.id]!!
        assertEquals(bobInvite, told.invite)

        // Invitations closed: the address of the link is gone, the other stays.
        bob.announceOnion(bobOnion, null)
        withTimeout(5_000) { alice.peers.first { it[bob.id]?.invite == null } }
        assertEquals(bobOnion, alice.peers.value[bob.id]?.onion)
    }

    @Test
    fun `the address of the link is dialed until the other is known, and when it no longer answers`(): Unit =
        runBlocking {
            val proxy = fakeTor(mapOf("$bobInvite.onion" to bob.start()))
            alice.routeByOnion = { SocksRoute(proxy, "$it.onion", Onion.PORT) }
            bob.addContact(alice.id)

            // From a link or QR code: only the address for invitations is known.
            alice.addContact(bob.id, "Bob", verified = true, invite = bobInvite)
            alice.sendText(bob.id, "par le lien")
            bob.awaitMessage(alice.id) { it.text == "par le lien" }

            // Bob says where his contacts dial, then changes it while Alice is away.
            bob.announceOnion(bobOnion, bobInvite)
            withTimeout(5_000) { alice.peers.first { it[bob.id]?.onion == bobOnion } }
            bob.stop()
            alice.awaitState(bob.id, LinkState.DISCONNECTED)
            val later = fakeTor(mapOf("$bobInvite.onion" to bob.start()))
            alice.routeByOnion = { SocksRoute(later, "$it.onion", Onion.PORT) }

            alice.sendText(bob.id, "encore")
            bob.awaitMessage(alice.id) { it.text == "encore" }
            alice.awaitMessage(bob.id) { it.text == "encore" && it.status == ChatMessage.Status.DELIVERED }
        }

    @Test
    fun `with invitations closed a stranger is turned away, a contact is not`(): Unit = runBlocking {
        alice.start()
        bob.acceptsRequests = false

        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "bonjour")
        alice.awaitState(bob.id, LinkState.DISCONNECTED)
        delay(300)
        assertFalse(alice.id in bob.peers.value)
        assertTrue(bob.messages.value[alice.id].isNullOrEmpty())

        // Someone bob added himself gets through, whoever dials.
        bob.addContact(alice.id)
        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "et maintenant ?")
        bob.awaitMessage(alice.id) { it.text == "et maintenant ?" }
        assertTrue(bob.peers.value[alice.id]!!.isContact)
    }

    /**
     * A door of [node]'s own, as each of its onion addresses has one: those who come through it
     * are held to what it is for. Returns the way to it.
     */
    private fun doorOf(node: P2pNode, expected: String? = null, invited: Boolean = false): Route {
        val server = ServerSocket(0)
        scope.coroutineContext[kotlinx.coroutines.Job]!!.invokeOnCompletion { server.close() }
        thread(isDaemon = true) {
            while (true) {
                val client = try {
                    server.accept()
                } catch (_: IOException) {
                    return@thread
                }
                thread(isDaemon = true) {
                    runBlocking { node.accept(SocketDuplex(client), Transport.TOR, expected, invited) }
                }
            }
        }
        return TcpRoute(Endpoint("127.0.0.1", server.localPort), Transport.TOR)
    }

    @Test
    fun `a contact is told the address made for it, the others are not`(): Unit = runBlocking {
        val carol = node("Carol")
        try {
            val told = CopyOnWriteArrayList<Pair<String, String>>()
            bob.onAddressTold = { peerId, onion -> told += peerId to onion }
            bob.announceOnion(null, bobInvite)
            bob.addContact(alice.id)
            bob.addContact(carol.id)
            alice.connect(routeTo(bob))
            carol.connect(routeTo(bob))
            bob.awaitState(alice.id, LinkState.CONNECTED)
            bob.awaitState(carol.id, LinkState.CONNECTED)

            // Given while the link is open: told at once, and to nobody else.
            bob.setOwnAddress(alice.id, bobOnion)
            val known = withTimeout(5_000) { alice.peers.first { it[bob.id]?.onion == bobOnion } }[bob.id]!!
            assertEquals(bobInvite, known.invite)
            withTimeout(5_000) { while ((alice.id to bobOnion) !in told) delay(20) }
            delay(300)
            assertNull(carol.peers.value[bob.id]?.onion)
            assertTrue(told.none { it.first == carol.id })

            // Given before the link opens: told when it does.
            val carols = "e".repeat(56)
            carol.stop()
            bob.awaitState(carol.id, LinkState.DISCONNECTED)
            bob.setOwnAddress(carol.id, carols)
            val again = node("Dave")
            try {
                bob.addContact(again.id)
                bob.setOwnAddress(again.id, carols)
                again.connect(routeTo(bob))
                withTimeout(5_000) { again.peers.first { it[bob.id]?.onion == carols } }
                assertEquals(bobOnion, alice.peers.value[bob.id]?.onion)
            } finally {
                again.stop()
            }

            // Taken back: the address everyone may be told, if there is one, is all that is left.
            bob.setOwnAddress(alice.id, null)
            bob.announceOnion("f".repeat(56), bobInvite)
            withTimeout(5_000) { alice.peers.first { it[bob.id]?.onion == "f".repeat(56) } }
        } finally {
            carol.stop()
        }
    }

    @Test
    fun `at the door of one contact nobody else gets in`(): Unit = runBlocking {
        val carol = node("Carol")
        try {
            bob.addContact(alice.id)
            bob.addContact(carol.id)
            val door = doorOf(bob, expected = alice.id)

            try {
                carol.connect(door)
            } catch (_: IOException) {
                // Turned away during the handshake or right after: either way no link.
            }
            delay(300)
            assertEquals(LinkState.DISCONNECTED, bob.peers.value[carol.id]?.state)

            alice.connect(door)
            bob.awaitState(alice.id, LinkState.CONNECTED)
            alice.sendText(bob.id, "c'est moi")
            bob.awaitMessage(alice.id) { it.text == "c'est moi" }
        } finally {
            carol.stop()
        }
    }

    @Test
    fun `a way handed out on purpose lets a stranger ask while invitations are closed`(): Unit = runBlocking {
        bob.acceptsRequests = false
        val door = doorOf(bob, invited = true)

        alice.connect(door)
        withTimeout(5_000) { bob.peers.first { it[alice.id]?.isRequest == true } }
        // Still only a request: nothing is told, nothing is trusted, until bob says yes.
        assertFalse(bob.peers.value[alice.id]!!.isContact)
        alice.sendText(bob.id, "bonjour")
        bob.awaitMessage(alice.id) { it.text == "bonjour" }

        bob.block(alice.id)
        try {
            alice.connect(door)
        } catch (_: IOException) {
        }
        delay(300)
        assertFalse(alice.id in bob.peers.value)
    }

    /** Someone holding [signer]'s key who links to Alice, then stops reading: a phone asleep. */
    private fun asleep(signer: Signer): Socket {
        val socket = Socket("127.0.0.1", alice.start())
        PeerLink.open(SocketDuplex(socket), Transport.LAN, signer, NoiseKeyPair.generate(), "Bob", initiatedByUs = true, now = 0)
        return socket
    }

    @Test
    fun `a message that was deleted here does not come back when its sender offers it again`(): Unit = runBlocking {
        val signer = Keys.generate()
        val bobId = Keys.fingerprint(signer.publicKey)
        alice.addContact(bobId)
        val socket = Socket("127.0.0.1", alice.start())
        try {
            val link = PeerLink.open(SocketDuplex(socket), Transport.LAN, signer, NoiseKeyPair.generate(), "Bob", initiatedByUs = true, now = 0)
            alice.awaitState(bobId, LinkState.CONNECTED)
            link.send(Frame.Text("m1", "un", 1L, null, null, null))
            alice.awaitMessage(bobId) { it.text == "un" }
            alice.deleteMessage(bobId, "m1", outgoing = false)
            withTimeout(5_000) { alice.gone.first { "m1" in it[bobId].orEmpty() } }
            // Bob never heard that it arrived: he offers it again, then writes something else.
            link.send(Frame.Text("m1", "un", 1L, null, null, null))
            link.send(Frame.Text("m2", "deux", 2L, null, null, null))
            alice.awaitMessage(bobId) { it.text == "deux" }
            assertEquals(listOf("deux"), alice.messages.value[bobId]!!.map { it.text })
        } finally {
            socket.close()
        }
    }

    @Test
    fun `words too long to ever leave are not taken, and keep nothing from leaving`(): Unit = runBlocking {
        befriend(alice, bob)
        alice.sendText(bob.id, "x".repeat(P2pNode.MAX_TEXT + 1))
        assertTrue(alice.messages.value[bob.id].isNullOrEmpty())
        alice.sendText(bob.id, "x".repeat(P2pNode.MAX_TEXT))
        alice.sendText(bob.id, "court")
        bob.awaitMessage(alice.id) { it.text == "court" }
        bob.awaitMessage(alice.id) { it.text.length == P2pNode.MAX_TEXT }
        assertEquals(2, bob.messages.value[alice.id]!!.size)
    }

    @Test
    fun `those who dial in and say nothing keep nothing from being sent`(): Unit = runBlocking {
        alice.connect(routeTo(bob))
        val port = alice.start()
        val mute = List(100) { Socket("127.0.0.1", port) }
        try {
            // Long enough for each of them to be waited on.
            delay(500)
            alice.sendText(bob.id, "toujours là")
            bob.awaitMessage(alice.id) { it.text == "toujours là" }
            bob.sendText(alice.id, "moi aussi")
            alice.awaitMessage(bob.id) { it.text == "moi aussi" }
        } finally {
            mute.forEach { it.close() }
        }
    }

    @Test
    fun `a message sent to a peer that fell asleep is sent again once it is back`(): Unit = runBlocking {
        val bobSigner = Keys.generate()
        val bobId = Keys.fingerprint(bobSigner.publicKey)
        val sleeping = asleep(bobSigner)
        alice.awaitState(bobId, LinkState.CONNECTED)

        alice.sendText(bobId, "tu dors ?")
        // It left, as far as Alice can tell, and nobody confirmed it.
        assertEquals(ChatMessage.Status.SENT, alice.awaitMessage(bobId) { it.text == "tu dors ?" }.status)

        sleeping.close()
        alice.awaitMessage(bobId) { it.status == ChatMessage.Status.FAILED }

        val bobAwake = P2pNode(bobSigner, "Bob", scope)
        try {
            bobAwake.connect(routeTo(alice))
            bobAwake.awaitMessage(alice.id) { it.text == "tu dors ?" }
            alice.awaitMessage(bobId) { it.status == ChatMessage.Status.DELIVERED }
        } finally {
            bobAwake.stop()
        }
    }

    @Test
    fun `checking the links closes one whose peer no longer answers, and keeps a live one`(): Unit = runBlocking {
        val sleeperSigner = Keys.generate()
        val sleeperId = Keys.fingerprint(sleeperSigner.publicKey)
        val sleeping = asleep(sleeperSigner)
        alice.connect(routeTo(bob))
        alice.awaitState(sleeperId, LinkState.CONNECTED)
        try {
            alice.checkLinks()
            alice.awaitState(sleeperId, LinkState.DISCONNECTED)
            assertEquals(LinkState.CONNECTED, alice.peers.value[bob.id]?.state)
        } finally {
            sleeping.close()
        }
    }

    @Test
    fun `a peer that reconnects replaces its dead link`(): Unit = runBlocking {
        val bobSigner = Keys.generate()
        val bobBefore = P2pNode(bobSigner, "Bob", scope)
        val toAlice = routeTo(alice)
        bobBefore.connect(toAlice)
        alice.awaitState(bobBefore.id, LinkState.CONNECTED)

        // Bob comes back as a new process: same key, fresh connection.
        val bobAfter = P2pNode(bobSigner, "Bob", scope)
        try {
            bobAfter.connect(toAlice)
            bobAfter.sendText(alice.id, "de retour")
            alice.awaitMessage(bobAfter.id) { it.text == "de retour" }
            alice.sendText(bobAfter.id, "bien reçu")
            bobAfter.awaitMessage(alice.id) { it.text == "bien reçu" }
        } finally {
            bobBefore.stop()
            bobAfter.stop()
        }
    }

    @Test
    fun `a stranger out of reach is forgotten, a contact is kept`(): Unit = runBlocking {
        val carol = Keys.fingerprint(Keys.generate().publicKey)
        alice.onPeerDiscovered(carol, "Carol", deadRoute())
        alice.onPeerLost(carol, Transport.LAN)
        assertFalse(alice.peers.value.containsKey(carol))

        alice.connect(routeTo(bob))
        // Bob can only close a link he has finished accepting.
        bob.awaitState(alice.id, LinkState.CONNECTED)
        bob.stop()
        alice.awaitState(bob.id, LinkState.DISCONNECTED)
        alice.onPeerLost(bob.id, Transport.LAN)
        assertTrue(alice.peers.value.containsKey(bob.id))

        val dave = Keys.fingerprint(Keys.generate().publicKey)
        alice.addContact(dave)
        alice.onPeerDiscovered(dave, "Dave", deadRoute())
        alice.onPeerLost(dave, Transport.LAN)
        assertEquals("Dave", alice.peers.value[dave]?.name)
    }

    @Test
    fun `a contact added by its id is verified and stays so once connected, a mere caller is not`(): Unit = runBlocking {
        alice.addContact(bob.id, verified = true)
        assertEquals(bob.id.take(8), alice.peers.value[bob.id]!!.name)
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        assertTrue(alice.connectTo(bob.id))

        val bobSeenByAlice = alice.awaitState(bob.id, LinkState.CONNECTED)
        assertTrue(bobSeenByAlice.isVerified)
        assertEquals("Bob", bobSeenByAlice.name)
        val aliceSeenByBob = bob.awaitState(alice.id, LinkState.CONNECTED)
        assertTrue(aliceSeenByBob.isRequest)
        assertFalse(aliceSeenByBob.isVerified)

        bob.setVerified(alice.id, true)
        assertTrue(bob.peers.value[alice.id]!!.isVerified)
        bob.setVerified(alice.id, false)
        assertFalse(bob.peers.value[alice.id]!!.isVerified)
    }

    @Test
    fun `a removed contact loses its link, its conversation and its trust`(): Unit = runBlocking {
        alice.addContact(bob.id, verified = true)
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        alice.sendText(bob.id, "salut")
        alice.awaitMessage(bob.id) { it.status == ChatMessage.Status.DELIVERED }

        alice.removeContact(bob.id)

        // Still in reach, so still listed, but as a stranger.
        val stranger = alice.peers.value[bob.id]!!
        assertFalse(stranger.isContact)
        assertFalse(stranger.isVerified)
        assertEquals(LinkState.DISCONNECTED, stranger.state)
        assertTrue(alice.messages.value[bob.id].isNullOrEmpty())
        bob.awaitState(alice.id, LinkState.DISCONNECTED)

        alice.onPeerLost(bob.id, Transport.LAN)
        assertFalse(bob.id in alice.peers.value)

        // Out of reach, a contact goes at once.
        alice.addContact(bob.id)
        alice.removeContact(bob.id)
        assertFalse(bob.id in alice.peers.value)
    }

    @Test
    fun `a node does not list or connect to itself`(): Unit = runBlocking {
        val self = routeTo(alice)
        alice.onPeerDiscovered(alice.id, "Alice", self)
        alice.addContact(alice.id)
        assertTrue(alice.peers.value.isEmpty())
        assertTrue(runCatching { alice.connect(self) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `an id is the fingerprint of the key, so it cannot be borrowed`(): Unit = runBlocking {
        // Mallory announces Bob's key, hence Bob's id, but cannot sign with it.
        val mallory = object : Signer {
            private val own = Keys.generate()
            override val publicKey = Keys.generate().publicKey.also { bobKey = it }
            override fun sign(data: ByteArray) = own.sign(data)
        }
        val impostor = P2pNode(mallory, "Bob", scope)
        assertEquals(Keys.fingerprint(bobKey), impostor.id)

        // Alice is who she says, so the impostor's side opens; Alice's side refuses and hangs up.
        runCatching { impostor.connect(routeTo(alice)) }

        impostor.awaitState(alice.id, LinkState.DISCONNECTED)
        assertTrue(alice.peers.value.isEmpty())
        impostor.sendText(alice.id, "c'est Bob, promis")
        assertTrue(alice.messages.value.isEmpty())
        impostor.stop()
    }

    private lateinit var bobKey: ByteArray

    @Test
    fun `keys sign and verify, and ids are stable and distinct`() {
        val signer = Keys.generate()
        val statement = Keys.statement("test", byteArrayOf(1, 2), byteArrayOf(3))
        val signature = signer.sign(statement)

        assertTrue(Keys.verify(signer.publicKey, statement, signature))
        assertFalse(Keys.verify(signer.publicKey, Keys.statement("autre", byteArrayOf(1, 2), byteArrayOf(3)), signature))
        assertFalse(Keys.verify(signer.publicKey, Keys.statement("test", byteArrayOf(1), byteArrayOf(2, 3)), signature))
        assertFalse(Keys.verify(Keys.generate().publicKey, statement, signature))
        assertFalse(Keys.verify(byteArrayOf(1, 2, 3), statement, signature))

        assertEquals(Keys.fingerprint(signer.publicKey), Keys.fingerprint(signer.publicKey))
        assertNotEquals(Keys.fingerprint(signer.publicKey), Keys.fingerprint(Keys.generate().publicKey))
        assertFalse(Keys.isValidId("pas un identifiant"))
    }

    @Test
    fun `frames survive the wire, unknown types are tolerated, absurd lengths are refused`() {
        val frames = listOf(
            Frame.Text("m1", "texte\navec \"guillemets\" 🙂", 1234L),
            Frame.Ack("m1"),
            Frame.Ping,
            Frame.Pong,
            Frame.Unknown("future"),
        )
        assertEquals(frames, frames.map { Wire.decode(Wire.encode(it)) })
        assertTrue(runCatching { Wire.decode("pas du json".toByteArray()) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `someone who dials in is a request until accepted, and is not called back before`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "bonjour")
        bob.awaitMessage(alice.id) { it.text == "bonjour" }
        assertTrue(bob.peers.value[alice.id]!!.isRequest)

        // Out of reach and back: still asking, kept, and bob does not dial on his own.
        alice.stop()
        bob.awaitState(alice.id, LinkState.DISCONNECTED)
        bob.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        assertFalse(bob.connectTo(alice.id))
        bob.onPeerLost(alice.id, Transport.LAN)
        assertTrue(bob.peers.value[alice.id]!!.isRequest)

        bob.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        bob.acceptRequest(alice.id)
        val accepted = bob.awaitState(alice.id, LinkState.CONNECTED)
        assertTrue(accepted.isContact && !accepted.isRequest)
    }

    @Test
    fun `a request stays one however often they dial, whatever they send and whatever is dialed here`(): Unit = runBlocking {
        alice.start()
        alice.addContact(bob.id)
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        alice.announceOnion("a".repeat(56))
        repeat(3) {
            assertTrue(alice.connectTo(bob.id))
            alice.sendText(bob.id, "coucou $it")
            bob.awaitMessage(alice.id) { message -> message.text == "coucou $it" }
            bob.dialContacts()
            bob.checkLinks()
            assertTrue(bob.peers.value[alice.id]!!.isRequest)
            assertFalse(bob.peers.value[alice.id]!!.isContact)
            alice.stop()
            bob.awaitState(alice.id, LinkState.DISCONNECTED)
            assertFalse(bob.connectTo(alice.id))
            alice.start()
        }
        assertTrue(bob.peers.value[alice.id]!!.isRequest)
    }

    @Test
    fun `writing back to a request accepts it`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        bob.awaitState(alice.id, LinkState.CONNECTED)

        bob.sendText(alice.id, "oui ?")

        assertEquals("oui ?", alice.awaitMessage(bob.id) { !it.outgoing }.text)
        assertTrue(bob.peers.value[alice.id]!!.isContact)
        assertFalse(bob.peers.value[alice.id]!!.isRequest)
    }

    @Test
    fun `a request can only leave a few short messages`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "x".repeat(P2pNode.MAX_REQUEST_TEXT + 1))
        repeat(P2pNode.MAX_REQUEST_MESSAGES + 3) { alice.sendText(bob.id, "message $it") }
        // Confirmed by bob one after the other: once the last kept one is, the rest was seen.
        alice.awaitMessage(bob.id) { it.text == "message ${P2pNode.MAX_REQUEST_MESSAGES - 1}" && it.status == ChatMessage.Status.DELIVERED }
        delay(300)

        val kept = bob.messages.value[alice.id].orEmpty()
        assertEquals((0 until P2pNode.MAX_REQUEST_MESSAGES).map { "message $it" }, kept.map { it.text })
        // What was not kept was not confirmed either.
        val unconfirmed = alice.messages.value[bob.id].orEmpty().filter { it.status != ChatMessage.Status.DELIVERED }
        assertEquals(4, unconfirmed.size)

        // Once accepted, what was turned away comes through when offered again.
        bob.acceptRequest(alice.id)
        alice.stop()
        bob.awaitState(alice.id, LinkState.DISCONNECTED)
        alice.start()
        alice.connect(routeTo(bob))
        bob.awaitMessage(alice.id) { it.text == "message ${P2pNode.MAX_REQUEST_MESSAGES + 2}" }
    }

    @Test
    fun `a blocked peer is cut off, forgotten and refused, until unblocked`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "bonjour")
        bob.awaitMessage(alice.id) { it.text == "bonjour" }

        bob.block(alice.id)

        assertEquals(mapOf(alice.id to "Alice"), bob.blocked.value)
        assertFalse(alice.id in bob.peers.value)
        assertTrue(bob.messages.value[alice.id].isNullOrEmpty())
        alice.awaitState(bob.id, LinkState.DISCONNECTED)

        // Dialing again proves who it is, and that is as far as it gets.
        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "tu es là ?")
        alice.awaitState(bob.id, LinkState.DISCONNECTED)
        delay(300)
        assertFalse(alice.id in bob.peers.value)
        assertTrue(bob.messages.value[alice.id].isNullOrEmpty())
        assertTrue(alice.messages.value[bob.id].orEmpty().none { it.status == ChatMessage.Status.DELIVERED && it.text == "tu es là ?" })
        // Seen nearby: not listed either, and nothing bob writes goes to it.
        bob.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        assertFalse(alice.id in bob.peers.value)
        bob.sendText(alice.id, "non")
        assertTrue(bob.messages.value[alice.id].isNullOrEmpty())

        bob.unblock(alice.id)
        assertTrue(bob.blocked.value.isEmpty())
        alice.connect(routeTo(bob))
        assertTrue(bob.awaitState(alice.id, LinkState.CONNECTED).isRequest)
    }

    @Test
    fun `adding someone by hand unblocks them`(): Unit = runBlocking {
        bob.block(alice.id)
        bob.addContact(alice.id, "Alice", verified = true)
        assertTrue(bob.blocked.value.isEmpty())
        assertTrue(bob.peers.value[alice.id]!!.isContact)
    }

    @Test
    fun `no more than so many requests wait at once`(): Unit = runBlocking {
        val port = bob.start()
        val strangers = List(P2pNode.MAX_REQUESTS + 1) { P2pNode(Keys.generate(), "Stranger $it", scope) }
        try {
            for (stranger in strangers.dropLast(1)) {
                stranger.connect(TcpRoute(Endpoint("127.0.0.1", port), Transport.LAN))
                bob.awaitState(stranger.id, LinkState.CONNECTED)
            }
            val late = strangers.last()
            late.connect(TcpRoute(Endpoint("127.0.0.1", port), Transport.LAN))
            late.awaitState(bob.id, LinkState.DISCONNECTED)
            assertFalse(late.id in bob.peers.value)
            assertEquals(P2pNode.MAX_REQUESTS, bob.peers.value.values.count { it.isRequest })
            // A contact is not a stranger: there is always room for one.
            bob.addContact(alice.id)
            alice.connect(routeTo(bob))
            assertTrue(bob.awaitState(alice.id, LinkState.CONNECTED).isContact)
        } finally {
            strangers.forEach { it.stop() }
        }
    }

    @Test
    fun `messages posted in a burst show, leave and arrive in the order written`(): Unit = runBlocking {
        alice.addContact(bob.id)
        bob.addContact(alice.id)
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        val texts = List(60) { "message $it" }

        // No link yet: the first ones wait for it while the others pile up behind.
        for (text in texts) alice.post(bob.id, text)

        assertEquals(texts, alice.messages.value[bob.id].orEmpty().map { it.text })
        bob.awaitMessage(alice.id) { it.text == texts.last() }
        assertEquals(texts, bob.messages.value[alice.id].orEmpty().map { it.text })
        withTimeout(5_000) {
            alice.messages.first { all -> all[bob.id].orEmpty().all { it.status == ChatMessage.Status.DELIVERED } }
        }
    }

    @Test
    fun `a nickname shows in place of the name a contact gives itself, and survives a new link`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        alice.setNickname(bob.id, "  Robert  ")
        assertEquals("Robert", alice.peers.value[bob.id]!!.shownName)
        assertEquals("Bob", alice.peers.value[bob.id]!!.name)

        // Bob must have the link before he can close it.
        bob.awaitState(alice.id, LinkState.CONNECTED)
        bob.stop()
        alice.awaitState(bob.id, LinkState.DISCONNECTED)
        alice.connect(routeTo(bob))
        assertEquals("Robert", alice.awaitState(bob.id, LinkState.CONNECTED).shownName)

        alice.setNickname(bob.id, " ")
        assertEquals("Bob", alice.peers.value[bob.id]!!.shownName)
    }

    private suspend fun P2pNode.awaitTexts(peerId: String, texts: List<String>) = withTimeout(5_000) {
        messages.first { all -> all[peerId].orEmpty().filterNot { it.timerNote || it.deleted }.map { it.text } == texts }
    }

    private suspend fun P2pNode.awaitNoDeletion() = withTimeout(5_000) { deletions.first { it.isEmpty() } }

    /** Alice and Bob, contacts of each other, with a conversation of three messages. */
    private suspend fun conversation() {
        alice.addContact(bob.id)
        bob.addContact(alice.id)
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        bob.onPeerDiscovered(alice.id, "Alice", routeTo(alice))
        alice.sendText(bob.id, "un")
        bob.awaitMessage(alice.id) { it.text == "un" }
        bob.sendText(alice.id, "deux")
        alice.awaitMessage(bob.id) { it.text == "deux" }
        alice.sendText(bob.id, "trois")
        bob.awaitMessage(alice.id) { it.text == "trois" }
        alice.awaitTexts(bob.id, listOf("un", "deux", "trois"))
        bob.awaitTexts(alice.id, listOf("un", "deux", "trois"))
    }

    @Test
    fun `seen one by one, each message starts counting when it is its turn`(): Unit = runBlocking {
        conversation()
        val all = bob.messages.value[alice.id].orEmpty()
        val first = all.first { !it.outgoing }
        assertTrue(all.filterNot { it.outgoing }.none { it.seen })

        bob.markSeen(alice.id) { it.id == first.id && !it.outgoing }

        val after = bob.messages.value[alice.id].orEmpty()
        assertEquals(listOf(first.id), after.filter { !it.outgoing && it.seen }.map { it.id })
        // The rest once the whole conversation is seen.
        bob.markSeen(alice.id)
        assertTrue(bob.messages.value[alice.id].orEmpty().all { it.seen })
    }

    @Test
    fun `hiding what a contact writes is this device's own business, and can be left to the usual`() {
        alice.addContact(bob.id)
        assertEquals(null, alice.peers.value[bob.id]?.veil)
        alice.setVeil(bob.id, true)
        assertEquals(true, alice.peers.value[bob.id]?.veil)
        alice.setVeil(bob.id, null)
        assertEquals(null, alice.peers.value[bob.id]?.veil)
    }

    @Test
    fun `a conversation that is cleared goes from here, and what was written here from there too`(): Unit = runBlocking {
        conversation()
        bob.sendText(alice.id, "quatre")
        alice.awaitTexts(bob.id, listOf("un", "deux", "trois", "quatre"))
        alice.clearConversation(bob.id)

        assertTrue(alice.messages.value[bob.id].orEmpty().isEmpty())
        // What Bob wrote is his: it stays with him. Nothing says, line by line, what went.
        withTimeout(5_000) { bob.messages.first { all -> all[alice.id].orEmpty().map { it.text } == listOf("deux", "quatre") } }
        alice.awaitNoDeletion()
        // What is written next is where it starts again.
        alice.sendText(bob.id, "cinq")
        bob.awaitTexts(alice.id, listOf("deux", "quatre", "cinq"))
        alice.awaitTexts(bob.id, listOf("cinq"))
    }

    @Test
    fun `a message deleted by its author leaves a line that says so on both sides`(): Unit = runBlocking {
        conversation()
        alice.react(bob.id, alice.messages.value[bob.id]!!.first { it.text == "un" }.id, outgoing = true, "\uD83D\uDC4D")
        val message = alice.messages.value[bob.id]!!.first { it.text == "un" }
        alice.deleteMessage(bob.id, message.id, message.outgoing)

        assertEquals(listOf("deux", "trois"), alice.texts(bob.id))
        bob.awaitTexts(alice.id, listOf("deux", "trois"))
        alice.awaitNoDeletion()
        // Where it was, and when: nothing of what it said, or of what was put on it.
        for ((node, peer) in listOf(alice to bob, bob to alice)) {
            val line = node.messages.value[peer.id]!!.first()
            assertTrue(line.deleted && line.isLine)
            assertEquals(message.id, line.id)
            assertEquals(message.timestamp, alice.messages.value[bob.id]!!.first().timestamp)
            assertEquals("", line.text)
            assertNull(line.reaction)
            assertNull(line.peerReaction)
        }
        // Sent again by a device that never heard it arrived, it does not come back.
        assertEquals(3, bob.messages.value[alice.id]!!.size)
        // The line itself goes from where it is deleted, and nobody is told.
        alice.deleteMessage(bob.id, message.id, outgoing = true)
        assertEquals(2, alice.messages.value[bob.id]!!.size)
        assertTrue(alice.deletions.value.isEmpty())
        bob.sendText(alice.id, "quatre")
        alice.awaitTexts(bob.id, listOf("deux", "trois", "quatre"))
        assertTrue(bob.messages.value[alice.id]!!.first().deleted)
    }

    @Test
    fun `a message deleted by whoever received it goes from their device alone`(): Unit = runBlocking {
        conversation()
        val message = bob.messages.value[alice.id]!!.first { it.text == "trois" }
        assertFalse(message.outgoing)
        bob.deleteMessage(alice.id, message.id, message.outgoing)

        assertEquals(listOf("un", "deux"), bob.messages.value[alice.id]!!.map { it.text })
        // Its writer is told nothing, and keeps it.
        assertTrue(bob.deletions.value.isEmpty())
        bob.sendText(alice.id, "quatre")
        alice.awaitTexts(bob.id, listOf("un", "deux", "trois", "quatre"))
    }

    @Test
    fun `a peer that asks for a message written here to be deleted is not obeyed`(): Unit = runBlocking {
        conversation()
        // What a version from before did, or an app that is not this one does: Bob asks
        // Alice to delete "un", which she wrote.
        val message = bob.messages.value[alice.id]!!.first { it.text == "un" }
        bob.restoreDeletions(mapOf(alice.id to listOf(Deletion(message.id, outgoing = false))))
        bob.sendText(alice.id, "quatre")

        // Answered, so that it is not asked for ever; and not done.
        bob.awaitNoDeletion()
        alice.awaitTexts(bob.id, listOf("un", "deux", "trois", "quatre"))
    }

    @Test
    fun `a message changed within the minute reads the new way on both sides`(): Unit = runBlocking {
        conversation()
        val message = alice.messages.value[bob.id]!!.first { it.text == "trois" }
        assertTrue(alice.edit(bob.id, message.id, "trois !"))

        val there = bob.awaitMessage(alice.id) { it.text == "trois !" }
        assertTrue(there.edited)
        assertEquals(message.id, there.id)
        val here = alice.awaitMessage(bob.id) { it.text == "trois !" && it.unedited == null }
        assertTrue(here.edited)
        assertEquals(3, bob.messages.value[alice.id]!!.size)

        // Only one's own words: not what the other wrote, and nothing blank.
        val theirs = alice.messages.value[bob.id]!!.first { it.text == "deux" }
        assertFalse(alice.edit(bob.id, theirs.id, "autre chose"))
        assertFalse(alice.edit(bob.id, message.id, "  "))
        assertEquals(listOf("un", "deux", "trois !"), alice.texts(bob.id))
    }

    @Test
    fun `past the minute a message stays as written, and a change that arrives too late is put back`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        try {
            befriend(carol, dave)
            carol.sendText(dave.id, "tot")
            dave.awaitMessage(carol.id) { it.text == "tot" }
            val early = carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.DELIVERED }
            ahead = ChatMessage.EDIT_WINDOW_MS + 1_000
            assertFalse(carol.edit(dave.id, early.id, "trop tard"))

            // Changed in time, but Dave is away, and stays away for too long.
            carol.sendText(dave.id, "avant")
            dave.awaitMessage(carol.id) { it.text == "avant" }
            val late = carol.awaitMessage(dave.id) { it.text == "avant" && it.status == ChatMessage.Status.DELIVERED }
            dave.stop()
            carol.awaitState(dave.id, LinkState.DISCONNECTED)
            carol.onPeerLost(dave.id, Transport.LAN)
            assertTrue(carol.edit(dave.id, late.id, "apres"))
            assertEquals("avant", carol.messages.value[dave.id]!!.first { it.id == late.id }.unedited)
            ahead += 10 * 60_000

            carol.connect(routeTo(dave))
            val back = carol.awaitMessage(dave.id) { it.id == late.id && it.unedited == null }
            assertEquals("avant", back.text)
            assertFalse(back.edited)
            assertEquals(listOf("tot", "avant"), dave.texts(carol.id))
            assertFalse(dave.messages.value[carol.id]!!.any { it.edited })
        } finally {
            stopTimed()
        }
    }

    @Test
    fun `a change of timer is written in the conversation on both sides, and goes like a message of then`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        try {
            befriend(carol, dave)
            val timer = MessageTimer(sentMs = 60_000)
            carol.setTimer(dave.id, timer)
            val hers = carol.messages.value[dave.id]!!.single()
            assertTrue(hers.timerNote && hers.outgoing && hers.isLine)
            assertEquals(timer, hers.timer)
            val his = dave.awaitMessage(carol.id) { it.timerNote }
            assertFalse(his.outgoing)
            assertEquals(timer, his.timer)
            // A line is not something written: nothing is put on it, and nothing answers it.
            dave.react(carol.id, his.id, outgoing = false, "\uD83D\uDC4D")
            assertNull(dave.messages.value[carol.id]!!.single().reaction)

            ahead = 61_000
            carol.expire()
            dave.expire()
            assertTrue(carol.messages.value[dave.id].orEmpty().isEmpty())
            assertTrue(dave.messages.value[carol.id].orEmpty().isEmpty())
            assertTrue(dave.deletions.value.isEmpty())

            // Turned off, it is said too, and that stays.
            dave.setTimer(carol.id, null)
            val off = carol.awaitMessage(dave.id) { it.timerNote }
            assertNull(off.timer)
            assertNull(off.expiresAt)
            // Deleted by whoever reads it, it goes from there alone and nobody is told.
            carol.deleteMessage(dave.id, off.id, off.outgoing)
            val own = dave.messages.value[carol.id]!!.single { it.timerNote }
            dave.deleteMessage(carol.id, own.id, own.outgoing)
            assertTrue(dave.deletions.value.isEmpty())
        } finally {
            stopTimed()
        }
    }

    @Test
    fun `what says that a screen was captured goes like a message, once seen`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        try {
            befriend(carol, dave)
            carol.setTimer(dave.id, MessageTimer(seenMs = 60_000))
            dave.awaitTimer(carol.id, MessageTimer(seenMs = 60_000))
            carol.postCapture(dave.id, Capture.SCREENSHOT_BLOCKED)
            val told = dave.awaitMessage(carol.id) { it.capture != null }
            assertEquals(MessageTimer(seenMs = 60_000), told.timer)
            carol.awaitMessage(dave.id) { it.capture != null && it.status == ChatMessage.Status.DELIVERED }

            dave.markSeen(carol.id)
            ahead = 61_000
            dave.expire()
            carol.expire()
            assertTrue(dave.messages.value[carol.id].orEmpty().isEmpty())
            // Told by the one who saw it, like any message written to go then.
            withTimeout(5_000) { carol.messages.first { it[dave.id].orEmpty().isEmpty() } }
            dave.awaitNoDeletion()
        } finally {
            stopTimed()
        }
    }

    @Test
    fun `with cover traffic on, nothing travels now and then, to contacts alone`(): Unit = runBlocking {
        conversation()
        assertEquals(0, bob.coverSeen)
        alice.coverPauseMs = 10L..30L
        alice.cover = true
        withTimeout(5_000) { while (bob.coverSeen < 3) delay(20) }
        // Bob's is off: he answers each, and sends none of his own.
        assertEquals(0, alice.coverSeen)
        alice.cover = false
        delay(200)
        val seen = bob.coverSeen
        delay(300)
        assertEquals(seen, bob.coverSeen)
        // Messages go on as before.
        alice.sendText(bob.id, "quatre")
        bob.awaitTexts(alice.id, listOf("un", "deux", "trois", "quatre"))
    }

    @Test
    fun `only the message meant is deleted, when both sides happen to use the same id`(): Unit = runBlocking {
        conversation()
        // Each side numbers its own messages: Bob's "deux" is told apart from anything of
        // Alice's by who wrote it, not by its id alone.
        val message = alice.messages.value[bob.id]!!.first { it.text == "deux" }
        alice.deleteMessage(bob.id, message.id, !message.outgoing)
        assertEquals(3, alice.messages.value[bob.id]!!.size)
        assertTrue(alice.deletions.value.isEmpty())
    }

    @Test
    fun `a deletion made while the peer is away reaches it at the next link`(): Unit = runBlocking {
        conversation()
        bob.stop()
        alice.awaitState(bob.id, LinkState.DISCONNECTED)
        alice.onPeerLost(bob.id, Transport.LAN)
        val message = alice.messages.value[bob.id]!!.first { it.text == "un" }
        alice.deleteMessage(bob.id, message.id, message.outgoing)

        assertEquals(listOf("deux", "trois"), alice.texts(bob.id))
        assertEquals(listOf(Deletion(message.id, true)), alice.deletions.value[bob.id])
        assertEquals(3, bob.messages.value[alice.id]!!.size)

        // What a restart would bring back: the deletion still waits.
        val waiting = alice.deletions.value
        alice.restoreDeletions(waiting)
        alice.connect(routeTo(bob))
        bob.awaitTexts(alice.id, listOf("deux", "trois"))
        alice.awaitNoDeletion()
    }

    @Test
    fun `a message is not dated later than now, nor earlier than the one before it`(): Unit = runBlocking {
        var clock = System.currentTimeMillis() + 86_400_000L
        val liar = P2pNode(Keys.generate(), "Liar", scope) { clock }
        try {
            bob.addContact(liar.id)
            liar.addContact(bob.id)
            bob.start()
            liar.connect(routeTo(bob))

            val before = System.currentTimeMillis()
            liar.sendText(bob.id, "demain")
            val first = bob.awaitMessage(liar.id) { it.text == "demain" }
            assertTrue(first.timestamp in before..System.currentTimeMillis())

            clock = 946_684_800_000L
            liar.sendText(bob.id, "an 2000")
            val second = bob.awaitMessage(liar.id) { it.text == "an 2000" }
            assertEquals(first.timestamp, second.timestamp)

            // An honest clock is taken at its word.
            clock = System.currentTimeMillis()
            val honest = clock
            liar.sendText(bob.id, "maintenant")
            assertEquals(honest, bob.awaitMessage(liar.id) { it.text == "maintenant" }.timestamp)
        } finally {
            liar.stop()
        }
    }

    @Test
    fun `a message deleted before it could leave never arrives`(): Unit = runBlocking {
        alice.addContact(bob.id)
        bob.addContact(alice.id)
        alice.sendText(bob.id, "regretté")
        val message = alice.awaitMessage(bob.id) { it.status == ChatMessage.Status.FAILED }
        alice.deleteMessage(bob.id, message.id, message.outgoing)

        // Bob comes within reach: the next message finds its own way to him.
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        alice.sendText(bob.id, "gardé")
        bob.awaitMessage(alice.id) { it.text == "gardé" }
        alice.awaitNoDeletion()
        assertEquals(listOf("gardé"), bob.messages.value[alice.id]!!.map { it.text })
    }

    @Test
    fun `someone who only asked to be a contact is not told about a deletion`(): Unit = runBlocking {
        bob.start()
        alice.connect(routeTo(bob))
        alice.sendText(bob.id, "bonjour")
        val message = bob.awaitMessage(alice.id) { it.text == "bonjour" }
        assertTrue(bob.peers.value[alice.id]!!.isRequest)
        bob.deleteMessage(alice.id, message.id, message.outgoing)

        assertTrue(bob.messages.value[alice.id]!!.isEmpty())
        assertTrue(bob.deletions.value.isEmpty())
        alice.sendText(bob.id, "encore")
        bob.awaitMessage(alice.id) { it.text == "encore" }
        assertEquals(listOf("bonjour", "encore"), alice.messages.value[bob.id]!!.map { it.text })
    }

    @Test
    fun `removing or blocking a contact drops the deletions meant for it`(): Unit = runBlocking {
        conversation()
        bob.stop()
        alice.awaitState(bob.id, LinkState.DISCONNECTED)
        alice.onPeerLost(bob.id, Transport.LAN)
        val message = alice.messages.value[bob.id]!!.first()
        alice.deleteMessage(bob.id, message.id, message.outgoing)
        assertFalse(alice.deletions.value.isEmpty())
        alice.block(bob.id)
        assertTrue(alice.deletions.value.isEmpty())
    }

    /** A clock the test moves forward, shared by the nodes made with [timed]. */
    private var ahead = 0L
    private val timedNodes = ArrayList<P2pNode>()
    private fun timed(name: String) =
        P2pNode(Keys.generate(), name, scope) { System.currentTimeMillis() + ahead }.also { timedNodes += it }

    private suspend fun stopTimed() = timedNodes.forEach { it.stop() }

    /** Makes contacts of two nodes, with a link between them. */
    private suspend fun befriend(one: P2pNode, other: P2pNode) {
        one.addContact(other.id)
        other.addContact(one.id)
        one.onPeerDiscovered(other.id, "other", routeTo(other))
        other.onPeerDiscovered(one.id, "one", routeTo(one))
        one.connectTo(other.id)
        one.awaitState(other.id, LinkState.CONNECTED)
        other.awaitState(one.id, LinkState.CONNECTED)
    }

    private suspend fun P2pNode.awaitTimer(peerId: String, timer: MessageTimer?) = withTimeout(5_000) {
        peers.first { it[peerId] != null && it[peerId]?.timer == timer && (timer == null || it[peerId]!!.timerSetAt > 0) }
    }

    /** What was written, without the lines that say a timer was changed or a message deleted. */
    private fun P2pNode.texts(peerId: String) = messages.value[peerId].orEmpty().filterNot { it.timerNote || it.deleted }.map { it.text }

    @Test
    fun `a message with a time on it goes from both sides once that time has passed`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        try {
            befriend(carol, dave)
            val minute = MessageTimer(60_000)
            carol.setTimer(dave.id, minute)
            // One choice for both: what Dave writes from now on goes too.
            dave.awaitTimer(carol.id, minute)

            carol.sendText(dave.id, "bref")
            assertEquals(minute, dave.awaitMessage(carol.id) { it.text == "bref" }.timer)
            carol.awaitMessage(dave.id) { it.text == "bref" && it.status == ChatMessage.Status.DELIVERED }
            dave.sendText(carol.id, "aussi")
            assertEquals(minute, carol.awaitMessage(dave.id) { it.text == "aussi" }.timer)
            dave.awaitMessage(carol.id) { it.text == "aussi" && it.status == ChatMessage.Status.DELIVERED }

            ahead = 50_000
            carol.expire()
            dave.expire()
            assertEquals(listOf("bref", "aussi"), carol.texts(dave.id))
            assertEquals(listOf("bref", "aussi"), dave.texts(carol.id))

            ahead = 70_000
            carol.expire()
            dave.expire()
            assertEquals(emptyList<String>(), carol.texts(dave.id))
            assertEquals(emptyList<String>(), dave.texts(carol.id))
            // Each side did it by its own clock: there was nobody to tell.
            assertTrue(carol.deletions.value.isEmpty() && dave.deletions.value.isEmpty())
        } finally {
            stopTimed()
        }
    }

    @Test
    fun `a message that goes once seen stays until it is, then goes from both sides`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        try {
            befriend(carol, dave)
            carol.setTimer(dave.id, MessageTimer(seenMs = 60_000))
            carol.sendText(dave.id, "secret")
            val received = dave.awaitMessage(carol.id) { it.text == "secret" }
            assertFalse(received.seen)
            assertEquals(null, received.expiresAt)
            carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.DELIVERED }

            // Nobody looked: however long it takes, it waits.
            ahead = 86_400_000
            carol.expire()
            dave.expire()
            assertEquals(listOf("secret"), carol.texts(dave.id))
            assertEquals(listOf("secret"), dave.texts(carol.id))

            dave.markSeen(carol.id)
            assertTrue(dave.messages.value[carol.id]!!.single { !it.timerNote }.seen)
            ahead += 50_000
            dave.expire()
            assertEquals(listOf("secret"), dave.texts(carol.id))

            ahead += 20_000
            dave.expire()
            assertEquals(emptyList<String>(), dave.texts(carol.id))
            // Whoever wrote it has no clock on it: told by the one who saw it.
            withTimeout(5_000) { carol.messages.first { it[dave.id].orEmpty().isEmpty() } }
            dave.awaitNoDeletion()
        } finally {
            stopTimed()
        }
    }

    @Test
    fun `with a time from sending and one from being seen, a message goes with the first`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        try {
            befriend(carol, dave)
            carol.setTimer(dave.id, MessageTimer(sentMs = 3_600_000, seenMs = 60_000))
            dave.awaitTimer(carol.id, MessageTimer(3_600_000, 60_000))

            // Seen: a minute later it is gone from both, long before the hour.
            carol.sendText(dave.id, "seen")
            val seen = dave.awaitMessage(carol.id) { it.text == "seen" }
            assertTrue(seen.expiresAt != null)
            carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.DELIVERED }
            dave.markSeen(carol.id)
            assertTrue(dave.messages.value[carol.id]!!.single { !it.timerNote }.expiresAt!! < seen.expiresAt!!)
            ahead += 70_000
            dave.expire()
            assertEquals(emptyList<String>(), dave.texts(carol.id))
            withTimeout(5_000) { carol.messages.first { it[dave.id].orEmpty().isEmpty() } }
            dave.awaitNoDeletion()

            // Never seen: it goes all the same, an hour after it was sent.
            carol.sendText(dave.id, "unseen")
            dave.awaitMessage(carol.id) { it.text == "unseen" }
            carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.DELIVERED }
            ahead += 3_000_000
            carol.expire()
            dave.expire()
            assertEquals(listOf("unseen"), carol.texts(dave.id))
            assertEquals(listOf("unseen"), dave.texts(carol.id))
            ahead += 700_000
            carol.expire()
            dave.expire()
            assertEquals(emptyList<String>(), carol.texts(dave.id))
            assertEquals(emptyList<String>(), dave.texts(carol.id))

            // Seen late: the hour is what is left, not a minute more.
            carol.sendText(dave.id, "late")
            val late = dave.awaitMessage(carol.id) { it.text == "late" }
            ahead += 3_570_000
            dave.markSeen(carol.id)
            assertEquals(late.expiresAt, dave.messages.value[carol.id]!!.single { !it.timerNote }.expiresAt)
        } finally {
            stopTimed()
        }
    }

    @Test
    fun `a message still on its way keeps its time for when it has left`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        try {
            carol.addContact(dave.id)
            dave.addContact(carol.id)
            carol.setTimer(dave.id, MessageTimer(60_000))
            carol.sendText(dave.id, "plus tard")
            carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.FAILED }

            ahead = 3_600_000
            carol.expire()
            assertEquals(listOf("plus tard"), carol.texts(dave.id))

            // Dave shows up: it leaves, with the time chosen, counted from now.
            carol.onPeerDiscovered(dave.id, "Dave", routeTo(dave))
            dave.awaitMessage(carol.id) { it.text == "plus tard" }
            carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.DELIVERED }
            carol.expire()
            assertEquals(listOf("plus tard"), carol.texts(dave.id))
            ahead += 61_000
            carol.expire()
            dave.expire()
            assertEquals(emptyList<String>(), carol.texts(dave.id))
            assertEquals(emptyList<String>(), dave.texts(carol.id))
        } finally {
            stopTimed()
        }
    }

    @Test
    fun `a timer chosen out of reach is told when a link opens, and the later choice stands`(): Unit = runBlocking {
        alice.addContact(bob.id)
        bob.addContact(alice.id)
        val hour = MessageTimer(seenMs = 3_600_000)
        alice.setTimer(bob.id, hour)
        assertEquals(null, bob.peers.value[alice.id]?.timer)

        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        bob.awaitTimer(alice.id, hour)

        bob.setTimer(alice.id, null)
        alice.awaitTimer(bob.id, null)
        assertEquals(null, bob.peers.value[alice.id]!!.timer)
        val day = MessageTimer(86_400_000)
        alice.setTimer(bob.id, day)
        bob.awaitTimer(alice.id, day)
    }

    @Test
    fun `a new conversation starts with the usual timer, unless the other chose first`(): Unit = runBlocking {
        val week = MessageTimer(7 * 86_400_000L)
        val hour = MessageTimer(3_600_000)
        alice.defaultTimer = week
        bob.defaultTimer = hour

        // Alice reaches out: her choice travels with the request, and stands when Bob says yes.
        alice.addContact(bob.id)
        assertEquals(week, alice.peers.value[bob.id]!!.timer)
        alice.onPeerDiscovered(bob.id, "Bob", routeTo(bob))
        withTimeout(5_000) { bob.peers.first { it[alice.id]?.isRequest == true && it[alice.id]?.timer == week } }
        bob.acceptRequest(alice.id)
        assertEquals(week, bob.peers.value[alice.id]!!.timer)

        // With nobody choosing first, the one who says yes brings their own.
        val carol = node("Carol")
        try {
            carol.connect(routeTo(bob))
            withTimeout(5_000) { bob.peers.first { it[carol.id]?.isRequest == true } }
            bob.acceptRequest(carol.id)
            assertEquals(hour, bob.peers.value[carol.id]!!.timer)
            withTimeout(5_000) { carol.peers.first { it[bob.id]?.timer == hour } }
            // A change of the usual timer leaves the conversations that exist alone.
            bob.defaultTimer = null
            assertEquals(hour, bob.peers.value[carol.id]!!.timer)
        } finally {
            carol.stop()
        }
    }

    @Test
    fun `what this device no longer keeps is deleted here only`(): Unit = runBlocking {
        conversation()
        alice.awaitMessage(bob.id) { it.text == "trois" && it.status == ChatMessage.Status.DELIVERED }

        alice.setRetention(Retention(maxCount = 2))
        assertEquals(listOf("deux", "trois"), alice.texts(bob.id))
        alice.sendText(bob.id, "quatre")
        alice.awaitMessage(bob.id) { it.text == "quatre" && it.status == ChatMessage.Status.DELIVERED }
        withTimeout(5_000) { alice.messages.first { it[bob.id].orEmpty().map { m -> m.text } == listOf("trois", "quatre") } }

        // Bob was told nothing, and kept everything.
        assertTrue(alice.deletions.value.isEmpty())
        assertEquals(listOf("un", "deux", "trois", "quatre"), bob.texts(alice.id))
    }

    @Test
    fun `old messages go with age, a conversation can have its own rule, and what waits is left`(): Unit = runBlocking {
        val carol = timed("Carol")
        val dave = timed("Dave")
        val erin = timed("Erin")
        val ghost = timed("Ghost")
        try {
            befriend(carol, dave)
            befriend(carol, erin)
            carol.addContact(ghost.id)
            carol.sendText(dave.id, "vieux")
            carol.sendText(erin.id, "vieux")
            carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.DELIVERED }
            carol.awaitMessage(erin.id) { it.status == ChatMessage.Status.DELIVERED }
            carol.sendText(ghost.id, "jamais parti")
            carol.awaitMessage(ghost.id) { it.status == ChatMessage.Status.FAILED }

            ahead = 3 * 86_400_000L
            carol.sendText(dave.id, "neuf")
            carol.awaitMessage(dave.id) { it.text == "neuf" && it.status == ChatMessage.Status.DELIVERED }

            // Erin's conversation keeps everything, whatever the others do.
            carol.setRetention(erin.id, Retention())
            carol.setRetention(Retention(maxAgeMs = 86_400_000))
            assertEquals(listOf("neuf"), carol.texts(dave.id))
            assertEquals(listOf("vieux"), carol.texts(erin.id))
            assertEquals(listOf("jamais parti"), carol.texts(ghost.id))
            assertEquals(listOf("vieux", "neuf"), dave.texts(carol.id))

            // Back to the rule of the others: it goes too.
            carol.setRetention(erin.id, null)
            assertEquals(emptyList<String>(), carol.texts(erin.id))
            // And a rule of its own can be the stricter one.
            carol.setRetention(Retention())
            carol.setRetention(dave.id, Retention(maxCount = 0))
            assertEquals(emptyList<String>(), carol.texts(dave.id))
        } finally {
            stopTimed()
        }
    }

    /** What a node reads of its files, in order, and a read that fails or lies when the test says so. */
    private class WatchedStore(private val inner: AttachmentStore) : AttachmentStore by inner {
        val reads = CopyOnWriteArrayList<Long>()

        @Volatile
        var failAt: Long? = null

        @Volatile
        var alterAt: Long? = null

        override fun read(attachment: Attachment, offset: Long, length: Int): ByteArray {
            if (offset == failAt) {
                failAt = null
                throw IOException("made to fail by the test")
            }
            reads += offset
            val bytes = inner.read(attachment, offset, length)
            if (offset == alterAt) bytes[0] = (bytes[0] + 1).toByte()
            return bytes
        }
    }

    private fun P2pNode.withFiles(): Pair<MediaFiles, File> {
        val dir = folder.newFolder()
        return MediaFiles(dir).also { attachments = it } to dir
    }

    private suspend fun P2pNode.awaitAttachment(peerId: String) = awaitMessage(peerId) { it.attachment != null }

    @Test
    fun `a message to look at once opens one time, and its writer keeps nothing and is told`(): Unit = runBlocking {
        conversation()
        alice.sendText(bob.id, "secret", once = Once(10_000))

        val closed = bob.awaitMessage(alice.id) { it.once != null }
        assertEquals(Once(10_000), closed.once)
        // Its writer keeps nothing of it once it arrived.
        val delivered = alice.awaitMessage(bob.id) { it.id == closed.id && it.status == ChatMessage.Status.DELIVERED }
        assertEquals("", delivered.text)
        assertEquals(Once(10_000), delivered.once)

        val opened = bob.open(alice.id, closed.id)
        assertEquals("secret", opened?.text)
        // There is no second look.
        assertNull(bob.open(alice.id, closed.id))
        alice.awaitMessage(bob.id) { it.id == closed.id && it.once?.opened == true }
        withTimeout(5_000) { bob.deletions.first { it.isEmpty() } }

        // Still there while it is on screen, gone once it is closed.
        assertEquals("secret", bob.messages.value[alice.id]!!.first { it.id == closed.id }.text)
        bob.spend(alice.id, closed.id)
        val left = bob.messages.value[alice.id]!!.first { it.id == closed.id }
        assertEquals("", left.text)
        assertEquals(Once(10_000, opened = true), left.once)

        // One that was not opened is not taken away by being closed.
        alice.sendText(bob.id, "another", once = Once())
        val other = bob.awaitMessage(alice.id) { it.once == Once() }
        bob.spend(alice.id, other.id)
        assertEquals("another", bob.messages.value[alice.id]!!.last().text)
    }

    @Test
    fun `a picture to look at once is no longer kept by its writer, nor by its reader after`(): Unit = runBlocking {
        conversation()
        val (aliceFiles, _) = alice.withFiles()
        val (bobFiles, _) = bob.withFiles()
        val bytes = Random(7).nextBytes(Attachment.CHUNK_BYTES + 99)
        val sent = aliceFiles.seal(bytes.inputStream(), Attachment.Kind.IMAGE, width = 4, height = 3)
        alice.postMedia(bob.id, sent, once = Once())

        val closed = bob.awaitMessage(alice.id) { it.attachment != null }
        assertEquals(Once(), closed.once)
        val delivered = alice.awaitMessage(bob.id) { it.id == closed.id && it.status == ChatMessage.Status.DELIVERED }
        // What it was is still known; where it was kept is not.
        assertEquals(sent.copy(file = "", key = ""), delivered.attachment)

        val opened = bob.open(alice.id, closed.id)!!
        assertTrue(bytes.contentEquals(bobFiles.bytes(opened.attachment!!)))
        bob.spend(alice.id, closed.id)
        assertEquals("", bob.messages.value[alice.id]!!.first { it.id == closed.id }.attachment!!.file)
    }

    @Test
    fun `a message to look at once that was open when the app stopped is not shown again`() {
        fun message(id: String, outgoing: Boolean, status: ChatMessage.Status, once: Once?) =
            ChatMessage(id, bob.id, "secret", 1, outgoing, status, once = once)
        alice.restoreMessages(mapOf(bob.id to listOf(
            message("opened", false, ChatMessage.Status.RECEIVED, Once(opened = true)),
            message("closed", false, ChatMessage.Status.RECEIVED, Once()),
            message("arrived", true, ChatMessage.Status.DELIVERED, Once()),
            message("waiting", true, ChatMessage.Status.SENT, Once()),
            message("plain", false, ChatMessage.Status.RECEIVED, null),
        )))
        val texts = alice.messages.value[bob.id]!!.associate { it.id to it.text }
        assertEquals(mapOf("opened" to "", "closed" to "secret", "arrived" to "", "waiting" to "secret", "plain" to "secret"), texts)
    }

    @Test
    fun `an answer says which message it answers, and each side knows whose that was`(): Unit = runBlocking {
        conversation()
        alice.sendText(bob.id, "question")
        val question = bob.awaitMessage(alice.id) { it.text == "question" }

        bob.sendText(alice.id, "answer", reply = Reply(question.id, outgoing = false))
        assertEquals(Reply(question.id, outgoing = false), bob.messages.value[alice.id]!!.last().reply)
        val answer = alice.awaitMessage(bob.id) { it.text == "answer" }
        assertEquals(Reply(question.id, outgoing = true), answer.reply)

        // An answer to nothing that is there is a message like any other.
        bob.sendText(alice.id, "lost", reply = Reply("no such message", outgoing = false))
        assertNull(alice.awaitMessage(bob.id) { it.text == "lost" }.reply)
    }

    @Test
    fun `an emoji put on a message shows on both sides, is replaced, and is taken off`(): Unit = runBlocking {
        conversation()
        val theirs = alice.messages.value[bob.id]!!.first { !it.outgoing }
        val own = alice.messages.value[bob.id]!!.first { it.outgoing }

        alice.react(bob.id, theirs.id, outgoing = false, "\u2764\uFE0F")
        bob.awaitMessage(alice.id) { it.outgoing && it.id == theirs.id && it.peerReaction == "\u2764\uFE0F" }
        alice.awaitMessage(bob.id) { it.id == theirs.id && it.reaction == "\u2764\uFE0F" && !it.reactionOwed }

        // On one's own message too, and each side has its own on the same message.
        alice.react(bob.id, own.id, outgoing = true, "\uD83D\uDC4D")
        bob.react(alice.id, own.id, outgoing = false, "\uD83D\uDE02")
        alice.awaitMessage(bob.id) { it.id == own.id && it.reaction == "\uD83D\uDC4D" && it.peerReaction == "\uD83D\uDE02" }
        bob.awaitMessage(alice.id) { it.id == own.id && it.peerReaction == "\uD83D\uDC4D" && it.reaction == "\uD83D\uDE02" }

        alice.react(bob.id, theirs.id, outgoing = false, "\uD83D\uDE2E")
        bob.awaitMessage(alice.id) { it.id == theirs.id && it.peerReaction == "\uD83D\uDE2E" }
        alice.react(bob.id, theirs.id, outgoing = false, null)
        bob.awaitMessage(alice.id) { it.id == theirs.id && it.outgoing && it.peerReaction == null }
        alice.awaitMessage(bob.id) { it.id == theirs.id && it.reaction == null && !it.reactionOwed }
    }

    @Test
    fun `what is written live shows on the other side as it is written and is kept nowhere`(): Unit = runBlocking {
        conversation()
        val before = bob.messages.value[alice.id]!!.size

        alice.showLive(bob.id, "he")
        alice.showLive(bob.id, "hello th")
        withTimeout(5_000) { bob.liveFrom.first { it[alice.id] == "hello th" } }
        // Bob's device says it shows it, and no message came of it on either side.
        withTimeout(5_000) { alice.liveShownTo.first { bob.id in it } }
        assertEquals(before, bob.messages.value[alice.id]!!.size)
        assertEquals(before, alice.messages.value[bob.id]!!.size)

        // Erased, it is gone from the other screen; so is the word that it was shown.
        alice.showLive(bob.id, "")
        withTimeout(5_000) { bob.liveFrom.first { alice.id !in it } }
        withTimeout(5_000) { alice.liveShownTo.first { bob.id !in it } }

        // It goes with the link, and nothing of it waits for the next one.
        alice.showLive(bob.id, "still here")
        withTimeout(5_000) { bob.liveFrom.first { it[alice.id] == "still here" } }
        alice.stop()
        withTimeout(5_000) { bob.liveFrom.first { alice.id !in it } }
        assertEquals(before, bob.messages.value[alice.id]!!.size)
    }

    @Test
    fun `a stranger shows nothing live`(): Unit = runBlocking {
        // Carol reached for Alice, who has only been asked: what Carol writes live is not shown.
        val carol = node("Carol")
        try {
            carol.start()
            carol.connect(routeTo(alice))
            carol.showLive(alice.id, "let me in")
            carol.sendText(alice.id, "after")
            alice.awaitMessage(carol.id) { it.text == "after" }
            assertTrue(alice.liveFrom.value.isEmpty())
            assertTrue(carol.liveShownTo.value.isEmpty())
        } finally {
            carol.stop()
        }
    }

    @Test
    fun `an emoji put on a message while the peer is away reaches it at the next link`(): Unit = runBlocking {
        conversation()
        bob.stop()
        alice.awaitState(bob.id, LinkState.DISCONNECTED)
        alice.onPeerLost(bob.id, Transport.LAN)
        val theirs = alice.messages.value[bob.id]!!.first { !it.outgoing }

        alice.react(bob.id, theirs.id, outgoing = false, "\uD83D\uDC4D")
        alice.awaitMessage(bob.id) { it.id == theirs.id && it.reaction == "\uD83D\uDC4D" && it.reactionOwed }

        alice.connect(routeTo(bob))
        bob.awaitMessage(alice.id) { it.id == theirs.id && it.peerReaction == "\uD83D\uDC4D" }
        alice.awaitMessage(bob.id) { it.id == theirs.id && !it.reactionOwed }
    }

    @Test
    fun `words cannot be put on a message in place of an emoji, and a stranger puts nothing`(): Unit = runBlocking {
        conversation()
        val theirs = alice.messages.value[bob.id]!!.first { !it.outgoing }
        alice.react(bob.id, theirs.id, outgoing = false, "you said it")
        alice.react(bob.id, theirs.id, outgoing = false, "x".repeat(3))
        assertNull(alice.messages.value[bob.id]!!.first { it.id == theirs.id }.reaction)
        assertNull(Reaction.clean("a"))
        assertNull(Reaction.clean(""))
        assertNull(Reaction.clean("\uD83D\uDC4D".repeat(30)))
        assertEquals("\uD83D\uDC4D", Reaction.clean("\uD83D\uDC4D"))

        // Someone who only asked: nothing is told to them, nothing of theirs is put here.
        val carol = node("Carol")
        try {
            carol.start()
            carol.connect(routeTo(alice))
            carol.sendText(alice.id, "hello?")
            val asked = alice.awaitMessage(carol.id) { it.text == "hello?" }
            alice.react(carol.id, asked.id, outgoing = false, "\uD83D\uDC4D")
            carol.react(alice.id, asked.id, outgoing = true, "\uD83D\uDC4D")
            delay(300)
            val kept = alice.messages.value[carol.id]!!.single()
            assertNull(kept.reaction)
            assertNull(kept.peerReaction)
        } finally {
            carol.stop()
        }
    }

    @Test
    fun `a contact is told that the screen was captured, and whoever captured cannot take it back`(): Unit = runBlocking {
        conversation()
        alice.postCapture(bob.id, Capture.SCREENSHOT)
        // Twice in a row is said once.
        alice.postCapture(bob.id, Capture.SCREENSHOT)

        val told = bob.awaitMessage(alice.id) { it.capture == Capture.SCREENSHOT }
        assertFalse(told.outgoing)
        assertFalse(told.seen)
        assertEquals("", told.text)
        val said = alice.awaitMessage(bob.id) { it.capture != null && it.status == ChatMessage.Status.DELIVERED }
        assertEquals(1, alice.messages.value[bob.id]!!.count { it.capture != null })

        // Alice tries to delete it, as her own app would not let her; and as another app might.
        alice.deleteMessage(bob.id, said.id, outgoing = true)
        assertTrue(alice.messages.value[bob.id]!!.any { it.id == said.id })
        alice.sendText(bob.id, "after")
        bob.awaitMessage(alice.id) { it.text == "after" }
        assertTrue(bob.messages.value[alice.id]!!.any { it.capture == Capture.SCREENSHOT })

        // Another way of capturing is another thing to know.
        alice.postCapture(bob.id, Capture.RECORDING)
        bob.awaitMessage(alice.id) { it.capture == Capture.RECORDING }
    }

    @Test
    fun `someone who only asked to be a contact is not told that the screen was captured`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        bob.awaitState(alice.id, LinkState.CONNECTED)
        alice.sendText(bob.id, "hello")
        bob.awaitMessage(alice.id) { it.text == "hello" }

        // Bob looks at the request and captures it: nothing is written, and Alice is not accepted.
        bob.postCapture(alice.id, Capture.SCREENSHOT)
        assertTrue(bob.messages.value[alice.id]!!.none { it.capture != null })
        assertTrue(bob.peers.value[alice.id]!!.isRequest)
    }

    @Test
    fun `an attachment reaches the peer whole, in pieces, and comes back acknowledged`(): Unit = runBlocking {
        conversation()
        val (aliceFiles, _) = alice.withFiles()
        val (bobFiles, bobDir) = bob.withFiles()
        // Several pieces and a last one that is shorter; then one that fits in a single piece.
        for (size in listOf(4 * Attachment.CHUNK_BYTES + 1_234, 500, Attachment.CHUNK_BYTES)) {
            val bytes = Random(size).nextBytes(size)
            // What it is called and where it came from go with it, whatever it is.
            val sent = aliceFiles.seal(
                bytes.inputStream(), if (size == 500) Attachment.Kind.FILE else Attachment.Kind.VIDEO,
                durationMs = 3_000, width = 640, height = 480, name = "notes $size.pdf", imported = size != 500,
            )
            assertEquals("notes $size.pdf", sent.name)
            alice.postMedia(bob.id, sent)

            val received = bob.awaitMessage(alice.id) { it.attachment?.hash == sent.hash }
            val kept = received.attachment!!
            assertEquals(sent.copy(file = kept.file, key = kept.key), kept)
            assertNotEquals(sent.file, kept.file)
            assertNotEquals(sent.key, kept.key)
            assertTrue(bytes.contentEquals(bobFiles.bytes(kept)))
            assertEquals("", received.text)
            assertFalse(received.seen)
            assertEquals(ChatMessage.Status.RECEIVED, received.status)
            val delivered = alice.awaitMessage(bob.id) { it.id == received.id && it.status == ChatMessage.Status.DELIVERED }
            assertEquals(sent, delivered.attachment)
        }
        // Nothing is left on its way, and nothing was kept but what arrived.
        withTimeout(5_000) { alice.transfers.first { it.isEmpty() } }
        assertTrue(bob.transfers.value.isEmpty())
        assertEquals(3, bobDir.list()!!.size)
        // Words still go between two attachments, in the order they were written.
        alice.sendText(bob.id, "after")
        bob.awaitMessage(alice.id) { it.text == "after" }
        assertEquals("after", bob.messages.value[alice.id]!!.last().text)
    }

    @Test
    fun `an attachment cut short goes on from where it stopped`(): Unit = runBlocking {
        val carol = P2pNode(Keys.generate(), "Carol", scope)
        val dave = P2pNode(Keys.generate(), "Dave", scope)
        try {
            befriend(carol, dave)
            val carolFiles = MediaFiles(folder.newFolder())
            val watched = WatchedStore(carolFiles)
            carol.attachments = watched
            val (daveFiles, _) = dave.withFiles()
            val chunk = Attachment.CHUNK_BYTES.toLong()
            val bytes = Random(11).nextBytes(5 * Attachment.CHUNK_BYTES + 77)
            val sent = carolFiles.seal(bytes.inputStream(), Attachment.Kind.IMAGE)

            // The fourth piece cannot be read: three arrived, and it stops there.
            watched.failAt = 3 * chunk
            carol.postMedia(dave.id, sent)
            withTimeout(5_000) { dave.transfers.first { all -> all.values.any { !it.outgoing && it.done == 3 * chunk } } }
            withTimeout(5_000) { carol.transfers.first { it.isEmpty() } }
            assertTrue(dave.messages.value[carol.id].orEmpty().isEmpty())

            // The link goes, and comes back: what left without being confirmed is offered again.
            carol.stop()
            dave.awaitState(carol.id, LinkState.DISCONNECTED)
            // What was coming in is let go of a moment after the link is said to be down.
            withTimeout(5_000) { dave.transfers.first { it.isEmpty() } }
            carol.onPeerDiscovered(dave.id, "Dave", routeTo(dave))
            carol.connectTo(dave.id)

            val kept = dave.awaitAttachment(carol.id).attachment!!
            assertTrue(bytes.contentEquals(daveFiles.bytes(kept)))
            carol.awaitMessage(dave.id) { it.status == ChatMessage.Status.DELIVERED }
            // Each piece was read once: the first three did not leave again.
            assertEquals((0..5).map { it * chunk }, watched.reads.toList())
        } finally {
            carol.stop()
            dave.stop()
        }
    }

    @Test
    fun `an attachment that is not what was announced is not kept`(): Unit = runBlocking {
        conversation()
        val aliceFiles = MediaFiles(folder.newFolder())
        val watched = WatchedStore(aliceFiles)
        alice.attachments = watched
        val (_, bobDir) = bob.withFiles()
        val events = CopyOnWriteArrayList<String>()
        bob.onEvent = { events += it }
        watched.alterAt = Attachment.CHUNK_BYTES.toLong()

        alice.postMedia(bob.id, aliceFiles.seal(Random(5).nextBytes(3 * Attachment.CHUNK_BYTES).inputStream(), Attachment.Kind.AUDIO))

        withTimeout(5_000) { while (events.none { "not what was announced" in it }) delay(20) }
        assertTrue(bob.messages.value[alice.id]!!.none { it.attachment != null })
        assertEquals(emptyList<String>(), bobDir.list()!!.toList())
        assertTrue(bob.transfers.value.isEmpty())
        // Its sender is not told that it arrived.
        assertEquals(ChatMessage.Status.SENT, alice.messages.value[bob.id]!!.last().status)
    }

    @Test
    fun `an attachment is not taken from someone who only asked to be a contact`(): Unit = runBlocking {
        alice.start()
        alice.connect(routeTo(bob))
        bob.awaitState(alice.id, LinkState.CONNECTED)
        val (aliceFiles, _) = alice.withFiles()
        val (_, bobDir) = bob.withFiles()

        alice.postMedia(bob.id, aliceFiles.seal(ByteArray(1_000).inputStream(), Attachment.Kind.IMAGE))
        alice.sendText(bob.id, "hello")

        // The words that followed arrived: the attachment before them was heard of, and left.
        bob.awaitMessage(alice.id) { it.text == "hello" }
        assertEquals(1, bob.messages.value[alice.id]!!.size)
        assertEquals(emptyList<String>(), bobDir.list()!!.toList())
        assertTrue(bob.transfers.value.isEmpty())
    }

    @Test
    fun `an attachment larger than any that is sent is not taken`(): Unit = runBlocking {
        conversation()
        val (_, bobDir) = bob.withFiles()
        // Alice says anything of what she keeps: Bob only goes by what he is told.
        alice.attachments = object : AttachmentStore {
            override fun read(attachment: Attachment, offset: Long, length: Int) = ByteArray(length)
            override fun receive() = throw IOException("not in this test")
        }
        alice.postMedia(bob.id, Attachment(Attachment.Kind.VIDEO, Attachment.MAX_BYTES + 1, "h"))
        alice.sendText(bob.id, "hello")

        bob.awaitMessage(alice.id) { it.text == "hello" }
        assertTrue(bob.messages.value[alice.id]!!.none { it.attachment != null })
        assertEquals(emptyList<String>(), bobDir.list()!!.toList())
        assertTrue(bob.transfers.value.isEmpty())
    }

    @Test
    fun `what ran out of time while the app was closed is gone when conversations come back`(): Unit = runBlocking {
        val node = timed("Node")
        val peerId = bob.id
        val now = System.currentTimeMillis()
        fun message(id: String, outgoing: Boolean, status: ChatMessage.Status, expiresAt: Long?) = ChatMessage(
            id = id, peerId = peerId, text = id, timestamp = now - 10_000, outgoing = outgoing, status = status,
            timer = MessageTimer(5_000), expiresAt = expiresAt,
        )
        node.restoreMessages(
            mapOf(
                peerId to listOf(
                    message("due", false, ChatMessage.Status.RECEIVED, now - 1),
                    message("not yet", false, ChatMessage.Status.RECEIVED, now + 60_000),
                    // Never confirmed: it leaves again, and counts from then.
                    message("unconfirmed", true, ChatMessage.Status.SENT, now - 1),
                    message("delivered", true, ChatMessage.Status.DELIVERED, now - 1),
                )
            )
        )
        assertEquals(listOf("not yet", "unconfirmed"), node.texts(peerId))
        stopTimed()
    }
}
