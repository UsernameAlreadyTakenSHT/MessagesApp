package io.github.usernamealreadytakensht.messagesapp.relay

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Relay server of MessagesApp's Internet transport.
 *
 * It lets two devices that cannot connect to each other directly meet on a machine both can
 * reach, and then copies bytes between them. It stores nothing.
 *
 * The protocol is lines of UTF-8 text ending in "\n". The first line of a connection says what
 * the connection is for:
 *
 * - `REGISTER <public key>`: a device announces itself. The relay answers `CHALLENGE <nonce>`,
 *   the device `PROVE <signature of the nonce>`, the relay `OK`. The connection then stays open:
 *   the device sends `PING` (answered `PONG`), and the relay sends `INCOMING <token>` when
 *   someone asks for that device. A device is known by its id, the fingerprint of its key, so
 *   nobody can register under another device's id.
 * - `CONNECT <id>`: a device asks for a pipe to another. The relay answers `OK` once the other
 *   end has joined, or `ERR <reason>`.
 * - `ACCEPT <token>`: the device that was asked for joins the pipe. The relay answers `OK`.
 *
 * After `OK`, a `CONNECT` and its `ACCEPT` connection are one byte pipe. The devices
 * authenticate each other over it, so the relay cannot pose as either; but it sees whatever
 * they do not encrypt.
 *
 * This is a small server meant for a few users: it has no rate limiting and no TLS.
 */
class RelayServer(private val port: Int = DEFAULT_PORT) {
    private val devices = ConcurrentHashMap<String, Device>()
    private val pipes = ConcurrentHashMap<String, PendingPipe>()
    private val random = SecureRandom()
    private val threads = Executors.newCachedThreadPool { task -> Thread(task).apply { isDaemon = true } }
    private var server: ServerSocket? = null

    /** Starts serving and returns the port in use (pass port 0 to get a free one). */
    @Synchronized
    fun start(): Int {
        server?.let { return it.localPort }
        val socket = ServerSocket(port)
        server = socket
        threads.execute {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    return@execute
                }
                threads.execute { serve(client) }
            }
        }
        return socket.localPort
    }

    @Synchronized
    fun stop() {
        server?.closeQuietly()
        server = null
        devices.values.forEach { it.socket.closeQuietly() }
        pipes.values.forEach { it.dialer.closeQuietly() }
        threads.shutdownNow()
    }

    private fun serve(socket: Socket) {
        var handedOver = false
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = REPLY_TIMEOUT_MS
            val line = readLine(socket.getInputStream())
            val argument = line.substringAfter(' ', "")
            when (line.substringBefore(' ')) {
                "REGISTER" -> register(socket, argument)
                "CONNECT" -> connect(socket, argument)
                "ACCEPT" -> handedOver = accept(socket, argument)
            }
        } catch (_: IOException) {
        } finally {
            // An accepted connection now belongs to the thread that runs its pipe.
            if (!handedOver) socket.closeQuietly()
        }
    }

    private fun register(socket: Socket, encodedKey: String) {
        val input = socket.getInputStream()
        val key = decode(encodedKey) ?: throw IOException("Bad key")
        val nonce = ByteArray(32).also(random::nextBytes)
        writeLine(socket.getOutputStream(), "CHALLENGE ${encode(nonce)}")
        val proof = decode(expect(input, "PROVE")) ?: throw IOException("Bad proof")
        if (!verify(key, statement(PURPOSE, nonce), proof)) {
            writeLine(socket.getOutputStream(), "ERR proof")
            return
        }

        val device = Device(fingerprint(key), socket)
        // The same device registering again (it lost its connection) replaces its old entry.
        devices.put(device.id, device)?.socket?.closeQuietly()
        try {
            device.send("OK")
            socket.soTimeout = IDLE_TIMEOUT_MS
            while (true) {
                if (readLine(input) == "PING") device.send("PONG")
            }
        } finally {
            devices.remove(device.id, device)
        }
    }

    private fun connect(dialer: Socket, targetId: String) {
        val output = dialer.getOutputStream()
        val target = devices[targetId]
        if (target == null) {
            writeLine(output, "ERR offline")
            return
        }
        val token = encode(ByteArray(16).also(random::nextBytes))
        val pipe = PendingPipe(dialer)
        pipes[token] = pipe
        try {
            target.send("INCOMING $token")
            val joined = pipe.joined.await(REPLY_TIMEOUT_MS.toLong(), TimeUnit.MILLISECONDS)
            // If the token is gone, the other end took it at the last moment: wait for it.
            if (!joined && pipes.remove(token) != null) {
                writeLine(output, "ERR timeout")
                return
            }
            pipe.joined.await()
        } catch (e: InterruptedException) {
            throw IOException(e)
        } finally {
            pipes.remove(token)
        }

        val answerer = pipe.answerer ?: return
        try {
            writeLine(answerer.getOutputStream(), "OK")
            writeLine(output, "OK")
            dialer.soTimeout = IDLE_TIMEOUT_MS
            answerer.soTimeout = IDLE_TIMEOUT_MS
            threads.execute { copy(answerer, dialer) }
            copy(dialer, answerer)
        } finally {
            answerer.closeQuietly()
        }
    }

    /** Joins a pending pipe. Returns whether the socket was handed over to it. */
    private fun accept(answerer: Socket, token: String): Boolean {
        val pipe = pipes.remove(token) ?: return false
        pipe.answerer = answerer
        pipe.joined.countDown()
        return true
    }

    /** Copies one direction of a pipe; when it ends, both ends are closed. */
    private fun copy(from: Socket, to: Socket) {
        try {
            val input = from.getInputStream()
            val output = to.getOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                output.flush()
            }
        } catch (_: IOException) {
        } finally {
            from.closeQuietly()
            to.closeQuietly()
        }
    }

    private class Device(val id: String, val socket: Socket) {
        fun send(line: String) = writeLine(socket.getOutputStream(), line)
    }

    private class PendingPipe(val dialer: Socket) {
        val joined = CountDownLatch(1)

        @Volatile
        var answerer: Socket? = null
    }

    companion object {
        const val DEFAULT_PORT = 47900
        private const val PURPOSE = "MessagesApp relay v1"
        private const val REPLY_TIMEOUT_MS = 20_000

        /** Devices ping every 25 s, and linked peers every 15 s: longer silence means gone. */
        private const val IDLE_TIMEOUT_MS = 90_000
        private const val MAX_LINE_BYTES = 2048

        private fun writeLine(output: OutputStream, line: String) {
            synchronized(output) {
                output.write("$line\n".toByteArray(Charsets.UTF_8))
                output.flush()
            }
        }

        /** Reads one line a byte at a time, so as not to swallow the stream that may follow. */
        private fun readLine(input: InputStream): String {
            val bytes = ByteArray(MAX_LINE_BYTES)
            var length = 0
            while (true) {
                val byte = input.read()
                if (byte < 0) throw IOException("Connection closed")
                if (byte == '\n'.code) return String(bytes, 0, length, Charsets.UTF_8)
                if (length == bytes.size) throw IOException("Line too long")
                bytes[length++] = byte.toByte()
            }
        }

        private fun expect(input: InputStream, verb: String): String {
            val line = readLine(input)
            if (!line.startsWith("$verb ")) throw IOException("Expected $verb")
            return line.removePrefix(verb).trim()
        }

        // The app derives ids and signs the same way: see its Keys object.

        private fun fingerprint(publicKey: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(publicKey).take(16).joinToString("") { "%02x".format(it) }

        private fun verify(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean = try {
            val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(publicKey))
            Signature.getInstance("SHA256withECDSA").run {
                initVerify(key)
                update(data)
                verify(signature)
            }
        } catch (_: GeneralSecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

        private fun statement(purpose: String, part: ByteArray): ByteArray {
            val bytes = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(bytes).use { out ->
                out.writeUTF(purpose)
                out.writeInt(part.size)
                out.write(part)
            }
            return bytes.toByteArray()
        }

        private fun encode(bytes: ByteArray): String = Base64.getEncoder().withoutPadding().encodeToString(bytes)

        private fun decode(text: String): ByteArray? = try {
            Base64.getDecoder().decode(text)
        } catch (_: IllegalArgumentException) {
            null
        }

        private fun java.io.Closeable.closeQuietly() {
            try {
                close()
            } catch (_: IOException) {
            }
        }
    }
}

fun main(args: Array<String>) {
    val port = args.firstOrNull()?.toIntOrNull() ?: RelayServer.DEFAULT_PORT
    val actual = RelayServer(port).start()
    println("MessagesApp relay listening on port $actual. Ctrl+C to stop.")
    Thread.currentThread().join()
}
