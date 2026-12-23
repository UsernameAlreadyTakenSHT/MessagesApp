package io.github.usernamealreadytakensht.messagesapp.p2p.lan

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.Endpoint
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import io.github.usernamealreadytakensht.messagesapp.p2p.TcpRoute
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.resume

/**
 * Finds other devices running the app on the same Wi-Fi network, with DNS-SD (mDNS).
 *
 * It advertises this device as a `_msgapp._tcp` service carrying its id and name, browses for
 * the same service, and reports what it sees to the [node].
 */
class LanDiscovery(
    context: Context,
    private val node: P2pNode,
    scope: CoroutineScope,
) {
    private val nsd = context.getSystemService(NsdManager::class.java)
    private var registration: NsdManager.RegistrationListener? = null
    private var registeredPort = 0
    private var browsing: NsdManager.DiscoveryListener? = null

    @Volatile
    private var registeredName: String? = null
    private val idsByServiceName = ConcurrentHashMap<String, String>()

    /** Before Android 14 the system resolves one service at a time, so they queue here. */
    private val toResolve = Channel<NsdServiceInfo>(Channel.UNLIMITED)

    init {
        scope.launch {
            for (service in toResolve) {
                val resolved = withTimeoutOrNull(RESOLVE_TIMEOUT_MS) { resolve(service) } ?: continue
                report(resolved)
            }
        }
    }

    /** Advertises this device on [port]. Does nothing if it is already advertised. */
    @Synchronized
    fun register(port: Int) {
        if (registration != null) return
        registeredPort = port
        val info = NsdServiceInfo().apply {
            serviceName = "MessagesApp-${node.id.take(8)}"
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute(ATTR_ID, node.id)
            setAttribute(ATTR_NAME, node.name.take(MAX_ADVERTISED_NAME))
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                // The system may have renamed the service to keep it unique.
                registeredName = info.serviceName
            }

            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "Registration failed: $errorCode")
                synchronized(this@LanDiscovery) { registration = null }
            }

            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) = Unit
        }
        try {
            nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            registration = listener
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot register the service", e)
        }
    }

    /** Advertises again, after the name changed. */
    @Synchronized
    fun refreshRegistration() {
        val listener = registration ?: return
        registration = null
        try {
            nsd.unregisterService(listener)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot unregister the service", e)
        }
        register(registeredPort)
    }

    /** Starts looking for peers. Does nothing if already looking. */
    @Synchronized
    fun startDiscovery() {
        if (browsing != null) return
        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(service: NsdServiceInfo) {
                if (service.serviceName != registeredName) toResolve.trySend(service)
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                idsByServiceName.remove(service.serviceName)?.let { node.onPeerLost(it, Transport.LAN) }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Discovery failed: $errorCode")
                synchronized(this@LanDiscovery) { if (browsing === this) browsing = null }
            }

            override fun onDiscoveryStarted(serviceType: String) = Unit
            override fun onDiscoveryStopped(serviceType: String) = Unit
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
        }
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            browsing = listener
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot start discovery", e)
        }
    }

    /** Stops looking for peers; this device stays advertised and its links stay open. */
    @Synchronized
    fun stopDiscovery() {
        val listener = browsing ?: return
        browsing = null
        try {
            nsd.stopServiceDiscovery(listener)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot stop discovery", e)
        }
    }

    @Suppress("DEPRECATION") // resolveService: its replacement needs Android 14.
    private suspend fun resolve(service: NsdServiceInfo): NsdServiceInfo? =
        suspendCancellableCoroutine { continuation ->
            val listener = object : NsdManager.ResolveListener {
                override fun onServiceResolved(resolved: NsdServiceInfo) {
                    if (continuation.isActive) continuation.resume(resolved)
                }

                override fun onResolveFailed(service: NsdServiceInfo, errorCode: Int) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
            try {
                nsd.resolveService(service, listener)
            } catch (e: RuntimeException) {
                Log.w(TAG, "Cannot resolve ${service.serviceName}", e)
                continuation.resume(null)
            }
        }

    private fun report(service: NsdServiceInfo) {
        val id = service.attributes[ATTR_ID]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() } ?: return
        val name = service.attributes[ATTR_NAME]?.toString(Charsets.UTF_8)?.takeIf { it.isNotBlank() }
            ?: id.take(8)
        val host = address(service)?.hostAddress ?: return
        idsByServiceName[service.serviceName] = id
        node.onPeerDiscovered(id, name, TcpRoute(Endpoint(host, service.port)))
    }

    /** The address to dial, IPv4 first: it needs no interface scope. */
    @Suppress("DEPRECATION") // NsdServiceInfo.host: its replacement needs Android 14.
    private fun address(service: NsdServiceInfo): InetAddress? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val addresses = service.hostAddresses
            return addresses.firstOrNull { it is Inet4Address } ?: addresses.firstOrNull()
        }
        return service.host
    }

    private companion object {
        const val TAG = "LanDiscovery"
        const val SERVICE_TYPE = "_msgapp._tcp"
        const val ATTR_ID = "id"
        const val ATTR_NAME = "name"

        /** A DNS-SD attribute holds 255 bytes at most, key included. */
        const val MAX_ADVERTISED_NAME = 40
        const val RESOLVE_TIMEOUT_MS = 10_000L
    }
}
