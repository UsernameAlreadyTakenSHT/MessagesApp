package io.github.usernamealreadytakensht.messagesapp.p2p

import java.nio.ByteBuffer

/**
 * The Double Ratchet (Perrin and Marlinspike, "The Double Ratchet Algorithm", revision 1): the
 * keys of a session keep moving, so that taking them at one moment opens as little as possible.
 *
 * - Every message is encrypted with a key of its own, derived from the previous one by a
 *   function that cannot be run backwards, and erased once used. Whoever takes the keys of a
 *   device cannot read what was exchanged before, even with a recording of it.
 * - Every message carries a new one-time public key of its sender. Each time the conversation
 *   changes direction, the two sides run a new key exchange with it and mix the result into
 *   their keys. Whoever took the keys loses the thread at the next exchange, unless they take
 *   them again: the session heals by itself.
 *
 * Follows section 3 of the specification, with X25519, HKDF and HMAC on SHA-256, and
 * ChaChaPoly, each message key being used once. Two things are left out because the link
 * delivers everything in order and stops at the first gap: keys of skipped messages are not
 * kept, a message out of turn is refused instead; and headers are not encrypted here, since
 * the whole of it travels inside the session set up by [NoiseHandshake].
 *
 * The state lives in memory for as long as the link does, and is erased with it.
 */
internal class Ratchet private constructor(
    private var rootKey: ByteArray,
    private var ourKey: NoiseKeyPair,
    private var theirKey: ByteArray,
    private var sendingChain: ByteArray,
    private var receivingChain: ByteArray?,
) {
    /** Messages sent in the current sending chain, received in the current receiving chain. */
    private var sent = 0
    private var received = 0

    /** Messages sent in the sending chain before the current one. */
    private var previouslySent = 0
    private var destroyed = false

    /**
     * Encrypts one message. What comes out is its header (our current one-time key, the length
     * of our previous chain, the number of this message) followed by the ciphertext; [ad] and
     * the header are authenticated with it.
     */
    @Synchronized
    @Throws(NoiseException::class)
    fun encrypt(plaintext: ByteArray, ad: ByteArray = NO_AD): ByteArray {
        if (destroyed) throw NoiseException("Session closed")
        if (sent == Int.MAX_VALUE) throw NoiseException("Too many messages in a row")
        val (nextChain, messageKey) = step(sendingChain)
        sendingChain.fill(0)
        sendingChain = nextChain
        val header = ByteBuffer.allocate(HEADER_BYTES).put(ourKey.publicKey).putInt(previouslySent).putInt(sent).array()
        sent++
        try {
            return header + Noise.encrypt(messageKey, 0, ad + header, plaintext)
        } finally {
            messageKey.fill(0)
        }
    }

    /**
     * Decrypts the next message of the other side. Anything else than the very next one, in the
     * order it was sent, is refused: the state then stays as it was, and the caller must give
     * the session up.
     */
    @Synchronized
    @Throws(NoiseException::class)
    fun decrypt(message: ByteArray, ad: ByteArray = NO_AD): ByteArray {
        if (destroyed) throw NoiseException("Session closed")
        if (message.size < HEADER_BYTES + Noise.TAGLEN) throw NoiseException("Message too short")
        val header = message.copyOfRange(0, HEADER_BYTES)
        val buffer = ByteBuffer.wrap(header)
        val key = ByteArray(Noise.DHLEN).also { buffer.get(it) }
        val previous = buffer.getInt()
        val number = buffer.getInt()

        if (key.contentEquals(theirKey)) {
            val chain = receivingChain ?: throw NoiseException("Message out of turn")
            if (number != received) throw NoiseException("Message out of order")
            val (nextChain, messageKey) = step(chain)
            val plaintext = open(messageKey, ad + header, message)
            chain.fill(0)
            receivingChain = nextChain
            received++
            return plaintext
        }

        // A key of theirs not seen before: they moved on, and so do we (section 3.5). Worked out
        // aside and only kept if the message proves genuine.
        if (previous != received || number != 0) throw NoiseException("Message out of order")
        val (rootAfterReceiving, newReceivingChain) = root(rootKey, ourKey.dh(key))
        val (nextChain, messageKey) = step(newReceivingChain)
        newReceivingChain.fill(0)
        val plaintext = try {
            open(messageKey, ad + header, message)
        } catch (e: NoiseException) {
            rootAfterReceiving.fill(0)
            nextChain.fill(0)
            throw e
        }
        val newKey = NoiseKeyPair.generate()
        val (rootAfterSending, newSendingChain) = root(rootAfterReceiving, newKey.dh(key))
        rootAfterReceiving.fill(0)
        rootKey.fill(0)
        receivingChain?.fill(0)
        sendingChain.fill(0)
        ourKey.destroy()

        rootKey = rootAfterSending
        ourKey = newKey
        theirKey = key
        receivingChain = nextChain
        sendingChain = newSendingChain
        previouslySent = sent
        sent = 0
        received = 1
        return plaintext
    }

    private fun open(messageKey: ByteArray, ad: ByteArray, message: ByteArray): ByteArray =
        try {
            Noise.decrypt(messageKey, 0, ad, message.copyOfRange(HEADER_BYTES, message.size))
        } finally {
            messageKey.fill(0)
        }

    /** Erases every key. Nothing sent or received with this session can be decrypted again. */
    @Synchronized
    fun destroy() {
        destroyed = true
        rootKey.fill(0)
        sendingChain.fill(0)
        receivingChain?.fill(0)
        ourKey.destroy()
    }

    companion object {
        /** One-time key, length of the previous chain, number in the chain. */
        const val HEADER_BYTES = Noise.DHLEN + 4 + 4

        /** What a message gains in size: its header and the tag that authenticates it. */
        const val OVERHEAD_BYTES = HEADER_BYTES + Noise.TAGLEN

        private val NO_AD = ByteArray(0)
        private val INFO = "MessagesApp ratchet".toByteArray(Charsets.US_ASCII)

        /**
         * For the side that opened the session. [secret] is what the two sides share from the
         * handshake; [ourKey] and [theirKey] are the one-time keys they gave each other in it.
         * Takes over [ourKey].
         */
        @Throws(NoiseException::class)
        fun initiator(secret: ByteArray, ourKey: NoiseKeyPair, theirKey: ByteArray): Ratchet {
            val (rootKey, sendingChain) = root(secret, ourKey.dh(theirKey))
            return Ratchet(rootKey, ourKey, theirKey.copyOf(), sendingChain, null)
        }

        /**
         * For the side that answered. It starts one step ahead, as if the initiator's key had
         * come with a first message: both sides can then write at once, in either order.
         * Erases [ourKey], which has served.
         */
        @Throws(NoiseException::class)
        fun responder(secret: ByteArray, ourKey: NoiseKeyPair, theirKey: ByteArray): Ratchet {
            val (rootAfterReceiving, receivingChain) = root(secret, ourKey.dh(theirKey))
            val newKey = NoiseKeyPair.generate()
            val (rootKey, sendingChain) = root(rootAfterReceiving, newKey.dh(theirKey))
            rootAfterReceiving.fill(0)
            ourKey.destroy()
            return Ratchet(rootKey, newKey, theirKey.copyOf(), sendingChain, receivingChain)
        }

        /**
         * KDF_RK (section 5.2): from the root key and the result of a key exchange, the next
         * root key and a chain key. HKDF, the root key as salt. Erases [shared].
         */
        private fun root(rootKey: ByteArray, shared: ByteArray): Pair<ByteArray, ByteArray> {
            val extracted = Noise.hmac(rootKey, shared)
            shared.fill(0)
            val first = Noise.hmac(extracted, INFO, byteArrayOf(1))
            val second = Noise.hmac(extracted, first, INFO, byteArrayOf(2))
            extracted.fill(0)
            return first to second
        }

        /** KDF_CK (section 5.2): from a chain key, the next one and the key of one message. */
        private fun step(chainKey: ByteArray): Pair<ByteArray, ByteArray> =
            Noise.hmac(chainKey, byteArrayOf(2)) to Noise.hmac(chainKey, byteArrayOf(1))
    }
}
