package io.github.usernamealreadytakensht.messagesapp.p2p.relay

import io.github.usernamealreadytakensht.messagesapp.p2p.Duplex
import io.github.usernamealreadytakensht.messagesapp.p2p.Keys
import io.github.usernamealreadytakensht.messagesapp.p2p.Route
import io.github.usernamealreadytakensht.messagesapp.p2p.Signer
import io.github.usernamealreadytakensht.messagesapp.p2p.SocketDuplex
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import io.github.usernamealreadytakensht.messagesapp.p2p.closeQuietly
import io.github.usernamealreadytakensht.messagesapp.p2p.openSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Socket
import java.security.GeneralSecurityException

/**
 * Reaches peers across the Internet through a relay server, for devices that cannot connect to
 * each other directly (different networks, routers in between).
 *
 * The client keeps one control connection to the relay, registered under this device's id and
 * proven with its key. To reach a peer it opens a second connection and asks for that id; the
 * relay tells the peer, which opens a connection of its own, and the relay then copies bytes
 * between the two. The usual handshake runs over that pipe, end to end: the relay cannot pose
 * as either device. Until links are encrypted it can, however, read what passes through.
 *
 * The protocol is lines of text, see the relay module.
 */
class RelayClient(
    private val host: String,
    private val port: Int,
    private val signer: Signer,
    private val scope: CoroutineScope,
    /** Receives the stream of a peer that dialed this device. */
    private val onIncoming: suspend (Duplex) -> Unit,
) {
    private val _online = MutableStateFlow(false)

    /** Whether this device is registered with the relay, hence reachable. */
    val online: StateFlow<Boolean> = _online.asStateFlow()

    private var job: Job? = null

    @Volatile
    private var control: Socket? = null

    /** Connects to the relay and stays registered, reconnecting as needed, until [stop]. */
    @Synchronized
    fun start() {
        if (job != null) return
        job = scope.launch(Dispatchers.IO) {
            var retryMs = FIRST_RETRY_MS
            while (isActive) {
                try {
                    session { retryMs = FIRST_RETRY_MS }
                } catch (_: IOException) {
                }
                _online.value = false
                delay(retryMs)
                retryMs = (retryMs * 2).coerceAtMost(MAX_RETRY_MS)
            }
        }
    }

    @Synchronized
    fun stop() {
        job?.cancel()
        job = null
        control?.closeQuietly()
        _online.value = false
    }

    /** A route to [peerId] through the relay. Dialing fails if the peer is not registered. */
    fun routeTo(peerId: String): Route = RelayRoute(peerId)

    /** One registration with the relay, until the connection drops. */
    private suspend fun session(onRegistered: () -> Unit) {
        val socket = openSocket(host, port)
        control = socket
        try {
            socket.soTimeout = REPLY_TIMEOUT_MS
            val input = socket.getInputStream()
            val output = socket.getOutputStream()

            writeLine(output, "REGISTER ${Keys.encode(signer.publicKey)}")
            val nonce = expect(input, "CHALLENGE")
            val proof = try {
                signer.sign(Keys.statement(PURPOSE, Keys.decode(nonce) ?: throw IOException("Bad challenge")))
            } catch (e: GeneralSecurityException) {
                throw IOException("Cannot sign", e)
            }
            writeLine(output, "PROVE ${Keys.encode(proof)}")
            expect(input, "OK")

            _online.value = true
            onRegistered()
            // The relay answers each ping, so a silent connection is a dead one.
            socket.soTimeout = (PING_INTERVAL_MS * 2.5).toInt()
            val pinger = scope.launch(Dispatchers.IO) {
                try {
                    while (true) {
                        delay(PING_INTERVAL_MS)
                        writeLine(output, "PING")
                    }
                } catch (_: IOException) {
                    socket.closeQuietly()
                }
            }
            try {
                while (true) {
                    val line = readLine(input)
                    if (line.startsWith("INCOMING ")) {
                        val token = line.removePrefix("INCOMING ")
                        scope.launch(Dispatchers.IO) { answer(token) }
                    }
                }
            } finally {
                pinger.cancel()
            }
        } finally {
            socket.closeQuietly()
        }
    }

    /** Joins the pipe a peer asked the relay for. */
    private suspend fun answer(token: String) {
        val socket = try {
            openSocket(host, port)
        } catch (_: IOException) {
            return
        }
        try {
            socket.soTimeout = REPLY_TIMEOUT_MS
            writeLine(socket.getOutputStream(), "ACCEPT $token")
            expect(socket.getInputStream(), "OK")
            socket.soTimeout = 0
        } catch (_: IOException) {
            socket.closeQuietly()
            return
        }
        onIncoming(SocketDuplex(socket))
    }

    private inner class RelayRoute(private val peerId: String) : Route {
        override val transport: Transport get() = Transport.INTERNET

        override suspend fun dial(): Duplex = withContext(Dispatchers.IO) {
            val socket = openSocket(host, port)
            try {
                socket.soTimeout = REPLY_TIMEOUT_MS
                writeLine(socket.getOutputStream(), "CONNECT $peerId")
                expect(socket.getInputStream(), "OK")
                socket.soTimeout = 0
                SocketDuplex(socket)
            } catch (e: IOException) {
                socket.closeQuietly()
                throw e
            }
        }
    }

    companion object {
        const val DEFAULT_PORT = 47900
        private const val PURPOSE = "MessagesApp relay v1"
        private const val REPLY_TIMEOUT_MS = 20_000
        private const val PING_INTERVAL_MS = 25_000L
        private const val FIRST_RETRY_MS = 2_000L
        private const val MAX_RETRY_MS = 60_000L
        private const val MAX_LINE_BYTES = 2048

        private fun writeLine(output: OutputStream, line: String) {
            synchronized(output) {
                output.write("$line\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }
        }

        /**
         * Reads one line, a byte at a time: nothing past the line end may be consumed, since the
         * bytes that follow an "OK" belong to the peer's stream.
         */
        private fun readLine(input: InputStream): String {
            val bytes = ByteArray(MAX_LINE_BYTES)
            var length = 0
            while (true) {
                val byte = input.read()
                if (byte < 0) throw IOException("Relay closed the connection")
                if (byte == '\n'.code) return String(bytes, 0, length, Charsets.UTF_8)
                if (length == bytes.size) throw IOException("Line too long")
                bytes[length++] = byte.toByte()
            }
        }

        /** Reads a line that must start with [verb], and returns what follows it. */
        private fun expect(input: InputStream, verb: String): String {
            val line = readLine(input)
            if (line != verb && !line.startsWith("$verb ")) throw IOException("Relay said: $line")
            return line.removePrefix(verb).trim()
        }
    }
}
