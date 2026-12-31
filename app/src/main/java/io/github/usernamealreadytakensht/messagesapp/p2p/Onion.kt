package io.github.usernamealreadytakensht.messagesapp.p2p

import java.security.SecureRandom
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Tor onion addresses, written without their `.onion` suffix. */
object Onion {
    /** A version 3 address: 56 characters of base32. */
    private val V3 = Regex("[a-z2-7]{56}")

    /** The port every device's onion service answers on. */
    const val PORT = 47800

    fun isValid(address: String): Boolean = V3.matches(address)
}

/**
 * A way to a peer through a SOCKS5 proxy on this device, which is how Tor is used: the proxy is
 * given the host name as it is and finds its own way there.
 *
 * @property apart what sets this stream apart: Tor never puts two streams that say a different
 *   one on the same circuit. Null for the circuits everything else shares.
 */
data class SocksRoute(
    val proxyPort: Int,
    val host: String,
    val port: Int,
    override val transport: Transport = Transport.TOR,
    private val apart: String? = null,
    private val waitMs: Int = CONNECT_TIMEOUT_MS,
) : Route {
    override fun apart(): Route =
        copy(apart = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }, waitMs = APART_TIMEOUT_MS)

    override suspend fun dial(): Duplex = withContext(Dispatchers.IO) {
        val socket = Socket()
        try {
            // Spelled out: Android's loopback address is the IPv6 one, where Tor does not listen.
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), proxyPort), PROXY_TIMEOUT_MS)
            // Reaching an onion service takes Tor a while; never wait for it forever.
            socket.soTimeout = waitMs
            val output = socket.getOutputStream()
            val input = DataInputStream(socket.getInputStream())

            // Greeting: version 5, one method offered: a name and a password, or none.
            val method = if (apart == null) 0 else 2
            output.write(byteArrayOf(5, 1, method.toByte()))
            output.flush()
            if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != method) {
                throw IOException("The proxy refused the greeting")
            }
            if (apart != null) {
                // Tor asks nothing of them: it only keeps apart what gives different ones.
                val mark = apart.toByteArray(Charsets.US_ASCII)
                output.write(byteArrayOf(1, mark.size.toByte()) + mark + byteArrayOf(mark.size.toByte()) + mark)
                output.flush()
                if (input.readUnsignedByte() != 1 || input.readUnsignedByte() != 0) {
                    throw IOException("The proxy refused to set the stream apart")
                }
            }

            val name = host.toByteArray(Charsets.US_ASCII)
            if (name.isEmpty() || name.size > 255) throw IOException("Bad host name")
            // Request: version 5, connect, reserved, address type "domain name".
            output.write(byteArrayOf(5, 1, 0, 3, name.size.toByte()) + name +
                byteArrayOf((port shr 8).toByte(), port.toByte()))
            output.flush()

            if (input.readUnsignedByte() != 5) throw IOException("Not a SOCKS5 reply")
            val status = input.readUnsignedByte()
            if (status != 0) throw IOException("The proxy could not connect: $status")
            input.readUnsignedByte() // reserved
            // The address the proxy bound, which nobody needs, then its port.
            val bound = when (input.readUnsignedByte()) {
                1 -> 4
                4 -> 16
                3 -> input.readUnsignedByte()
                else -> throw IOException("Unknown address type")
            }
            input.skipBytes(bound + 2)

            socket.soTimeout = 0
            SocketDuplex(socket)
        } catch (e: Exception) {
            socket.closeQuietly()
            throw e as? IOException ?: IOException(e)
        }
    }

    private companion object {
        const val PROXY_TIMEOUT_MS = 5_000
        const val CONNECT_TIMEOUT_MS = 120_000

        /** Someone is waiting for it, looking at the screen. */
        const val APART_TIMEOUT_MS = 20_000
    }
}
