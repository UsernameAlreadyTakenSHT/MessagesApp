package io.github.usernamealreadytakensht.messagesapp.p2p

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

/** A raw two-way byte stream to another device, whatever carries it. */
interface Duplex {
    val input: InputStream
    val output: OutputStream
    val isClosed: Boolean

    /** Closes the stream, which also unblocks a pending read. Never throws. */
    fun close()
}

/** A way to reach a peer, offered by a transport. */
interface Route {
    val transport: Transport

    /** Opens a stream to the peer. */
    @Throws(IOException::class)
    suspend fun dial(): Duplex

    /** The same way for one stream alone, which shares nothing on its way with any other; null if there is none. */
    fun apart(): Route? = null
}

/** Where a peer listens for TCP connections. */
data class Endpoint(val host: String, val port: Int)

data class TcpRoute(
    val endpoint: Endpoint,
    override val transport: Transport = Transport.LAN,
) : Route {
    override suspend fun dial(): Duplex = withContext(Dispatchers.IO) {
        SocketDuplex(openSocket(endpoint.host, endpoint.port))
    }
}

class SocketDuplex(private val socket: Socket) : Duplex {
    init {
        socket.tcpNoDelay = true
    }

    override val input: InputStream get() = socket.getInputStream()
    override val output: OutputStream get() = socket.getOutputStream()
    override val isClosed: Boolean get() = socket.isClosed

    override fun close() = socket.closeQuietly()
}

private const val CONNECT_TIMEOUT_MS = 5_000

/** Connects a TCP socket, blocking. */
@Throws(IOException::class)
internal fun openSocket(host: String, port: Int): Socket {
    val socket = Socket()
    try {
        socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
        return socket
    } catch (e: Exception) {
        socket.closeQuietly()
        // A bad port or a refused permission is, to the caller, one more way of not connecting.
        throw e as? IOException ?: IOException(e)
    }
}

internal fun Socket.closeQuietly() {
    try {
        close()
    } catch (_: IOException) {
    }
}
