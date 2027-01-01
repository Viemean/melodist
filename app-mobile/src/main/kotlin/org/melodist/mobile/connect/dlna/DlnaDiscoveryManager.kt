package org.melodist.mobile.connect.dlna

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

object DlnaDiscoveryManager {
    private const val SSDP_MULTICAST_IP = "239.255.255.250"
    private const val SSDP_PORT = 1900
    private const val SCAN_WINDOW_MS = 3500L
    private const val SECOND_BURST_DELAY_MS = 1000L
    private const val SOCKET_TIMEOUT_MS = 500
    private const val RECV_BUFFER_SIZE = 4096

    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var scanJob: Job? = null

    @Volatile
    private var appContext: Context? = null

    private val _discoveredDevices = MutableStateFlow<List<DlnaDevice>>(emptyList())
    val discoveredDevices: StateFlow<List<DlnaDevice>> = _discoveredDevices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val httpClient =
        OkHttpClient
            .Builder()
            .connectTimeout(3, TimeUnit.SECONDS)
            .readTimeout(3, TimeUnit.SECONDS)
            .build()

    private val locationRegex = Pattern.compile("LOCATION:\\s*(http://[^\\r\\n]+)", Pattern.CASE_INSENSITIVE)
    private val friendlyNameRegex = Pattern.compile("<friendlyName>([^<]+)</friendlyName>", Pattern.CASE_INSENSITIVE)
    private val modelNameRegex = Pattern.compile("<modelName>([^<]+)</modelName>", Pattern.CASE_INSENSITIVE)
    private val manufacturerRegex = Pattern.compile("<manufacturer>([^<]+)</manufacturer>", Pattern.CASE_INSENSITIVE)
    private val udnRegex = Pattern.compile("<UDN>([^<]+)</UDN>", Pattern.CASE_INSENSITIVE)
    private val serviceBlockRegex = Pattern.compile("<service>[\\s\\S]*?</service>", Pattern.CASE_INSENSITIVE)
    private val serviceTypeRegex = Pattern.compile("<serviceType>([^<]+)</serviceType>", Pattern.CASE_INSENSITIVE)
    private val controlUrlRegex = Pattern.compile("<controlURL>([^<]+)</controlURL>", Pattern.CASE_INSENSITIVE)
    private val urlBaseRegex = Pattern.compile("<URLBase>([^<]+)</URLBase>", Pattern.CASE_INSENSITIVE)

    fun init(context: Context) {
        if (appContext == null) {
            appContext = context.applicationContext
        }
    }

    fun startScan() {
        if (_isScanning.value) return
        scanJob?.cancel()
        scanJob =
            scope.launch {
                _isScanning.value = true
                try {
                    discoverRenderers()
                } finally {
                    _isScanning.value = false
                }
            }
    }

    fun stopScan() {
        scanJob?.cancel()
        scanJob = null
        _isScanning.value = false
    }

    private suspend fun discoverRenderers() =
        withContext(Dispatchers.IO) {
            val ssdpDmrMsg =
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: $SSDP_MULTICAST_IP:$SSDP_PORT\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: urn:schemas-upnp-org:device:MediaRenderer:1\r\n\r\n"
            val ssdpAvtMsg =
                "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: $SSDP_MULTICAST_IP:$SSDP_PORT\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: urn:schemas-upnp-org:service:AVTransport:1\r\n\r\n"

            val foundLocations = ConcurrentHashMap.newKeySet<String>()
            val validDevices = mutableListOf<DlnaDevice>()
            val validDevicesLock = Any()
            val parseJobs = ConcurrentHashMap.newKeySet<Job>()
            val lanInterfaces = findLanInterfaces()
            val targetGroup = InetAddress.getByName(SSDP_MULTICAST_IP)
            val broadcastAddr = InetAddress.getByName("255.255.255.255")
            val subnetBroadcasts =
                lanInterfaces
                    .flatMap { it.interfaceAddresses }
                    .mapNotNull { ifaceAddr ->
                        val addr = ifaceAddr.address
                        val bcast = ifaceAddr.broadcast
                        if (addr is Inet4Address && bcast is Inet4Address) bcast else null
                    }.distinct()
            val dmrBytes = ssdpDmrMsg.toByteArray(Charsets.UTF_8)
            val avtBytes = ssdpAvtMsg.toByteArray(Charsets.UTF_8)
            val deadlineMs = System.currentTimeMillis() + SCAN_WINDOW_MS
            val secondBurstAtMs = System.currentTimeMillis() + SECOND_BURST_DELAY_MS
            val multicastLock = acquireMulticastLock()

            try {
                coroutineScope {
                    val onLocationFound: (String) -> Unit = { loc ->
                        if (loc.isNotBlank() && foundLocations.add(loc)) {
                            val job =
                                launch {
                                    val device = parseDeviceDescription(loc) ?: return@launch
                                    synchronized(validDevicesLock) {
                                        if (validDevices.none { it.id == device.id || it.controlUrl == device.controlUrl }) {
                                            validDevices.add(device)
                                            val current = _discoveredDevices.value
                                            if (current.none { it.id == device.id || it.controlUrl == device.controlUrl }) {
                                                _discoveredDevices.value = current + device
                                            }
                                        }
                                    }
                                }
                            parseJobs.add(job)
                        }
                    }

                    val mSearchJob =
                        launch {
                            var socket: MulticastSocket? = null
                            try {
                                socket = MulticastSocket(0)
                                socket.soTimeout = SOCKET_TIMEOUT_MS
                                socket.broadcast = true

                                lanInterfaces.firstOrNull()?.let { primaryIf ->
                                    try {
                                        socket.networkInterface = primaryIf
                                    } catch (e: Exception) {
                                        Log.w("DlnaDiscoveryManager", "Failed to bind multicast interface ${primaryIf.name}", e)
                                    }
                                }

                                sendMSearchBurst(socket, dmrBytes, avtBytes, targetGroup, broadcastAddr, subnetBroadcasts)
                                var secondBurstSent = false

                                val buffer = ByteArray(RECV_BUFFER_SIZE)
                                val recvPacket = DatagramPacket(buffer, buffer.size)

                                while (isActive && System.currentTimeMillis() < deadlineMs) {
                                    if (!secondBurstSent && System.currentTimeMillis() >= secondBurstAtMs) {
                                        secondBurstSent = true
                                        sendMSearchBurst(socket, dmrBytes, avtBytes, targetGroup, broadcastAddr, subnetBroadcasts)
                                    }
                                    try {
                                        socket.receive(recvPacket)
                                        val text = String(recvPacket.data, 0, recvPacket.length, Charsets.UTF_8)
                                        val loc = extractLocationHeader(text)
                                        if (!loc.isNullOrBlank()) {
                                            onLocationFound(loc)
                                        }
                                    } catch (_: SocketTimeoutException) {
                                        // 继续轮询直至达到扫描窗口上限，以便及时触发重发与取消响应
                                    }
                                }
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                Log.w("DlnaDiscoveryManager", "SSDP discovery failed", e)
                            } finally {
                                socket?.close()
                            }
                        }

                    val notifyJob =
                        launch {
                            listenForNotify(
                                targetGroup = targetGroup,
                                lanInterfaces = lanInterfaces,
                                deadlineMs = deadlineMs,
                                onLocationFound = onLocationFound,
                            )
                        }

                    listOf(mSearchJob, notifyJob).joinAll()
                    parseJobs.joinAll()
                    if (isActive) {
                        _discoveredDevices.value = synchronized(validDevicesLock) { validDevices.toList() }
                    }
                }
            } finally {
                releaseMulticastLock(multicastLock)
            }
        }

    private suspend fun listenForNotify(
        targetGroup: InetAddress,
        lanInterfaces: List<NetworkInterface>,
        deadlineMs: Long,
        onLocationFound: (String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var socket: MulticastSocket? = null
        try {
            socket =
                MulticastSocket(null).apply {
                    reuseAddress = true
                    soTimeout = SOCKET_TIMEOUT_MS
                    bind(InetSocketAddress(SSDP_PORT))
                }
            joinMulticastGroup(socket, targetGroup, lanInterfaces)

            val buffer = ByteArray(RECV_BUFFER_SIZE)
            val recvPacket = DatagramPacket(buffer, buffer.size)

            while (isActive && System.currentTimeMillis() < deadlineMs) {
                try {
                    socket.receive(recvPacket)
                    val text = String(recvPacket.data, 0, recvPacket.length, Charsets.UTF_8)
                    val loc = extractLocationFromNotify(text)
                    if (!loc.isNullOrBlank()) {
                        onLocationFound(loc)
                    }
                } catch (_: SocketTimeoutException) {
                    // 等待下一包 NOTIFY 直至扫描窗口结束
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.d("DlnaDiscoveryManager", "SSDP NOTIFY listener unavailable: ${e.message}")
        } finally {
            socket?.close()
        }
    }

    private fun joinMulticastGroup(
        socket: MulticastSocket,
        groupAddress: InetAddress,
        lanInterfaces: List<NetworkInterface>,
    ) {
        val groupSockAddr = InetSocketAddress(groupAddress, SSDP_PORT)
        var joinedAny = false
        for (nif in lanInterfaces) {
            if (!nif.supportsMulticast()) continue
            try {
                socket.joinGroup(groupSockAddr, nif)
                joinedAny = true
            } catch (e: Exception) {
                Log.d("DlnaDiscoveryManager", "Failed to join SSDP group on ${nif.name}: ${e.message}")
            }
        }
        if (!joinedAny) {
            @Suppress("DEPRECATION")
            socket.joinGroup(groupAddress)
        }
    }

    private fun sendMSearchBurst(
        socket: MulticastSocket,
        dmrBytes: ByteArray,
        avtBytes: ByteArray,
        targetGroup: InetAddress,
        broadcastAddr: InetAddress,
        subnetBroadcasts: List<InetAddress>,
    ) {
        sendPacketSafely(socket, dmrBytes, targetGroup)
        sendPacketSafely(socket, dmrBytes, broadcastAddr)
        sendPacketSafely(socket, avtBytes, targetGroup)
        sendPacketSafely(socket, avtBytes, broadcastAddr)
        for (subnetBcast in subnetBroadcasts) {
            sendPacketSafely(socket, dmrBytes, subnetBcast)
            sendPacketSafely(socket, avtBytes, subnetBcast)
        }
    }

    private fun extractLocationHeader(payload: String): String? {
        val matcher = locationRegex.matcher(payload)
        return if (matcher.find()) matcher.group(1)?.trim()?.takeIf { it.isNotBlank() } else null
    }

    internal fun extractLocationFromNotify(payload: String): String? {
        val firstLine =
            payload
                .lineSequence()
                .firstOrNull()
                ?.trim()
                .orEmpty()
        if (!firstLine.startsWith("NOTIFY", ignoreCase = true)) return null
        val isAlive =
            payload
                .lineSequence()
                .drop(1)
                .any { line ->
                    val idx = line.indexOf(':')
                    idx > 0 &&
                        line.substring(0, idx).trim().equals("NTS", ignoreCase = true) &&
                        line.substring(idx + 1).trim().equals("ssdp:alive", ignoreCase = true)
                }
        if (!isAlive) return null
        return extractLocationHeader(payload)
    }

    private fun acquireMulticastLock(): WifiManager.MulticastLock? {
        val ctx = appContext ?: return null
        return try {
            val wifiManager = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return null
            wifiManager.createMulticastLock("MelodistDlnaDiscoveryLock").apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Exception) {
            Log.w("DlnaDiscoveryManager", "Failed to acquire MulticastLock", e)
            null
        }
    }

    private fun releaseMulticastLock(lock: WifiManager.MulticastLock?) {
        if (lock == null) return
        try {
            if (lock.isHeld) {
                lock.release()
            }
        } catch (e: Exception) {
            Log.w("DlnaDiscoveryManager", "Failed to release MulticastLock", e)
        }
    }

    private fun parseDeviceDescription(location: String): DlnaDevice? {
        val request =
            Request
                .Builder()
                .url(location)
                .header("User-Agent", "DLNADOC/1.50")
                .build()

        return try {
            val xml =
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) return null
                    response.body?.string().orEmpty()
                }

            parseDeviceDescriptionXml(location, xml)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("DlnaDiscoveryManager", "Failed to fetch device description from $location", e)
            null
        }
    }

    internal fun parseDeviceDescriptionXml(
        location: String,
        xml: String,
    ): DlnaDevice? {
        if (xml.isBlank()) return null

        val serviceMatcher = serviceBlockRegex.matcher(xml)
        var controlUrl: String? = null
        var renderingControlUrl: String? = null
        while (serviceMatcher.find()) {
            val serviceBlock = serviceMatcher.group()
            val serviceType = extractFirstMatch(serviceTypeRegex, serviceBlock).orEmpty()
            if (controlUrl == null && serviceType.contains("AVTransport:1", ignoreCase = true)) {
                val rawCu = extractFirstMatch(controlUrlRegex, serviceBlock)?.trim().orEmpty()
                if (rawCu.isNotBlank()) {
                    controlUrl = resolveControlUrl(location, rawCu, xml)
                }
            } else if (renderingControlUrl == null && serviceType.contains("RenderingControl:1", ignoreCase = true)) {
                val rawCu = extractFirstMatch(controlUrlRegex, serviceBlock)?.trim().orEmpty()
                if (rawCu.isNotBlank()) {
                    renderingControlUrl = resolveControlUrl(location, rawCu, xml)
                }
            }
        }

        val validControlUrl = controlUrl?.takeIf { it.isNotBlank() } ?: return null
        val friendlyName = extractFirstMatch(friendlyNameRegex, xml) ?: "DLNA 电视"
        val modelName = extractFirstMatch(modelNameRegex, xml).orEmpty()
        val manufacturer = extractFirstMatch(manufacturerRegex, xml).orEmpty()
        val udn = extractFirstMatch(udnRegex, xml) ?: location

        return DlnaDevice(
            id = udn,
            name = friendlyName,
            location = location,
            controlUrl = validControlUrl,
            renderingControlUrl = renderingControlUrl,
            modelName = modelName,
            manufacturer = manufacturer,
        )
    }

    internal fun resolveControlUrl(
        location: String,
        rawCu: String,
        xml: String,
    ): String {
        if (rawCu.startsWith("http://", ignoreCase = true) || rawCu.startsWith("https://", ignoreCase = true)) {
            return rawCu
        }
        val urlBase = extractFirstMatch(urlBaseRegex, xml)?.takeIf { it.isNotBlank() }
        val baseLoc = urlBase ?: location
        val resolved = baseLoc.toHttpUrlOrNull()?.resolve(rawCu)
        if (resolved != null) {
            return resolved.toString()
        }
        val uri = URI(baseLoc)
        val portPart = if (uri.port > 0) ":${uri.port}" else ""
        val hostPart = "${uri.scheme}://${uri.host}$portPart"
        return if (rawCu.startsWith("/")) {
            "$hostPart$rawCu"
        } else {
            val basePath = uri.path?.takeIf { it.isNotBlank() }?.let { if (it.endsWith("/")) it else "$it/" } ?: "/"
            "$hostPart$basePath$rawCu"
        }
    }

    private fun sendPacketSafely(
        socket: MulticastSocket,
        bytes: ByteArray,
        address: InetAddress,
    ) {
        try {
            socket.send(DatagramPacket(bytes, bytes.size, address, SSDP_PORT))
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.d("DlnaDiscoveryManager", "SSDP send to ${address.hostAddress} failed: ${e.message}")
        }
    }

    private fun findLanInterfaces(): List<NetworkInterface> {
        val result = mutableListOf<NetworkInterface>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual || nif.isPointToPoint) continue
                val name = nif.name.lowercase()
                if (name.startsWith("tun") ||
                    name.startsWith("tap") ||
                    name.startsWith("ppp") ||
                    name.startsWith("wg") ||
                    name.startsWith("utun") ||
                    name.startsWith("rmnet") ||
                    name.startsWith("ccmni") ||
                    name.contains("dummy")
                ) {
                    continue
                }
                val hasPrivateIpv4 =
                    nif.interfaceAddresses.any { ia ->
                        val addr = ia.address
                        addr is Inet4Address && !addr.isLoopbackAddress && addr.isSiteLocalAddress
                    }
                if (hasPrivateIpv4) {
                    result.add(nif)
                }
            }
        } catch (e: Exception) {
            Log.w("DlnaDiscoveryManager", "Failed to enumerate LAN interfaces", e)
        }
        return result.sortedByDescending { it.name.startsWith("wlan", ignoreCase = true) || it.name.startsWith("eth", ignoreCase = true) }
    }

    private fun extractFirstMatch(
        pattern: Pattern,
        text: String,
    ): String? {
        val matcher = pattern.matcher(text)
        return if (matcher.find()) matcher.group(1)?.trim() else null
    }
}
