package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NoiseTest {
    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }
    private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }

    private val prologue = "test".toByteArray()

    private fun pair(prologue: ByteArray = this.prologue, responderPrologue: ByteArray = prologue) =
        NoiseHandshake(true, prologue, NoiseKeyPair.generate()) to
            NoiseHandshake(false, responderPrologue, NoiseKeyPair.generate())

    /** Runs a whole handshake and returns the two sessions, the initiator's first. */
    private fun sessions(): Pair<NoiseHandshake.Session, NoiseHandshake.Session> {
        val (alice, bob) = pair()
        bob.readMessage(alice.writeMessage { ByteArray(0) })
        alice.readMessage(bob.writeMessage { ByteArray(0) })
        bob.readMessage(alice.writeMessage { ByteArray(0) })
        return alice.split() to bob.split()
    }

    private fun fails(block: () -> Unit) = assertTrue(runCatching(block).exceptionOrNull() is NoiseException)

    /**
     * The vectors other implementations publish: with the same keys and the same payloads,
     * every message must come out the same, byte for byte, and be read back by the other side.
     */
    @Test
    fun `the handshake and the transport match the published vectors of other implementations`() {
        val vectors = JSONArray(javaClass.getResource("/noise-vectors.json")!!.readText())
        assertEquals(2, vectors.length())
        for (v in 0 until vectors.length()) {
            val vector = vectors.getJSONObject(v)
            val source = vector.getString("source")
            fun side(initiator: Boolean, name: String) = NoiseHandshake(
                initiator,
                hex(vector.getString("prologue")),
                NoiseKeyPair.fromPrivate(hex(vector.getString("${name}_static"))),
                NoiseKeyPair.fromPrivate(hex(vector.getString("${name}_ephemeral"))),
            )
            val initiator = side(true, "init")
            val responder = side(false, "resp")
            val messages = vector.getJSONArray("messages")
            assertTrue(messages.length() > 3)

            var fromInitiator: NoiseHandshake.Session? = null
            var fromResponder: NoiseHandshake.Session? = null
            for (m in 0 until messages.length()) {
                val message: JSONObject = messages.getJSONObject(m)
                val payload = hex(message.getString("payload"))
                val expected = message.getString("ciphertext")
                val initiatorWrites = m % 2 == 0
                if (m < 3) {
                    val (writer, reader) = if (initiatorWrites) initiator to responder else responder to initiator
                    val written = writer.writeMessage { payload }
                    assertEquals("$source, handshake message $m", expected, written.hex())
                    assertArrayEquals(payload, reader.readMessage(written).payload)
                    if (m == 2) {
                        assertTrue(initiator.isComplete && responder.isComplete)
                        assertArrayEquals(initiator.remoteStatic, NoiseKeyPair.fromPrivate(hex(vector.getString("resp_static"))).publicKey)
                        assertArrayEquals(responder.remoteStatic, NoiseKeyPair.fromPrivate(hex(vector.getString("init_static"))).publicKey)
                        fromInitiator = initiator.split()
                        fromResponder = responder.split()
                        assertArrayEquals(fromInitiator.handshakeHash, fromResponder.handshakeHash)
                        vector.getString("handshake_hash").takeIf { it.isNotEmpty() }?.let {
                            assertEquals("$source, handshake hash", it, fromInitiator.handshakeHash.hex())
                        }
                    }
                } else {
                    val (writer, reader) = if (initiatorWrites) fromInitiator!! to fromResponder!! else fromResponder!! to fromInitiator!!
                    val written = writer.sending.encryptWithAd(ByteArray(0), payload)
                    assertEquals("$source, transport message $m", expected, written.hex())
                    assertArrayEquals(payload, reader.receiving.decryptWithAd(ByteArray(0), written))
                }
            }
        }
    }

    @Test
    fun `X25519 and ChaCha20-Poly1305 match the vectors of their RFCs`() {
        // RFC 7748, section 6.1.
        val alice = NoiseKeyPair.fromPrivate(hex("77076d0a7318a57d3c16c17251b26645df4c2f87ebc0992ab177fba51db92c2a"))
        val bob = NoiseKeyPair.fromPrivate(hex("5dab087e624a8a4b79e17f8b83800ee66f3bb1292618b6fd1c2f8b27ff88e0eb"))
        assertEquals("8520f0098930a754748b7ddcb43ef75a0dbf3a0d26381af4eba4a98eaa9b4e6a", alice.publicKey.hex())
        assertEquals("de9edb7d7b7dc1b4d35b61c2ece435373f8343c85b78674dadfc7e146f882b4f", bob.publicKey.hex())
        val shared = "4a5d9d5ba4ce2de1728e3bf480350f25e07e21c947d19e3376f09b3c1e161742"
        assertEquals(shared, alice.dh(bob.publicKey).hex())
        assertEquals(shared, bob.dh(alice.publicKey).hex())

        // RFC 8439, section 2.8.2, whose nonce is not one Noise can make: check the key, the
        // associated data and the tag through a round trip, and the layout of the nonce apart.
        val key = hex("808182838485868788898a8b8c8d8e8f909192939495969798999a9b9c9d9e9f")
        val ad = hex("50515253c0c1c2c3c4c5c6c7")
        val text = "Ladies and Gentlemen of the class of '99".toByteArray()
        val sealed = Noise.encrypt(key, 7, ad, text)
        assertEquals(text.size + Noise.TAGLEN, sealed.size)
        assertArrayEquals(text, Noise.decrypt(key, 7, ad, sealed))
        fails { Noise.decrypt(key, 8, ad, sealed) }
        fails { Noise.decrypt(key, 7, ad + 0, sealed) }
        fails { Noise.decrypt(key.copyOf().also { it[0] = 0 }, 7, ad, sealed) }
        fails { Noise.decrypt(key, 7, ad, sealed.copyOf(Noise.TAGLEN - 1)) }
    }

    @Test
    fun `the two sides end up with the same session, and each key works one way only`() {
        val (alice, bob) = sessions()
        assertArrayEquals(alice.handshakeHash, bob.handshakeHash)
        val text = "bonjour".toByteArray()
        val sealed = alice.sending.encryptWithAd(ByteArray(0), text)
        assertFalse(sealed.hex().contains(text.hex()))
        // What Alice sends cannot be read with the key Alice receives with.
        fails { alice.receiving.decryptWithAd(ByteArray(0), sealed) }
        assertArrayEquals(text, bob.receiving.decryptWithAd(ByteArray(0), sealed))
        assertArrayEquals(text, alice.receiving.decryptWithAd(ByteArray(0), bob.sending.encryptWithAd(ByteArray(0), text)))
    }

    @Test
    fun `two handshakes never share keys, even between the same two devices`() {
        val (first, _) = sessions()
        val (second, _) = sessions()
        assertFalse(first.handshakeHash.contentEquals(second.handshakeHash))
        val sealed = first.sending.encryptWithAd(ByteArray(0), "x".toByteArray())
        fails { second.receiving.decryptWithAd(ByteArray(0), sealed) }
    }

    @Test
    fun `a transport message that is changed, replayed, dropped or out of order is refused`() {
        val (alice, bob) = sessions()
        val none = ByteArray(0)
        val one = alice.sending.encryptWithAd(none, "one".toByteArray())
        val two = alice.sending.encryptWithAd(none, "two".toByteArray())
        val three = alice.sending.encryptWithAd(none, "three".toByteArray())

        for (bit in 0 until one.size * 8) {
            val changed = one.copyOf().also { it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte() }
            fails { bob.receiving.decryptWithAd(none, changed) }
        }
        fails { bob.receiving.decryptWithAd(none, two) } // Out of order: one was not read yet.
        fails { bob.receiving.decryptWithAd(none, one.copyOf(one.size - 1)) }
        // None of these failures used up the place in the sequence.
        assertArrayEquals("one".toByteArray(), bob.receiving.decryptWithAd(none, one))
        fails { bob.receiving.decryptWithAd(none, one) } // Replayed.
        fails { bob.receiving.decryptWithAd(none, three) } // Two was dropped.
        assertArrayEquals("two".toByteArray(), bob.receiving.decryptWithAd(none, two))
        assertArrayEquals("three".toByteArray(), bob.receiving.decryptWithAd(none, three))
    }

    @Test
    fun `a handshake message that is changed in any bit makes the handshake fail`() {
        for (target in 0..2) {
            var bit = 0
            while (true) {
                val (alice, bob) = pair()
                val messages = ArrayList<ByteArray>()
                var size = -1
                val failure = runCatching {
                    fun pass(message: ByteArray): ByteArray {
                        if (messages.size != target) return message.also(messages::add)
                        size = message.size
                        return message.copyOf().also {
                            it[bit / 8] = (it[bit / 8].toInt() xor (1 shl (bit % 8))).toByte()
                            messages.add(it)
                        }
                    }
                    bob.readMessage(pass(alice.writeMessage { "a".toByteArray() }))
                    alice.readMessage(pass(bob.writeMessage { "b".toByteArray() }))
                    bob.readMessage(pass(alice.writeMessage { "c".toByteArray() }))
                }.exceptionOrNull()
                assertNotNull("message $target, bit $bit went through", failure)
                assertTrue(failure is NoiseException)
                bit += 7
                if (bit >= size * 8) break
            }
        }
    }

    @Test
    fun `the two sides must agree on the prologue`() {
        val (alice, bob) = pair("v3".toByteArray(), "v2".toByteArray())
        bob.readMessage(alice.writeMessage { ByteArray(0) })
        val answer = bob.writeMessage { ByteArray(0) }
        fails { alice.readMessage(answer) }
    }

    @Test
    fun `the payload is given the hash the other side sees before reading it`() {
        val (alice, bob) = pair()
        bob.readMessage(alice.writeMessage { ByteArray(0) })
        var signed = ByteArray(0)
        val received = alice.readMessage(bob.writeMessage { hash -> signed = hash; "who".toByteArray() })
        assertEquals(Noise.HASHLEN, signed.size)
        assertArrayEquals(signed, received.hashBeforePayload)
        var third = ByteArray(0)
        val last = bob.readMessage(alice.writeMessage { hash -> third = hash; ByteArray(0) })
        assertArrayEquals(third, last.hashBeforePayload)
        assertFalse(signed.contentEquals(third))
    }

    @Test
    fun `messages out of turn, after the end or after a failure are refused`() {
        val (alice, bob) = pair()
        fails { alice.readMessage(ByteArray(48)) }
        fails { bob.writeMessage { ByteArray(0) } }
        fails { alice.split() }
        val first = alice.writeMessage { ByteArray(0) }
        fails { alice.writeMessage { ByteArray(0) } }
        bob.readMessage(first)
        fails { bob.readMessage(first) }
        val second = bob.writeMessage { ByteArray(0) }
        fails { alice.readMessage(second.copyOf(second.size - 1)) }
        // A failed handshake is over, even for the genuine message.
        fails { alice.readMessage(second) }

        val (carol, dave) = pair()
        dave.readMessage(carol.writeMessage { ByteArray(0) })
        carol.readMessage(dave.writeMessage { ByteArray(0) })
        fails { carol.split() }
        dave.readMessage(carol.writeMessage { ByteArray(0) })
        fails { carol.writeMessage { ByteArray(0) } }
        carol.split()
        fails { carol.split() }
    }

    @Test
    fun `keys that would cancel out the secret are refused`() {
        val key = NoiseKeyPair.generate()
        // Points of low order (RFC 7748, section 6.1 and the list in the curve's paper).
        val weak = listOf(
            "0000000000000000000000000000000000000000000000000000000000000000",
            "0100000000000000000000000000000000000000000000000000000000000000",
            "e0eb7a7c3b41b8ae1656e3faf19fc46ada098deb9c32b1fd866205165f49b800",
            "5f9c95bca3508c24b1d0b1559c83ef5b04445cc4581c8e86d8224eddd09f1157",
            "ecffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff7f",
        )
        for (point in weak) fails { key.dh(hex(point)) }
        fails { key.dh(ByteArray(31)) }

        // In a handshake: an ephemeral key of zeros from the initiator stops the responder.
        val bob = NoiseHandshake(false, prologue, NoiseKeyPair.generate())
        bob.readMessage(ByteArray(32))
        fails { bob.writeMessage { ByteArray(0) } }
    }

    @Test
    fun `a key refuses to go past its last message number`() {
        val (alice, bob) = sessions()
        val none = ByteArray(0)
        // 2^64 - 2 is the last number that may be used, 2^64 - 1 is reserved.
        alice.sending.setNonce(-2)
        bob.receiving.setNonce(-2)
        val last = alice.sending.encryptWithAd(none, "last".toByteArray())
        fails { alice.sending.encryptWithAd(none, "one too many".toByteArray()) }
        assertArrayEquals("last".toByteArray(), bob.receiving.decryptWithAd(none, last))
        fails { bob.receiving.decryptWithAd(none, last) }
    }

    @Test
    fun `a destroyed session key refuses to work rather than let text through in the clear`() {
        val (alice, bob) = sessions()
        val none = ByteArray(0)
        val sealed = alice.sending.encryptWithAd(none, "x".toByteArray())
        alice.sending.destroy()
        bob.receiving.destroy()
        fails { alice.sending.encryptWithAd(none, "x".toByteArray()) }
        fails { bob.receiving.decryptWithAd(none, sealed) }
    }
}
