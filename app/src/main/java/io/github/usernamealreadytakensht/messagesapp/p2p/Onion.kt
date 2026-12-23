package io.github.usernamealreadytakensht.messagesapp.p2p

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
 */
data class SocksRoute(
    val proxyPort: Int,
    val host: String,
    val port: Int,
    override val transport: Transport = Transport.TOR,
) : Route {
    override suspend fun dial(): Duplex = withContext(Dispatchers.IO) {
        val socket = Socket()
        try {
            // Spelled out: Android's loopback address is the IPv6 one, where Tor does not listen.
            socket.connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), proxyPort), PROXY_TIMEOUT_MS)
            // Reaching an onion service takes Tor a while; never wait for it forever.
            socket.soTimeout = CONNECT_TIMEOUT_MS
            val output = socket.getOutputStream()
            val input = DataInputStream(socket.getInputStream())

            // Greeting: version 5, one method offered, "no authentication".
            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            if (input.readUnsignedByte() != 5 || input.readUnsignedByte() != 0) {
                throw IOException("The proxy refused the greeting")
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
    }
}
