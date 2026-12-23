package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.GeneralSecurityException
import java.security.SecureRandom

/** An open connection to one peer, whose identity has been proven. */
internal class PeerLink private constructor(
    private val duplex: Duplex,
    private val input: DataInputStream,
    private val output: DataOutputStream,
    val remote: Identity,
    val transport: Transport,
    /** True when this device dialed the connection, false when it accepted it. */
    val initiatedByUs: Boolean,
    val createdAt: Long,
) {
    private val writeLock = Mutex()

    @Volatile
    private var lastHeardNanos = System.nanoTime()

    val isClosed: Boolean get() = duplex.isClosed

    /** How long the peer has been silent. Pings keep a live link talking. */
    val silentForMs: Long get() = (System.nanoTime() - lastHeardNanos) / 1_000_000

    @Throws(IOException::class)
    suspend fun send(frame: Frame) = withContext(Dispatchers.IO) {
        writeLock.withLock { Wire.write(output, frame) }
    }

    /** Blocks until the next frame; throws when the link is closed. */
    @Throws(IOException::class)
    fun read(): Frame = Wire.read(input).also { lastHeardNanos = System.nanoTime() }

    fun close() = duplex.close()

    companion object {
        /** A link that stays silent this long is dead. */
        const val IDLE_TIMEOUT_MS = 45_000L
        const val PING_INTERVAL_MS = 15_000L
        private const val MAX_NAME_LENGTH = 64
        private const val NONCE_BYTES = 32
        private const val PURPOSE = "MessagesApp link v2"

        /**
         * Runs the handshake over a fresh stream: each side states its public key and a random
         * nonce, then signs the other's nonce to prove it holds the matching private key. The
         * peer's id is computed from its key, never taken on its word.
         *
         * This authenticates the peer but does not encrypt the link.
         *
         * Blocking, with no timeout of its own: the caller closes [duplex] to give up. Closes
         * nothing on failure.
         */
        @Throws(IOException::class)
        fun open(
            duplex: Duplex,
            transport: Transport,
            signer: Signer,
            name: String,
            initiatedByUs: Boolean,
            now: Long,
        ): PeerLink {
            val output = DataOutputStream(BufferedOutputStream(duplex.output))
            val input = DataInputStream(BufferedInputStream(duplex.input))
            val ourKey = signer.publicKey
            val ourNonce = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes)

            Wire.write(output, Frame.Hello(Keys.encode(ourKey), name, Keys.encode(ourNonce), Wire.PROTOCOL_VERSION))
            val hello = Wire.read(input) as? Frame.Hello ?: throw IOException("Expected a hello")
            if (hello.version < Wire.PROTOCOL_VERSION) throw IOException("Peer runs an older version")
            val theirKey = Keys.decode(hello.key) ?: throw IOException("Unreadable key")
            val theirNonce = Keys.decode(hello.nonce)?.takeIf { it.size >= NONCE_BYTES / 2 }
                ?: throw IOException("Unreadable nonce")
            if (theirKey.contentEquals(ourKey)) throw IOException("Connected to ourselves")

            val proof = try {
                signer.sign(Keys.statement(PURPOSE, ourKey, theirKey, theirNonce))
            } catch (e: GeneralSecurityException) {
                throw IOException("Cannot sign", e)
            }
            Wire.write(output, Frame.Auth(Keys.encode(proof)))
            val auth = Wire.read(input) as? Frame.Auth ?: throw IOException("Expected a proof")
            val theirProof = Keys.decode(auth.signature) ?: throw IOException("Unreadable proof")
            if (!Keys.verify(theirKey, Keys.statement(PURPOSE, theirKey, ourKey, ourNonce), theirProof)) {
                throw IOException("Peer failed to prove its identity")
            }

            val id = Keys.fingerprint(theirKey)
            val theirName = hello.name.trim().take(MAX_NAME_LENGTH).ifEmpty { id.take(8) }
            return PeerLink(duplex, input, output, Identity(id, theirName), transport, initiatedByUs, now)
        }
    }
}
