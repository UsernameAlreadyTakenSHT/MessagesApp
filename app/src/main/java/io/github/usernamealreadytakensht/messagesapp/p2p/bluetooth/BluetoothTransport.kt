package io.github.usernamealreadytakensht.messagesapp.p2p.bluetooth

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import android.util.Log
import io.github.usernamealreadytakensht.messagesapp.p2p.Duplex
import io.github.usernamealreadytakensht.messagesapp.p2p.Keys
import io.github.usernamealreadytakensht.messagesapp.p2p.P2pNode
import io.github.usernamealreadytakensht.messagesapp.p2p.Route
import io.github.usernamealreadytakensht.messagesapp.p2p.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Links nearby devices over Bluetooth, with no network and no pairing.
 *
 * Discovery uses Bluetooth Low Energy advertising: each device broadcasts the app's service
 * UUID, and in the scan response its id, the start of its name and the channel it listens on.
 * The link itself is an L2CAP connection-oriented channel, a plain byte stream between the two
 * devices, over which the usual handshake runs.
 *
 * Needs Android 12 for its permission model; older devices only get the other transports.
 */
@SuppressLint("MissingPermission") // Nothing here runs before usableAdapter() checked them.
class BluetoothTransport(
    private val context: Context,
    private val node: P2pNode,
    private val scope: CoroutineScope,
) {
    enum class Status { UNSUPPORTED, NO_PERMISSION, OFF, ON }

    private val _status = MutableStateFlow(Status.OFF)
    val status: StateFlow<Status> = _status.asStateFlow()

    private var server: BluetoothServerSocket? = null
    private var advertising: AdvertiseCallback? = null
    private var scanning: ScanCallback? = null

    /** When each peer was last heard advertising: BLE reports arrivals, not departures. */
    private val lastSeen = ConcurrentHashMap<String, Long>()

    init {
        scope.launch {
            while (true) {
                delay(SWEEP_INTERVAL_MS)
                if (isScanning()) forgetSilentPeers()
            }
        }
    }

    /** Listens, advertises this device and scans for others, as far as the device allows. */
    @Synchronized
    fun start() {
        val adapter = usableAdapter() ?: return
        listen(adapter)
        advertise(adapter)
        scan(adapter)
        _status.value = Status.ON
    }

    /** Stops scanning; this device stays advertised and its links stay open. */
    @Synchronized
    fun stopScan() {
        val callback = scanning ?: return
        scanning = null
        try {
            adapter()?.bluetoothLeScanner?.stopScan(callback)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot stop the scan", e)
        }
    }

    /** Advertises again, after the name or the listening channel changed. */
    @Synchronized
    fun refreshAdvertising() {
        if (_status.value == Status.ON) usableAdapter()?.let(::advertise)
    }

    @Synchronized
    private fun isScanning() = scanning != null

    private fun adapter(): BluetoothAdapter? = context.getSystemService(BluetoothManager::class.java)?.adapter

    /** The adapter if Bluetooth can be used right now; otherwise sets [status] and returns null. */
    private fun usableAdapter(): BluetoothAdapter? {
        val adapter = adapter()
        val status = when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S || adapter == null ||
                !context.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) -> Status.UNSUPPORTED

            PERMISSIONS.any { context.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED } ->
                Status.NO_PERMISSION

            !adapter.isEnabled -> Status.OFF
            else -> return adapter
        }
        // Turning Bluetooth off silently ends listening, advertising and scanning.
        try {
            server?.close()
        } catch (_: IOException) {
        }
        server = null
        advertising = null
        scanning = null
        _status.value = status
        return null
    }

    private fun listen(adapter: BluetoothAdapter) {
        if (server != null) return
        val socket = try {
            adapter.listenUsingInsecureL2capChannel()
        } catch (e: IOException) {
            Log.w(TAG, "Cannot listen", e)
            return
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot listen", e)
            return
        }
        server = socket
        scope.launch(Dispatchers.IO) {
            while (true) {
                val client = try {
                    socket.accept()
                } catch (_: IOException) {
                    synchronized(this@BluetoothTransport) { if (server === socket) server = null }
                    return@launch
                }
                scope.launch { node.accept(BluetoothDuplex(client), Transport.BLUETOOTH) }
                // Some phones stop advertising once another device connects.
                refreshAdvertising()
            }
        }
    }

    private fun advertise(adapter: BluetoothAdapter) {
        val advertiser = adapter.bluetoothLeAdvertiser ?: return
        val psm = server?.psm ?: return
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()
        // 31 bytes each: the service UUID fills the advertisement, the rest goes in the response.
        val advertisement = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val response = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .addManufacturerData(COMPANY_ID, Beacon(node.id, node.name, psm).encode())
            .build()
        val callback = object : AdvertiseCallback() {
            override fun onStartFailure(errorCode: Int) {
                Log.w(TAG, "Advertising failed: $errorCode")
            }
        }
        try {
            advertising?.let(advertiser::stopAdvertising)
            advertiser.startAdvertising(settings, advertisement, response, callback)
            advertising = callback
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot advertise", e)
        }
    }

    private fun scan(adapter: BluetoothAdapter) {
        if (scanning != null) return
        val scanner = adapter.bluetoothLeScanner ?: return
        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) = found(result)
            override fun onBatchScanResults(results: List<ScanResult>) = results.forEach(::found)
            override fun onScanFailed(errorCode: Int) {
                Log.w(TAG, "Scan failed: $errorCode")
                synchronized(this@BluetoothTransport) { if (scanning === this) scanning = null }
            }
        }
        val filter = ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE_UUID)).build()
        val settings = ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build()
        try {
            // Peers seen before the scan stopped get a fresh chance to show up again.
            val now = SystemClock.elapsedRealtime()
            lastSeen.replaceAll { _, _ -> now }
            scanner.startScan(listOf(filter), settings, callback)
            scanning = callback
        } catch (e: RuntimeException) {
            Log.w(TAG, "Cannot scan", e)
        }
    }

    private fun found(result: ScanResult) {
        val data = result.scanRecord?.getManufacturerSpecificData(COMPANY_ID) ?: return
        val beacon = Beacon.decode(data) ?: return
        if (beacon.id == node.id) return
        lastSeen[beacon.id] = SystemClock.elapsedRealtime()
        node.onPeerDiscovered(beacon.id, beacon.name, L2capRoute(result.device, beacon.psm), nameIsHint = true)
    }

    private fun forgetSilentPeers() {
        val deadline = SystemClock.elapsedRealtime() - PEER_TIMEOUT_MS
        for ((id, seenAt) in lastSeen) {
            if (seenAt < deadline && lastSeen.remove(id, seenAt)) node.onPeerLost(id, Transport.BLUETOOTH)
        }
    }

    private data class L2capRoute(val device: BluetoothDevice, val psm: Int) : Route {
        override val transport: Transport get() = Transport.BLUETOOTH

        override suspend fun dial(): Duplex = withContext(Dispatchers.IO) {
            var socket: BluetoothSocket? = null
            try {
                socket = device.createInsecureL2capChannel(psm)
                socket.connect()
                BluetoothDuplex(socket)
            } catch (e: Exception) {
                try {
                    socket?.close()
                } catch (_: IOException) {
                }
                throw e as? IOException ?: IOException(e)
            }
        }
    }

    private class BluetoothDuplex(private val socket: BluetoothSocket) : Duplex {
        private val closed = AtomicBoolean(false)
        override val input: InputStream get() = socket.inputStream
        override val output: OutputStream get() = socket.outputStream
        override val isClosed: Boolean get() = closed.get()

        override fun close() {
            closed.set(true)
            try {
                socket.close()
            } catch (_: IOException) {
            }
        }
    }

    /**
     * What a device broadcasts about itself, in 27 bytes at most: a format version, the L2CAP
     * channel (PSM) it listens on, its 16-byte id and as much of its name as fits.
     */
    internal data class Beacon(val id: String, val name: String, val psm: Int) {
        fun encode(): ByteArray {
            val idBytes = ByteArray(ID_BYTES) { id.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
            var shortName = name
            while (shortName.toByteArray(Charsets.UTF_8).size > MAX_NAME_BYTES) shortName = shortName.dropLast(1)
            val nameBytes = shortName.toByteArray(Charsets.UTF_8)
            return ByteBuffer.allocate(HEADER_BYTES + nameBytes.size)
                .put(VERSION).putShort(psm.toShort()).put(idBytes).put(nameBytes).array()
        }

        companion object {
            private const val VERSION: Byte = 1
            private const val ID_BYTES = Keys.ID_LENGTH / 2
            private const val HEADER_BYTES = 1 + 2 + ID_BYTES
            private const val MAX_NAME_BYTES = 8

            fun decode(data: ByteArray): Beacon? {
                if (data.size < HEADER_BYTES || data[0] != VERSION) return null
                val buffer = ByteBuffer.wrap(data, 1, data.size - 1)
                val psm = buffer.short.toInt() and 0xFFFF
                val id = ByteArray(ID_BYTES).also { buffer.get(it) }.joinToString("") { "%02x".format(it) }
                val name = String(data, HEADER_BYTES, data.size - HEADER_BYTES, Charsets.UTF_8).trim()
                return Beacon(id, name.ifEmpty { id.take(8) }, psm)
            }
        }
    }

    companion object {
        private const val TAG = "BluetoothTransport"
        private val SERVICE_UUID: UUID = UUID.fromString("7c1f3a52-9b0e-4d6a-8f21-5e3c0a9d4b17")

        /** 0xFFFF is the Bluetooth company id set aside for tests and unregistered use. */
        private const val COMPANY_ID = 0xFFFF
        private const val SWEEP_INTERVAL_MS = 5_000L
        private const val PEER_TIMEOUT_MS = 20_000L

        /** The runtime permissions this transport needs, on the Android versions it supports. */
        val PERMISSIONS: List<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE,
                Manifest.permission.BLUETOOTH_CONNECT,
            )
        } else {
            emptyList()
        }
    }
}
