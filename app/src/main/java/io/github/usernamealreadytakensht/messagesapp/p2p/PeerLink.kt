package io.github.usernamealreadytakensht.messagesapp.p2p

import org.json.JSONArray
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException
import java.security.GeneralSecurityException

/**
 * An open connection to one peer, whose identity has been proven, and on which everything is
 * encrypted for that peer alone.
 *
 * No server sits between the two devices: the link ends in the two apps, so what it protects
 * is protected from end to end, whatever carries it.
 */
internal class PeerLink private constructor(
    private val duplex: Duplex,
    private val input: DataInputStream,
    private val output: DataOutputStream,
    private val session: NoiseHandshake.Session,
    private val ratchet: Ratchet,
    val remote: Identity,
    val transport: Transport,
    /** True when this device dialed the connection, false when it accepted it. */
    val initiatedByUs: Boolean,
    val createdAt: Long,
    /** The call this link was opened for, and nothing else, by whoever dialed it; null for the link of a peer. */
    val line: String?,
) {
    private val writeLock = Mutex()
    private val readLock = Any()

    @Volatile
    private var lastHeardNanos = System.nanoTime()

    val isClosed: Boolean get() = duplex.isClosed

    /**
     * What this link alone has, and both its ends know: the hash of all that was said to make
     * it, keys included. Two links never share one, so that what is derived from it speaks of
     * this link and of no other. No secret.
     */
    val binding: ByteArray get() = session.handshakeHash.copyOf()

    /** How long the peer has been silent. Pings keep a live link talking. */
    val silentForMs: Long get() = (System.nanoTime() - lastHeardNanos) / 1_000_000

    /**
     * Sends [frame], cut into records, each padded so that someone watching the link learns its
     * size only to the nearest [PAD_BYTES]. A record is encrypted twice: by the [Ratchet], with
     * a key that serves for it alone, then as one Noise transport message.
     */
    @Throws(IOException::class)
    suspend fun send(frame: Frame) = withContext(Dispatchers.IO) {
        val bytes = Wire.encode(frame)
        if (bytes.size > Wire.MAX_FRAME_BYTES) throw FrameTooLarge(bytes.size)
        writeLock.withLock {
            try {
                var offset = 0
                do {
                    val length = minOf(bytes.size - offset, MAX_CHUNK_BYTES)
                    val last = offset + length == bytes.size
                    val record = ByteArray(paddedSize(RECORD_HEADER_BYTES + length))
                    record[0] = if (last) RECORD_LAST else RECORD_MORE
                    record[1] = (length ushr 8).toByte()
                    record[2] = length.toByte()
                    bytes.copyInto(record, RECORD_HEADER_BYTES, offset, offset + length)
                    // Both under the write lock: the ratchet numbers what it encrypts, and
                    // records must reach the other side in that order.
                    writeMessage(output, session.sending.encryptWithAd(NO_AD, ratchet.encrypt(record)))
                    offset += length
                } while (!last)
                output.flush()
            } catch (e: NoiseException) {
                // The key is spent. Nothing more can be said on this link.
                close()
                throw IOException(e.message, e)
            }
        }
    }

    /**
     * Blocks until the next frame; throws when the link is closed.
     *
     * The stream delivers records in order, so one that does not decrypt was forged or damaged
     * and nothing after it can be trusted: the link is closed. Cutting the stream short cannot
     * pass for the end of a frame either, since a frame ends only on a record that says so.
     */
    @Throws(IOException::class)
    fun read(): Frame = synchronized(readLock) {
        val frame = ByteArrayOutputStream()
        try {
            do {
                val record = ratchet.decrypt(session.receiving.decryptWithAd(NO_AD, readMessage(input)))
                if (record.size < RECORD_HEADER_BYTES) throw IOException("Record too short")
                val last = when (record[0]) {
                    RECORD_LAST -> true
                    RECORD_MORE -> false
                    else -> throw IOException("Unknown kind of record")
                }
                val length = ((record[1].toInt() and 0xff) shl 8) or (record[2].toInt() and 0xff)
                if (length > record.size - RECORD_HEADER_BYTES) throw IOException("Bad record length")
                if (frame.size() + length > Wire.MAX_FRAME_BYTES) throw IOException("Frame too large")
                frame.write(record, RECORD_HEADER_BYTES, length)
            } while (!last)
        } catch (e: NoiseException) {
            close()
            throw IOException(e.message, e)
        } catch (e: IOException) {
            close()
            throw e
        }
        lastHeardNanos = System.nanoTime()
        Wire.decode(frame.toByteArray())
    }

    /** Closes the stream and forgets the session keys: what was said cannot be decrypted again. */
    fun close() {
        duplex.close()
        session.sending.destroy()
        session.receiving.destroy()
        ratchet.destroy()
    }

    companion object {
        /** A link that stays silent this long is dead. */
        const val IDLE_TIMEOUT_MS = 45_000L
        const val PING_INTERVAL_MS = 15_000L
        private const val MAX_NAME_LENGTH = 64

        /**
         * What both sides must agree on before anything else, mixed into the handshake: two
         * versions that do not speak the same protocol cannot link, nor be talked into an
         * older one.
         */
        private val PROLOGUE = "MessagesApp link v${Wire.PROTOCOL_VERSION}".toByteArray(Charsets.US_ASCII)

        /** What each side signs. The role is part of it, so that a proof cannot be sent back. */
        private const val PURPOSE_INITIATOR = "MessagesApp link v${Wire.PROTOCOL_VERSION}, initiator"
        private const val PURPOSE_RESPONDER = "MessagesApp link v${Wire.PROTOCOL_VERSION}, responder"

        private val NO_AD = ByteArray(0)

        private const val RECORD_LAST: Byte = 0
        private const val RECORD_MORE: Byte = 1

        /** Kind of record, then the length of what it carries; padding follows. */
        private const val RECORD_HEADER_BYTES = 3
        const val PAD_BYTES = 256

        /** The largest padded record that fits in a Noise message, with what the two layers add. */
        private const val MAX_RECORD_BYTES =
            (Noise.MAX_MESSAGE - Noise.TAGLEN - Ratchet.OVERHEAD_BYTES) / PAD_BYTES * PAD_BYTES
        private const val MAX_CHUNK_BYTES = MAX_RECORD_BYTES - RECORD_HEADER_BYTES

        /** Room for the identity key, its signature and the longest name. */
        private const val IDENTITY_BYTES = 1024

        private fun paddedSize(size: Int) = (size + PAD_BYTES - 1) / PAD_BYTES * PAD_BYTES

        /** Every Noise message goes with its length ahead, on 16 bits (specification, section 13). */
        @Throws(IOException::class)
        private fun writeMessage(output: DataOutputStream, message: ByteArray) {
            if (message.isEmpty() || message.size > Noise.MAX_MESSAGE) throw IOException("Bad message length")
            output.writeShort(message.size)
            output.write(message)
        }

        @Throws(IOException::class)
        private fun readMessage(input: DataInputStream): ByteArray {
            val length = input.readUnsignedShort()
            // Versions before encryption started with a length on 32 bits, hence two zero bytes.
            if (length == 0) throw IOException("Peer runs a version without encryption")
            return ByteArray(length).also(input::readFully)
        }

        /**
         * Runs the handshake over a fresh stream and returns the encrypted link.
         *
         * The handshake is Noise XX (see [NoiseHandshake]): the two sides exchange one-time
         * keys, and everything after the first message is encrypted. A profile's identity is
         * its signing key, which lives in the keystore and cannot do Noise's arithmetic
         * itself. So each side sends, inside the handshake and encrypted, its identity key
         * and that key's signature over the handshake hash and over [static], its Noise
         * static key. The hash covers every key of this handshake and what the other side
         * said before: the signature proves that the holder of the identity key is the one
         * at this end of this very session, and cannot be replayed into another.
         *
         * The peer's id is computed from its identity key, never taken on its word. When
         * [expected] is given, the dialer checks who answered before saying who it is: only
         * the peer it meant to reach learns its identity. The one dialed can expect someone
         * too, when it was dialed where only that peer is meant to come: anyone else is
         * turned away.
         *
         * The session keys come from the one-time keys: recording the traffic and taking
         * either phone later does not open it. Each side also sends, with its identity, a
         * one-time key for the [Ratchet], covered by the same signature: from there on the
         * keys keep changing, message after message.
         *
         * Blocking, with no timeout of its own: the caller closes [duplex] to give up. Closes
         * nothing on failure.
         */
        @Throws(IOException::class)
        fun open(
            duplex: Duplex,
            transport: Transport,
            signer: Signer,
            static: NoiseKeyPair,
            name: String,
            initiatedByUs: Boolean,
            now: Long,
            expected: String? = null,
            line: String? = null,
            moved: (peerId: String?) -> JSONArray? = { null },
        ): PeerLink {
            val output = DataOutputStream(BufferedOutputStream(duplex.output))
            val input = DataInputStream(BufferedInputStream(duplex.input))
            val handshake = NoiseHandshake(initiatedByUs, PROLOGUE, static)
            val ratchetKey = NoiseKeyPair.generate()
            var theirRatchetKey: ByteArray? = null
            // Said by whoever dials, along with who it is.
            var theirLine: String? = null
            // Who is at the other end, as far as it is known when our identity is written.
            var to = expected

            fun send(message: ByteArray) {
                writeMessage(output, message)
                output.flush()
            }

            /** Our identity, proven for this handshake as it stands at [handshakeHash]. */
            fun proof(handshakeHash: ByteArray): ByteArray {
                val purpose = if (initiatedByUs) PURPOSE_INITIATOR else PURPOSE_RESPONDER
                val signature = try {
                    signer.sign(Keys.statement(purpose, handshakeHash, static.publicKey, ratchetKey.publicKey))
                } catch (e: GeneralSecurityException) {
                    throw NoiseException("Cannot sign", e)
                }
                val identity = JSONObject()
                    .put("key", Keys.encode(signer.publicKey))
                    .put("name", name)
                    .put("sig", Keys.encode(signature))
                    .put("ratchet", Keys.encode(ratchetKey.publicKey))
                    .put("pad", "")
                // For a contact that knew this profile under the key it had on another device.
                moved(to)?.let { identity.put("was", it) }
                if (initiatedByUs && line != null) identity.put("line", line)
                // Filled up to a round size, so that the length of the name does not show.
                val size = identity.toString().toByteArray(Charsets.UTF_8).size
                identity.put("pad", "0".repeat((size + IDENTITY_BYTES - 1) / IDENTITY_BYTES * IDENTITY_BYTES - size))
                return identity.toString().toByteArray(Charsets.UTF_8)
            }

            /** Checks the other side's proof, and returns who it is. */
            fun identify(received: NoiseHandshake.Received): Identity {
                val json = try {
                    JSONObject(String(received.payload, Charsets.UTF_8))
                } catch (e: JSONException) {
                    throw IOException("Unreadable identity", e)
                }
                val theirKey = Keys.decode(json.optString("key")) ?: throw IOException("Unreadable key")
                val theirProof = Keys.decode(json.optString("sig")) ?: throw IOException("Unreadable proof")
                val theirStatic = handshake.remoteStatic ?: throw IOException("No static key")
                val theirRatchet = Keys.decode(json.optString("ratchet"))?.takeIf { it.size == Noise.DHLEN }
                    ?: throw IOException("Unreadable ratchet key")
                if (theirKey.contentEquals(signer.publicKey)) throw IOException("Connected to ourselves")
                val purpose = if (initiatedByUs) PURPOSE_RESPONDER else PURPOSE_INITIATOR
                val statement = Keys.statement(purpose, received.hashBeforePayload, theirStatic, theirRatchet)
                theirRatchetKey = theirRatchet
                theirLine = json.optString("line").take(Wire.MAX_ID_LENGTH).ifEmpty { null }
                if (!Keys.verify(theirKey, statement, theirProof)) {
                    throw IOException("Peer failed to prove its identity")
                }
                val id = Keys.fingerprint(theirKey)
                val was = json.optJSONArray("was")?.let { Succession.verify(it, theirKey) }.orEmpty()
                return Identity(id, json.optString("name").trim().take(MAX_NAME_LENGTH).ifEmpty { id.take(8) }, was)
            }

            try {
                val remote: Identity
                if (initiatedByUs) {
                    // -> e: nothing of ours goes in this message, which is not encrypted.
                    send(handshake.writeMessage { ByteArray(0) })
                    // <- e, ee, s, es
                    remote = identify(handshake.readMessage(readMessage(input)))
                    // Whoever proves it comes after the one expected is the one expected.
                    if (expected != null && remote.id != expected && expected !in remote.was) {
                        throw IOException("Answered by someone else (${remote.id.take(6)})")
                    }
                    to = remote.id
                    // -> s, se
                    send(handshake.writeMessage(::proof))
                } else {
                    handshake.readMessage(readMessage(input))
                    send(handshake.writeMessage(::proof))
                    remote = identify(handshake.readMessage(readMessage(input)))
                    if (expected != null && remote.id != expected && expected !in remote.was) {
                        throw IOException("Dialed by someone else (${remote.id.take(6)})")
                    }
                }
                val session = handshake.split()
                val theirs = theirRatchetKey ?: throw IOException("No ratchet key")
                val ratchet = if (initiatedByUs) {
                    Ratchet.initiator(session.secret, ratchetKey, theirs)
                } else {
                    Ratchet.responder(session.secret, ratchetKey, theirs)
                }
                session.secret.fill(0)
                return PeerLink(duplex, input, output, session, ratchet, remote, transport, initiatedByUs, now,
                    line = if (initiatedByUs) line else theirLine)
            } catch (e: NoiseException) {
                ratchetKey.destroy()
                // Two versions of the app that do not speak the same protocol end up here.
                throw IOException("${e.message} (does the peer run the same version?)", e)
            }
        }
    }
}

/** What was to be sent is larger than anything a link carries: no later try, on any link, gets it through. */
class FrameTooLarge(bytes: Int) : IOException("Frame too large: $bytes bytes")
