package io.github.usernamealreadytakensht.messagesapp.p2p

import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.math.ec.rfc7748.X25519
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import java.util.Random
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class RatchetTest {
    private val secret = ByteArray(32).also { SecureRandom().nextBytes(it) }

    /** The two ends of a session, as the handshake leaves them. */
    private fun pair(): Pair<Ratchet, Ratchet> {
        val a = NoiseKeyPair.generate()
        val b = NoiseKeyPair.generate()
        val bPublic = b.publicKey.copyOf()
        return Ratchet.initiator(secret.copyOf(), a, bPublic) to Ratchet.responder(secret.copyOf(), b, a.publicKey.copyOf())
    }

    private fun refused(block: () -> Unit) = runCatching(block).exceptionOrNull() is NoiseException

    private fun key(message: ByteArray) = message.copyOfRange(0, Noise.DHLEN).toList()

    @Test
    fun `either side can write first, and any mix of turns goes through`() {
        for (seed in 0L until 20L) {
            val (alice, bob) = pair()
            val random = Random(seed)
            repeat(300) { i ->
                val text = "message $i".toByteArray()
                val ad = byteArrayOf(i.toByte())
                if (random.nextInt(3) == 0) {
                    assertArrayEquals(text, alice.decrypt(bob.encrypt(text, ad), ad))
                } else {
                    assertArrayEquals(text, bob.decrypt(alice.encrypt(text, ad), ad))
                }
            }
        }
        // The responder first, which the algorithm as published does not allow by itself.
        val (alice, bob) = pair()
        assertArrayEquals("first".toByteArray(), alice.decrypt(bob.encrypt("first".toByteArray())))
    }

    @Test
    fun `messages cross on the way without harm`() {
        val (alice, bob) = pair()
        repeat(50) { round ->
            // Both write several messages before reading anything of the other's.
            val fromAlice = List(1 + round % 3) { alice.encrypt("a$round-$it".toByteArray()) }
            val fromBob = List(1 + round % 4) { bob.encrypt("b$round-$it".toByteArray()) }
            fromAlice.forEachIndexed { i, message -> assertEquals("a$round-$i", String(bob.decrypt(message))) }
            fromBob.forEachIndexed { i, message -> assertEquals("b$round-$i", String(alice.decrypt(message))) }
        }
    }

    @Test
    fun `the same text never encrypts twice the same way`() {
        val (alice, bob) = pair()
        val text = "bonjour".toByteArray()
        val seen = HashSet<List<Byte>>()
        repeat(40) {
            val message = if (it % 5 == 4) bob.encrypt(text).also { m -> alice.decrypt(m) } else alice.encrypt(text).also { m -> bob.decrypt(m) }
            assertTrue(seen.add(message.drop(Ratchet.HEADER_BYTES)))
            assertEquals(Ratchet.OVERHEAD_BYTES + text.size, message.size)
        }
    }

    @Test
    fun `the one-time key changes when the conversation changes direction, not before`() {
        val (alice, bob) = pair()
        val a1 = alice.encrypt(byteArrayOf(1))
        val a2 = alice.encrypt(byteArrayOf(2))
        assertEquals(key(a1), key(a2))
        bob.decrypt(a1)
        bob.decrypt(a2)
        val b1 = bob.encrypt(byteArrayOf(3))
        // Alice has heard nothing new from Bob yet: same key.
        assertEquals(key(a1), key(alice.encrypt(byteArrayOf(4)).also(bob::decrypt)))
        alice.decrypt(b1)
        val a3 = alice.encrypt(byteArrayOf(5))
        assertNotEquals(key(a1), key(a3))
        bob.decrypt(a3)
        assertNotEquals(key(b1), key(bob.encrypt(byteArrayOf(6))))
    }

    @Test
    fun `the first message is what the specification says, computed independently`() {
        val aPrivate = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val bPrivate = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val bPublic = ByteArray(32).also { X25519.scalarMultBase(bPrivate, 0, it, 0) }
        val alice = Ratchet.initiator(secret.copyOf(), NoiseKeyPair.fromPrivate(aPrivate), bPublic)
        val ad = "ad".toByteArray()
        val first = alice.encrypt("un".toByteArray(), ad)
        val second = alice.encrypt("deux".toByteArray(), ad)

        // KDF_RK: HKDF-SHA256, the root key as salt, the X25519 result as input.
        val shared = ByteArray(32).also { X25519.scalarMult(aPrivate, 0, bPublic, 0, it, 0) }
        val derived = ByteArray(64)
        HKDFBytesGenerator(SHA256Digest()).apply {
            init(HKDFParameters(shared, secret, "MessagesApp ratchet".toByteArray()))
            generateBytes(derived, 0, 64)
        }
        fun hmac(key: ByteArray, input: Byte) =
            Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(byteArrayOf(input)) }
        // KDF_CK: the message key is HMAC(chain key, 1), the next chain key HMAC(chain key, 2).
        val chain0 = derived.copyOfRange(32, 64)
        val chain1 = hmac(chain0, 2)

        for ((message, chain, number, text) in listOf(Quad(first, chain0, 0, "un"), Quad(second, chain1, 1, "deux"))) {
            val header = message.copyOfRange(0, Ratchet.HEADER_BYTES)
            assertArrayEquals(NoiseKeyPair.fromPrivate(aPrivate).publicKey, header.copyOfRange(0, 32))
            assertArrayEquals(byteArrayOf(0, 0, 0, 0, 0, 0, 0, number.toByte()), header.copyOfRange(32, 40))
            val plain = Noise.decrypt(hmac(chain, 1), 0, ad + header, message.copyOfRange(Ratchet.HEADER_BYTES, message.size))
            assertEquals(text, String(plain))
        }
    }

    private data class Quad(val message: ByteArray, val chain: ByteArray, val number: Int, val text: String)

    @Test
    fun `a message altered anywhere is refused and the session goes on untouched`() {
        val (alice, bob) = pair()
        bob.decrypt(alice.encrypt("avant".toByteArray()))
        alice.decrypt(bob.encrypt("retour".toByteArray()))
        // The next one brings a new key of Alice's: altering it must not move Bob's state.
        val message = alice.encrypt("texte".toByteArray(), byteArrayOf(7))
        for (i in message.indices) {
            val altered = message.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }
            assertTrue("byte $i", refused { bob.decrypt(altered, byteArrayOf(7)) })
        }
        assertTrue(refused { bob.decrypt(message, byteArrayOf(8)) })
        assertTrue(refused { bob.decrypt(message.copyOf(message.size - 1), byteArrayOf(7)) })
        assertTrue(refused { bob.decrypt(ByteArray(10)) })
        assertEquals("texte", String(bob.decrypt(message, byteArrayOf(7))))
        assertEquals("suite", String(alice.decrypt(bob.encrypt("suite".toByteArray()))))
    }

    @Test
    fun `a message cannot be read twice, skipped, or taken out of order`() {
        val (alice, bob) = pair()
        val m1 = alice.encrypt("1".toByteArray())
        val m2 = alice.encrypt("2".toByteArray())
        val m3 = alice.encrypt("3".toByteArray())
        assertTrue(refused { bob.decrypt(m2) })
        assertEquals("1", String(bob.decrypt(m1)))
        // Its key is gone the moment it has served: not even the genuine message opens again.
        assertTrue(refused { bob.decrypt(m1) })
        assertTrue(refused { bob.decrypt(m3) })
        assertEquals("2", String(bob.decrypt(m2)))
        assertEquals("3", String(bob.decrypt(m3)))

        // Across a change of key too: nothing of the old chain may be missing.
        val back = bob.encrypt("retour".toByteArray())
        alice.decrypt(back)
        val lost = alice.encrypt("perdu".toByteArray())
        alice.decrypt(bob.encrypt("x".toByteArray()))
        bob.decrypt(lost)
        val m4 = alice.encrypt("4".toByteArray())
        val m5 = alice.encrypt("5".toByteArray())
        assertTrue(refused { bob.decrypt(m5) })
        assertEquals("4", String(bob.decrypt(m4)))
        assertTrue(refused { bob.decrypt(back) })
    }

    @Test
    fun `whoever copies a device's keys reads what comes next, until one round trip heals the session`() {
        // Two copies of Alice's state at the same moment: hers, and a thief's.
        val aPrivate = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val b = NoiseKeyPair.generate()
        val bPublic = b.publicKey.copyOf()
        val alice = Ratchet.initiator(secret.copyOf(), NoiseKeyPair.fromPrivate(aPrivate), bPublic)
        val thief = Ratchet.initiator(secret.copyOf(), NoiseKeyPair.fromPrivate(aPrivate), bPublic)
        val bob = Ratchet.responder(secret.copyOf(), b, NoiseKeyPair.fromPrivate(aPrivate).publicKey)

        // What Bob sends right after the theft, the thief reads as well as Alice.
        val m1 = bob.encrypt("lu par le voleur".toByteArray())
        assertEquals("lu par le voleur", String(alice.decrypt(m1)))
        assertEquals("lu par le voleur", String(thief.decrypt(m1)))

        // Alice answers with a one-time key the thief never saw; Bob moves on from it.
        bob.decrypt(alice.encrypt("réponse".toByteArray()))
        val m2 = bob.encrypt("hors de portée".toByteArray())
        assertEquals("hors de portée", String(alice.decrypt(m2)))
        assertTrue(refused { thief.decrypt(m2) })
    }

    @Test
    fun `the two sides of different sessions do not understand each other`() {
        val (alice, _) = pair()
        val (_, otherBob) = pair()
        assertTrue(refused { otherBob.decrypt(alice.encrypt("x".toByteArray())) })
        val a = NoiseKeyPair.generate()
        val b = NoiseKeyPair.generate()
        val bPublic = b.publicKey.copyOf()
        val aPublic = a.publicKey.copyOf()
        val one = Ratchet.initiator(ByteArray(32) { 1 }, a, bPublic)
        val two = Ratchet.responder(ByteArray(32) { 2 }, b, aPublic)
        assertTrue(refused { two.decrypt(one.encrypt("x".toByteArray())) })
    }

    @Test
    fun `a closed session neither encrypts nor decrypts`() {
        val (alice, bob) = pair()
        val message = alice.encrypt("x".toByteArray())
        bob.destroy()
        alice.destroy()
        assertTrue(refused { bob.decrypt(message) })
        assertTrue(refused { alice.encrypt("y".toByteArray()) })
        assertFalse(refused { })
    }
}
