package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class PeerLinkTest {
    private val aliceKey = Keys.generate()
    private val bobKey = Keys.generate()
    private val aliceId = Keys.fingerprint(aliceKey.publicKey)
    private val bobId = Keys.fingerprint(bobKey.publicKey)
    private val open = ArrayList<Duplex>()

    @After
    fun tearDown() = open.forEach(Duplex::close)

    /** Two ends of one TCP connection. */
    private fun wire(): Pair<Duplex, Duplex> {
        ServerSocket(0).use { server ->
            val near = Socket("127.0.0.1", server.localPort)
            val far = server.accept()
            return (SocketDuplex(near) to SocketDuplex(far)).also { open += it.first; open += it.second }
        }
    }

    /** [duplex], with everything that goes through it copied to [sent] and [received]. */
    private class Tapped(private val duplex: Duplex) : Duplex by duplex {
        val sent = ByteArrayOutputStream()
        val received = ByteArrayOutputStream()

        /** Called with each byte about to be sent; what it returns is sent instead. */
        @Volatile
        var tamper: (index: Int, byte: Int) -> Int = { _, byte -> byte }

        override val output: OutputStream = object : FilterOutputStream(duplex.output) {
            override fun write(b: Int) {
                val changed = tamper(sent.size(), b and 0xff)
                synchronized(sent) { sent.write(b) }
                out.write(changed)
            }

            override fun write(b: ByteArray, off: Int, len: Int) {
                for (i in off until off + len) write(b[i].toInt())
            }
        }
        override val input: InputStream = object : FilterInputStream(duplex.input) {
            override fun read(): Int = super.read().also { if (it >= 0) synchronized(received) { received.write(it) } }
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it > 0) synchronized(received) { received.write(b, off, it) } }
        }
    }

    private fun <T> background(block: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        thread {
            try {
                result.complete(block())
            } catch (e: Throwable) {
                result.completeExceptionally(e)
            }
        }
        return result
    }

    private fun <T> CompletableFuture<T>.await(): T = get(10, TimeUnit.SECONDS)

    private fun CompletableFuture<*>.failure(): Throwable =
        runCatching { await() }.exceptionOrNull()?.let { it.cause ?: it } ?: throw AssertionError("It went through")

    private fun dial(duplex: Duplex, signer: Signer = aliceKey, name: String = "Alice", expected: String? = null) =
        PeerLink.open(duplex, Transport.LAN, signer, NoiseKeyPair.generate(), name, initiatedByUs = true, now = 0, expected)

    private fun answer(duplex: Duplex, signer: Signer = bobKey, name: String = "Bob") =
        PeerLink.open(duplex, Transport.LAN, signer, NoiseKeyPair.generate(), name, initiatedByUs = false, now = 0)

    private fun contains(haystack: ByteArray, needle: ByteArray): Boolean =
        (0..haystack.size - needle.size).any { start -> needle.indices.all { haystack[start + it] == needle[it] } }

    @Test
    fun `the two sides learn who the other is, and frames go both ways`(): Unit = runBlocking {
        val (near, far) = wire()
        val bob = background { answer(far) }
        val alice = dial(near, expected = bobId)
        assertEquals(Identity(bobId, "Bob"), alice.remote)
        assertEquals(Identity(aliceId, "Alice"), bob.await().remote)

        val frames = listOf(Frame.Text("m1", "salut 🙂", 5), Frame.Ack("m1"), Frame.Ping, Frame.Address("a".repeat(56), "c".repeat(56)), Frame.Address("a".repeat(56)),
            Frame.Text("m2", "bref", 6, MessageTimer(60_000, afterSeen = true)), Frame.Text("m3", "bref", 7, MessageTimer(30_000)),
            Frame.Timer(MessageTimer(3_600_000), 12), Frame.Timer(null, 13),
        )
        for (frame in frames) alice.send(frame)
        assertEquals(frames, frames.map { bob.await().read() })
        bob.await().send(Frame.Pong)
        assertEquals(Frame.Pong, alice.read())
    }

    @Test
    fun `someone listening on the wire sees no name, no identity and no text`(): Unit = runBlocking {
        val (near, far) = wire()
        val tap = Tapped(near)
        val bob = background { answer(far, name = "Bob le destinataire") }
        val alice = dial(tap, name = "Alice l'expéditrice")
        val secret = "le texte secret que personne ne doit lire"
        alice.send(Frame.Text("identifiant-du-message", secret, 5))
        bob.await().send(Frame.Text("réponse", "la réponse tout aussi secrète", 6))
        bob.await().read()
        alice.read()

        val seen = tap.sent.toByteArray() + tap.received.toByteArray()
        val hidden = listOf(
            secret, "identifiant-du-message", "la réponse tout aussi secrète", "Alice", "expéditrice", "Bob",
            "destinataire", "text", "\"t\"", "name", "sig",
            Keys.encode(aliceKey.publicKey), Keys.encode(bobKey.publicKey), aliceId, bobId,
        )
        for (word in hidden) assertFalse("\"$word\" shows on the wire", contains(seen, word.toByteArray()))
        assertFalse(contains(seen, aliceKey.publicKey))
        assertFalse(contains(seen, bobKey.publicKey))
    }

    @Test
    fun `what goes on the wire has a round size, whatever the length of the text or of the name`(): Unit = runBlocking {
        fun sizes(name: String, text: String): Pair<Int, Int> = runBlocking {
            val (near, far) = wire()
            val tap = Tapped(near)
            val bob = background { answer(far) }
            val alice = dial(tap, name = name)
            val handshake = tap.sent.size()
            alice.send(Frame.Text("m", text, 5))
            bob.await().read()
            handshake to tap.sent.size() - handshake
        }
        assertEquals(sizes("A", "oui"), sizes("Un nom nettement plus long", "non, pas du tout d'accord avec ça"))
        val (_, short) = sizes("A", "oui")
        assertEquals(2 + PeerLink.PAD_BYTES + Ratchet.OVERHEAD_BYTES + Noise.TAGLEN, short)
    }

    @Test
    fun `a frame too long for one message arrives whole`(): Unit = runBlocking {
        val (near, far) = wire()
        val bob = background { answer(far) }
        val alice = dial(near)
        val long = buildString { repeat(40_000) { append("ligne ").append(it).append('\n') } }
        assertTrue(long.length > 5 * Noise.MAX_MESSAGE)
        val sending = background { runBlocking { alice.send(Frame.Text("m", long, 1)); alice.send(Frame.Ping) } }
        assertEquals(Frame.Text("m", long, 1), bob.await().read())
        assertEquals(Frame.Ping, bob.await().read())
        sending.await()

        val tooLong = "x".repeat(Wire.MAX_FRAME_BYTES)
        assertTrue(runCatching { alice.send(Frame.Text("m", tooLong, 1)) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `a byte changed on the wire closes the link instead of going through`(): Unit = runBlocking {
        val (near, far) = wire()
        val tap = Tapped(near)
        val bob = background { answer(far) }
        val alice = dial(tap)
        alice.send(Frame.Ping)
        assertEquals(Frame.Ping, bob.await().read())

        val from = tap.sent.size()
        tap.tamper = { index, byte -> if (index == from + 40) byte xor 1 else byte }
        alice.send(Frame.Text("m", "changé en route", 1))
        assertTrue(runCatching { bob.await().read() }.exceptionOrNull() is IOException)
        assertTrue(bob.await().isClosed)
        // Nothing more can be read or sent with the keys of a closed link.
        assertTrue(runCatching { bob.await().send(Frame.Ping) }.exceptionOrNull() is IOException)
    }

    @Test
    fun `the dialer does not say who it is to someone else than the peer it meant to reach`() {
        val (near, far) = wire()
        val tap = Tapped(far)
        val mallory = Keys.generate()
        val impostor = background { answer(tap, signer = mallory, name = "Bob") }
        val refused = runCatching { dial(near, expected = bobId) }.exceptionOrNull()
        assertTrue(refused is IOException)
        assertTrue(refused!!.message!!.startsWith("Answered by someone else"))
        near.close()
        assertTrue(impostor.failure() is IOException)
        // The impostor got the first message only: a one-time key, nothing about Alice.
        assertEquals(2 + Noise.DHLEN, tap.received.size())
    }

    @Test
    fun `an impostor in the middle cannot pass on someone else's proof`() {
        // Mallory dials Bob as herself, and gets Bob's genuine proof for that handshake.
        val (toBob, bobEnd) = wire()
        val bob = background { answer(bobEnd) }
        val withBob = NoiseHandshake(true, "MessagesApp link v${Wire.PROTOCOL_VERSION}".toByteArray(), NoiseKeyPair.generate())
        val bobOut = DataOutputStream(toBob.output)
        val bobIn = DataInputStream(toBob.input)
        fun DataOutputStream.message(bytes: ByteArray) { writeShort(bytes.size); write(bytes); flush() }
        fun DataInputStream.message() = ByteArray(readUnsignedShort()).also(::readFully)
        bobOut.message(withBob.writeMessage { ByteArray(0) })
        val bobsProof = withBob.readMessage(bobIn.message()).payload
        assertEquals(Keys.encode(bobKey.publicKey), JSONObject(String(bobsProof)).getString("key"))

        // She then answers Alice in Bob's place, with that proof.
        val (aliceEnd, malloryEnd) = wire()
        val alice = background { dial(aliceEnd) }
        val withAlice = NoiseHandshake(false, "MessagesApp link v${Wire.PROTOCOL_VERSION}".toByteArray(), NoiseKeyPair.generate())
        val aliceOut = DataOutputStream(malloryEnd.output)
        val aliceIn = DataInputStream(malloryEnd.input)
        withAlice.readMessage(aliceIn.message())
        aliceOut.message(withAlice.writeMessage { bobsProof })

        val refused = alice.failure()
        assertTrue(refused is IOException)
        assertEquals("Peer failed to prove its identity", refused.message)
        toBob.close()
        assertTrue(bob.failure() is IOException)
    }

    @Test
    fun `a proof signed with another key than the one claimed is refused, on either side`() {
        /** Claims Bob's key, but can only sign with its own. */
        val forger = object : Signer {
            private val own = Keys.generate()
            override val publicKey = bobKey.publicKey
            override fun sign(data: ByteArray) = own.sign(data)
        }
        wire().let { (near, far) ->
            val answering = background { answer(far, signer = forger) }
            assertEquals("Peer failed to prove its identity", runCatching { dial(near) }.exceptionOrNull()?.message)
            near.close()
            answering.failure()
        }
        wire().let { (near, far) ->
            val answering = background { answer(far, signer = aliceKey) }
            val dialing = background { dial(near, signer = forger) }
            assertEquals("Peer failed to prove its identity", answering.failure().message)
            far.close()
            runCatching { dialing.await() }
        }
    }

    @Test
    fun `a device does not link with itself`() {
        val (near, far) = wire()
        val answering = background { answer(far, signer = aliceKey) }
        assertEquals("Connected to ourselves", runCatching { dial(near) }.exceptionOrNull()?.message)
        near.close()
        answering.failure()
    }

    @Test
    fun `a version from before encryption is turned away, not talked to in the clear`() {
        // What version 2 sent first: a length on 32 bits, then its hello in JSON.
        val hello = """{"t":"hello","key":"abc","name":"Old","nonce":"abc","v":2}""".toByteArray()
        for (dialing in listOf(true, false)) {
            val (near, far) = wire()
            val tap = Tapped(near)
            DataOutputStream(far.output).apply { writeInt(hello.size); write(hello); flush() }
            val refused = runCatching { if (dialing) dial(tap) else answer(tap) }.exceptionOrNull()
            assertEquals("Peer runs a version without encryption", refused?.message)
            // At most the first message left: a one-time key.
            assertTrue(tap.sent.size() <= 2 + Noise.DHLEN)
        }
    }
}
