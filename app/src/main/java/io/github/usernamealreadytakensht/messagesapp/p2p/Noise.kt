package io.github.usernamealreadytakensht.messagesapp.p2p

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.math.ec.rfc7748.X25519
import java.security.GeneralSecurityException
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * Noise_XX_25519_ChaChaPoly_SHA256, written after revision 34 of the specification
 * (https://noiseprotocol.org/noise.html). Names follow the specification, section by section,
 * so that the two can be read side by side. Nothing here is specific to this app.
 *
 * The curve and the cipher come from BouncyCastle; only the framework is written here. The
 * tests replay the published vectors of two other implementations, byte for byte.
 */

/** Any failure of the protocol: a forged or damaged message, a bad key, a message out of turn. */
class NoiseException(message: String, cause: Throwable? = null) : GeneralSecurityException(message, cause)

/** An X25519 key pair (section 4.1). */
class NoiseKeyPair(private val privateKey: ByteArray, val publicKey: ByteArray) {
    /** DH: the secret shared with the holder of [theirPublicKey]. */
    @Throws(NoiseException::class)
    internal fun dh(theirPublicKey: ByteArray): ByteArray {
        if (theirPublicKey.size != Noise.DHLEN) throw NoiseException("Bad public key length")
        val shared = ByteArray(Noise.DHLEN)
        // An all-zero result means the other side sent a key chosen to cancel ours out: such a
        // key agrees on the same secret with everyone, and no honest device sends one.
        if (!X25519.calculateAgreement(privateKey, 0, theirPublicKey, 0, shared, 0)) {
            throw NoiseException("Invalid public key")
        }
        return shared
    }

    /** Forgets the private key. The pair cannot be used afterwards. */
    internal fun destroy() = privateKey.fill(0)

    companion object {
        fun generate(random: SecureRandom = SecureRandom()): NoiseKeyPair {
            val privateKey = ByteArray(Noise.DHLEN)
            X25519.generatePrivateKey(random, privateKey)
            return fromPrivate(privateKey)
        }

        fun fromPrivate(privateKey: ByteArray): NoiseKeyPair {
            require(privateKey.size == Noise.DHLEN)
            val publicKey = ByteArray(Noise.DHLEN)
            X25519.generatePublicKey(privateKey, 0, publicKey, 0)
            return NoiseKeyPair(privateKey.copyOf(), publicKey)
        }
    }
}

object Noise {
    const val PROTOCOL_NAME = "Noise_XX_25519_ChaChaPoly_SHA256"
    const val DHLEN = 32
    const val HASHLEN = 32
    const val KEYLEN = 32
    const val TAGLEN = 16

    /** Section 3: no Noise message is longer than this. */
    const val MAX_MESSAGE = 65535

    internal fun hash(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run {
            parts.forEach(::update)
            digest()
        }

    internal fun hmac(key: ByteArray, vararg parts: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            parts.forEach(::update)
            doFinal()
        }

    /** HKDF with two outputs (section 4.3). */
    internal fun hkdf2(chainingKey: ByteArray, inputKeyMaterial: ByteArray): Pair<ByteArray, ByteArray> {
        val tempKey = hmac(chainingKey, inputKeyMaterial)
        val output1 = hmac(tempKey, byteArrayOf(1))
        val output2 = hmac(tempKey, output1, byteArrayOf(2))
        tempKey.fill(0)
        return output1 to output2
    }

    /**
     * HKDF with three outputs (section 4.3). The first two are those of [hkdf2]: the third is
     * one more key, independent of them, drawn from the same secret.
     */
    internal fun hkdf3(chainingKey: ByteArray, inputKeyMaterial: ByteArray): Triple<ByteArray, ByteArray, ByteArray> {
        val tempKey = hmac(chainingKey, inputKeyMaterial)
        val output1 = hmac(tempKey, byteArrayOf(1))
        val output2 = hmac(tempKey, output1, byteArrayOf(2))
        val output3 = hmac(tempKey, output2, byteArrayOf(3))
        tempKey.fill(0)
        return Triple(output1, output2, output3)
    }

    /** The 96-bit nonce of ChaChaPoly: 32 bits of zeros, then [n] in little-endian (section 12.3). */
    private fun nonce(n: Long) = ByteArray(12).also { bytes ->
        for (i in 0 until 8) bytes[4 + i] = (n ushr (8 * i)).toByte()
    }

    internal fun encrypt(k: ByteArray, n: Long, ad: ByteArray, plaintext: ByteArray): ByteArray =
        aead(true, k, n, ad, plaintext)

    @Throws(NoiseException::class)
    internal fun decrypt(k: ByteArray, n: Long, ad: ByteArray, ciphertext: ByteArray): ByteArray {
        if (ciphertext.size < TAGLEN) throw NoiseException("Message too short to be authentic")
        return aead(false, k, n, ad, ciphertext)
    }

    private fun aead(encrypting: Boolean, k: ByteArray, n: Long, ad: ByteArray, input: ByteArray): ByteArray {
        val cipher = ChaCha20Poly1305()
        cipher.init(encrypting, AEADParameters(KeyParameter(k), TAGLEN * 8, nonce(n), ad))
        val output = ByteArray(cipher.getOutputSize(input.size))
        try {
            val written = cipher.processBytes(input, 0, input.size, output, 0)
            cipher.doFinal(output, written)
        } catch (e: InvalidCipherTextException) {
            output.fill(0)
            throw NoiseException("Message is not authentic", e)
        }
        return output
    }
}

/**
 * A key and the count of messages it has protected (section 5.1).
 *
 * During a handshake the state has no key at first, and then, as the specification has it,
 * passes text through unchanged. [transport] states are the ones a finished handshake hands
 * out: they always have a key, and refuse to work once it is destroyed rather than let
 * anything through in the clear.
 */
class CipherState internal constructor(private val transport: Boolean = false) {
    private var k: ByteArray? = null
    private var n = 0L
    private var destroyed = false

    @Synchronized
    internal fun initializeKey(key: ByteArray?) {
        k?.fill(0)
        k = key
        n = 0
    }

    @Synchronized
    internal fun hasKey() = k != null

    /** Moves to message number [nonce]. For tests of the last numbers only. */
    @Synchronized
    internal fun setNonce(nonce: Long) {
        n = nonce
    }

    private fun key(): ByteArray? {
        if (destroyed) throw NoiseException("Key destroyed")
        if (transport && k == null) throw NoiseException("No key")
        return k
    }

    /** Encrypts [plaintext], bound to [ad]. In a handshake without a key yet, returns it as it is. */
    @Synchronized
    @Throws(NoiseException::class)
    fun encryptWithAd(ad: ByteArray, plaintext: ByteArray): ByteArray {
        val key = key() ?: return plaintext
        checkNonce()
        return Noise.encrypt(key, n, ad, plaintext).also { n++ }
    }

    /**
     * Decrypts [ciphertext] and checks it was made with this key, for this place in the
     * sequence and bound to [ad]. A message that fails does not count: the sequence stays put.
     */
    @Synchronized
    @Throws(NoiseException::class)
    fun decryptWithAd(ad: ByteArray, ciphertext: ByteArray): ByteArray {
        val key = key() ?: return ciphertext
        checkNonce()
        return Noise.decrypt(key, n, ad, ciphertext).also { n++ }
    }

    /** 2^64 - 1 is reserved: a key that got there must not be used again (section 5.1). */
    private fun checkNonce() {
        if (n == MAX_NONCE) throw NoiseException("Too many messages under one key")
    }

    /** Forgets the key, for good: the state refuses to work afterwards. */
    @Synchronized
    fun destroy() {
        initializeKey(null)
        destroyed = true
    }

    private companion object {
        /** 2^64 - 1, as an unsigned number. */
        const val MAX_NONCE = -1L
    }
}

/** The chaining key and the handshake hash, which absorb everything said and agreed (section 5.2). */
internal class SymmetricState(protocolName: String) {
    val cipher = CipherState()
    private var ck: ByteArray
    var h: ByteArray
        private set

    init {
        val name = protocolName.toByteArray(Charsets.US_ASCII)
        h = if (name.size <= Noise.HASHLEN) name.copyOf(Noise.HASHLEN) else Noise.hash(name)
        ck = h.copyOf()
    }

    fun mixKey(inputKeyMaterial: ByteArray) {
        val (newCk, tempK) = Noise.hkdf2(ck, inputKeyMaterial)
        inputKeyMaterial.fill(0)
        ck.fill(0)
        ck = newCk
        cipher.initializeKey(tempK)
    }

    fun mixHash(data: ByteArray) {
        h = Noise.hash(h, data)
    }

    fun encryptAndHash(plaintext: ByteArray): ByteArray =
        cipher.encryptWithAd(h, plaintext).also(::mixHash)

    fun decryptAndHash(ciphertext: ByteArray): ByteArray =
        cipher.decryptWithAd(h, ciphertext).also { mixHash(ciphertext) }

    /**
     * The two transport keys, the initiator's sending one first, and one more secret for what
     * is built on top of the session. Ends the handshake.
     *
     * The transport keys are exactly those of the specification (section 5.2). The extra secret
     * is the third output of the same HKDF, which the specification defines but Split() leaves
     * unused: a key as secret as the other two, and independent of them.
     */
    fun split(): Triple<CipherState, CipherState, ByteArray> {
        val (k1, k2, extra) = Noise.hkdf3(ck, ByteArray(0))
        ck.fill(0)
        cipher.destroy()
        return Triple(
            CipherState(transport = true).apply { initializeKey(k1) },
            CipherState(transport = true).apply { initializeKey(k2) },
            extra,
        )
    }
}

/**
 * One side of an XX handshake (sections 5.3 and 7.5):
 *
 *     -> e
 *     <- e, ee, s, es
 *     -> s, se
 *
 * Call [writeMessage] and [readMessage] in turn, the initiator writing first, until
 * [isComplete]; then [split]. Any exception is final: the handshake cannot go on.
 *
 * [prologue] is what both sides must agree on beforehand, here the name and version of the
 * protocol built on top: with different prologues the handshake fails. [fixedEphemeral] makes
 * the handshake repeatable, for testing against published vectors only: it is out of reach of
 * the rest of the app, since a one-time key used twice would give the session keys away.
 */
class NoiseHandshake internal constructor(
    private val initiator: Boolean,
    prologue: ByteArray,
    private val s: NoiseKeyPair,
    private val fixedEphemeral: NoiseKeyPair?,
) {
    /** A handshake with a fresh one-time key, as every real one must have (section 14). */
    constructor(initiator: Boolean, prologue: ByteArray, s: NoiseKeyPair) : this(initiator, prologue, s, null)

    private val symmetric = SymmetricState(Noise.PROTOCOL_NAME)
    private var e: NoiseKeyPair? = null
    private var re: ByteArray? = null

    /** The other side's static key, once it has sent it. */
    var remoteStatic: ByteArray? = null
        private set

    private var step = 0
    private var failed = false

    init {
        symmetric.mixHash(prologue)
    }

    val isComplete: Boolean get() = step == PATTERN.size

    /** A message read, and the handshake hash as it stood when its payload was written. */
    class Received(val payload: ByteArray, val hashBeforePayload: ByteArray)

    /**
     * Writes the next handshake message. [payload] is given the handshake hash, which by then
     * covers everything sent so far in both directions, this message's keys included: signing
     * it ties the signer to this very handshake and to no other.
     */
    @Throws(NoiseException::class)
    fun writeMessage(payload: (handshakeHash: ByteArray) -> ByteArray): ByteArray = guarded(writing = true) { tokens ->
        var message = ByteArray(0)
        for (token in tokens) {
            when (token) {
                Token.E -> {
                    if (e != null) throw NoiseException("Ephemeral key already set")
                    val ephemeral = fixedEphemeral ?: NoiseKeyPair.generate()
                    e = ephemeral
                    message += ephemeral.publicKey
                    symmetric.mixHash(ephemeral.publicKey)
                }

                Token.S -> message += symmetric.encryptAndHash(s.publicKey)
                else -> mixDh(token)
            }
        }
        message += symmetric.encryptAndHash(payload(symmetric.h.copyOf()))
        if (message.size > Noise.MAX_MESSAGE) throw NoiseException("Handshake message too long")
        message
    }

    @Throws(NoiseException::class)
    fun readMessage(message: ByteArray): Received = guarded(writing = false) { tokens ->
        if (message.size > Noise.MAX_MESSAGE) throw NoiseException("Handshake message too long")
        var offset = 0
        fun take(length: Int): ByteArray {
            if (message.size - offset < length) throw NoiseException("Handshake message too short")
            return message.copyOfRange(offset, offset + length).also { offset += length }
        }
        for (token in tokens) {
            when (token) {
                Token.E -> {
                    if (re != null) throw NoiseException("Ephemeral key already set")
                    re = take(Noise.DHLEN).also(symmetric::mixHash)
                }

                Token.S -> {
                    if (remoteStatic != null) throw NoiseException("Static key already set")
                    val length = if (symmetric.cipher.hasKey()) Noise.DHLEN + Noise.TAGLEN else Noise.DHLEN
                    remoteStatic = symmetric.decryptAndHash(take(length))
                }

                else -> mixDh(token)
            }
        }
        val hashBeforePayload = symmetric.h.copyOf()
        Received(symmetric.decryptAndHash(take(message.size - offset)), hashBeforePayload)
    }

    /** The DH tokens: which keys meet depends on which side this is (section 5.3). */
    private fun mixDh(token: Token) {
        val ephemeral = e ?: throw NoiseException("No ephemeral key yet")
        val theirEphemeral = re ?: throw NoiseException("No ephemeral key from the other side yet")
        val shared = when (token) {
            Token.EE -> ephemeral.dh(theirEphemeral)
            // "es": the initiator's ephemeral key with the responder's static key.
            Token.ES -> if (initiator) ephemeral.dh(theirStatic()) else s.dh(theirEphemeral)
            // "se": the initiator's static key with the responder's ephemeral key.
            Token.SE -> if (initiator) s.dh(theirEphemeral) else ephemeral.dh(theirStatic())
            else -> throw IllegalStateException()
        }
        symmetric.mixKey(shared)
    }

    private fun theirStatic() = remoteStatic ?: throw NoiseException("No static key from the other side yet")

    private fun <T> guarded(writing: Boolean, block: (List<Token>) -> T): T {
        if (failed) throw NoiseException("Handshake already failed")
        if (isComplete) throw NoiseException("Handshake already complete")
        // The initiator writes the even messages, the responder the odd ones.
        if (writing != (initiator == (step % 2 == 0))) throw NoiseException("Handshake message out of turn")
        try {
            return block(PATTERN[step]).also { step++ }
        } catch (e: NoiseException) {
            failed = true
            throw e
        }
    }

    /**
     * Ends the handshake. Returns the key to send with, the key to receive with, the final
     * handshake hash, which is the same on both sides and unique to this session, and a secret
     * that both sides share and nobody else knows, for what is built on top.
     */
    @Throws(NoiseException::class)
    fun split(): Session {
        if (failed || !isComplete) throw NoiseException("Handshake not complete")
        failed = true // Nothing more may be done with this handshake.
        val (c1, c2, secret) = symmetric.split()
        e?.destroy()
        // c1 protects what the initiator sends, c2 what the responder sends.
        return if (initiator) Session(c1, c2, symmetric.h.copyOf(), secret) else Session(c2, c1, symmetric.h.copyOf(), secret)
    }

    class Session(
        val sending: CipherState,
        val receiving: CipherState,
        val handshakeHash: ByteArray,
        val secret: ByteArray,
    )

    private enum class Token { E, S, EE, ES, SE }

    private companion object {
        val PATTERN = listOf(
            listOf(Token.E),
            listOf(Token.E, Token.EE, Token.S, Token.ES),
            listOf(Token.S, Token.SE),
        )
    }
}
