package org.melodist.core.connect.dlna

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.melodist.core.connect.util.NetworkUtils
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.Collections

/**
 * UPnP SSDP 发现服务端：响应 `M-SEARCH` 查询并定时广播 `ssdp:alive` / `ssdp:byebye`。
 */
class DlnaSsdpServer(
    private val udn: String,
    private val httpPortProvider: () -> Int,
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var listenJob: Job? = null
    private var announceJob: Job? = null
    private var multicastSocket: MulticastSocket? = null

    @Volatile
    private var running = false

    private val advertisedTargets: List<Pair<String, String>> by lazy {
        val usnBase = "uuid:$udn"
        listOf(
            "upnp:rootdevice" to "$usnBase::upnp:rootdevice",
            usnBase to usnBase,
            DlnaXmlTemplates.DEVICE_MEDIA_RENDERER to "$usnBase::${DlnaXmlTemplates.DEVICE_MEDIA_RENDERER}",
            DlnaXmlTemplates.SERVICE_AV_TRANSPORT to "$usnBase::${DlnaXmlTemplates.SERVICE_AV_TRANSPORT}",
            DlnaXmlTemplates.SERVICE_RENDERING_CONTROL to "$usnBase::${DlnaXmlTemplates.SERVICE_RENDERING_CONTROL}",
            DlnaXmlTemplates.SERVICE_CONNECTION_MANAGER to "$usnBase::${DlnaXmlTemplates.SERVICE_CONNECTION_MANAGER}",
        )
    }

    fun start() {
        if (running) return
        running = true

        listenJob =
            scope.launch {
                runListenLoop()
            }
        announceJob =
            scope.launch {
                delay(300L)
                sendNotifyAll("ssdp:alive")
                delay(1_200L)
                sendNotifyAll("ssdp:alive")
                while (isActive && running) {
                    delay(ALIVE_INTERVAL_MS)
                    if (running) {
                        sendNotifyAll("ssdp:alive")
                    }
                }
            }
    }

    fun stop() {
        if (!running) return
        running = false
        scope.launch {
            try {
                sendNotifyAll("ssdp:byebye")
            } catch (e: Exception) {
                Log.d(TAG, "Failed to send ssdp:byebye", e)
            }
        }
        announceJob?.cancel()
        announceJob = null
        listenJob?.cancel()
        listenJob = null
        try {
            multicastSocket?.close()
        } catch (e: Exception) {
            Log.d(TAG, "Failed to close SSDP multicast socket", e)
        }
        multicastSocket = null
    }

    private suspend fun runListenLoop() {
        try {
            val socket = MulticastSocket(SSDP_PORT)
            socket.reuseAddress = true
            socket.soTimeout = 0
            val groupAddress = InetAddress.getByName(SSDP_MULTICAST_IP)
            joinActiveInterfaces(socket, groupAddress)
            multicastSocket = socket

            val buffer = ByteArray(RECV_BUFFER_SIZE)
            while (running) {
                val packet = DatagramPacket(buffer, buffer.size)
                socket.receive(packet)
                val payload = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val sourceAddress = packet.address
                val sourcePort = packet.port
                if (isMSearchPacket(payload)) {
                    scope.launch {
                        handleMSearch(payload, sourceAddress, sourcePort)
                    }
                }
            }
        } catch (e: Exception) {
            if (running) {
                Log.w(TAG, "SSDP listen loop stopped unexpectedly", e)
            }
        }
    }

    private fun joinActiveInterfaces(
        socket: MulticastSocket,
        groupAddress: InetAddress,
    ) {
        val groupSockAddr = InetSocketAddress(groupAddress, SSDP_PORT)
        var joinedAny = false
        try {
            val interfaces = Collections.list(NetworkInterface.getNetworkInterfaces())
            for (ni in interfaces) {
                if (!ni.isUp || ni.isLoopback || !ni.supportsMulticast()) continue
                val name = ni.name.lowercase()
                if (NetworkUtils.VIRTUAL_INTERFACE_PATTERNS.any { name.contains(it) }) continue
                val hasIpv4 = Collections.list(ni.inetAddresses).any { it is Inet4Address && !it.isLoopbackAddress }
                if (!hasIpv4) continue
                try {
                    socket.joinGroup(groupSockAddr, ni)
                    joinedAny = true
                } catch (e: Exception) {
                    Log.d(TAG, "Failed to join SSDP group on ${ni.name}", e)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to enumerate interfaces for SSDP multicast", e)
        }
        if (!joinedAny) {
            @Suppress("DEPRECATION")
            try {
                socket.joinGroup(groupAddress)
            } catch (e: Exception) {
                Log.w(TAG, "Fallback SSDP joinGroup failed", e)
            }
        }
    }

    private suspend fun handleMSearch(
        payload: String,
        sourceAddress: InetAddress,
        sourcePort: Int,
    ) {
        val headers = parseHeaders(payload)
        val man = headers["man"].orEmpty()
        if (!man.contains("ssdp:discover", ignoreCase = true)) return

        val st = headers["st"]?.trim().orEmpty()
        if (st.isEmpty()) return

        val mxSec = (headers["mx"]?.toIntOrNull() ?: 1).coerceIn(1, 5)
        val delayMs = (0..(mxSec * 300)).random().toLong()
        if (delayMs > 0L) delay(delayMs)
        if (!running) return

        val matchingTargets =
            if (st.equals("ssdp:all", ignoreCase = true)) {
                advertisedTargets
            } else {
                advertisedTargets.filter { (targetSt, _) -> targetSt.equals(st, ignoreCase = true) }
            }
        if (matchingTargets.isEmpty()) return

        val localIp = resolveReplyLocalIp(sourceAddress) ?: NetworkUtils.getLocalIpv4Address() ?: return
        val location = "http://$localIp:${httpPortProvider()}/dlna/description.xml"

        DatagramSocket().use { replySocket ->
            for ((targetSt, usn) in matchingTargets) {
                val response = buildMSearchResponse(location = location, st = targetSt, usn = usn)
                val bytes = response.toByteArray(Charsets.UTF_8)
                val packet = DatagramPacket(bytes, bytes.size, sourceAddress, sourcePort)
                try {
                    replySocket.send(packet)
                } catch (e: Exception) {
                    Log.d(TAG, "Failed to send M-SEARCH reply to $sourceAddress", e)
                }
            }
        }
    }

    private fun sendNotifyAll(nts: String) {
        val localIps = NetworkUtils.getAvailableIpv4Addresses()
        if (localIps.isEmpty()) return
        val groupAddr = InetAddress.getByName(SSDP_MULTICAST_IP)
        val port = httpPortProvider()

        for (ip in localIps) {
            val location = "http://$ip:$port/dlna/description.xml"
            try {
                val localAddr = InetAddress.getByName(ip)
                val ni = NetworkInterface.getByInetAddress(localAddr)
                MulticastSocket().use { socket ->
                    socket.timeToLive = 4
                    if (ni != null) {
                        try {
                            socket.networkInterface = ni
                        } catch (e: Exception) {
                            Log.d(TAG, "Failed to set multicast interface $ip", e)
                        }
                    }
                    for ((nt, usn) in advertisedTargets) {
                        val msg = buildNotifyMessage(location = location, nt = nt, usn = usn, nts = nts)
                        val bytes = msg.toByteArray(Charsets.UTF_8)
                        socket.send(DatagramPacket(bytes, bytes.size, groupAddr, SSDP_PORT))
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "Failed to send SSDP $nts on $ip", e)
            }
        }
    }

    private fun resolveReplyLocalIp(peerAddress: InetAddress): String? {
        val peerBytes = peerAddress.address
        if (peerBytes.size != 4) return null
        val candidates = NetworkUtils.getAvailableIpv4Addresses()
        // 优先匹配同 /24 网段的网卡地址
        val sameSubnet =
            candidates.firstOrNull { ip ->
                val parts = ip.split('.')
                parts.size == 4 &&
                    parts[0].toIntOrNull() == (peerBytes[0].toInt() and 0xFF) &&
                    parts[1].toIntOrNull() == (peerBytes[1].toInt() and 0xFF) &&
                    parts[2].toIntOrNull() == (peerBytes[2].toInt() and 0xFF)
            }
        return sameSubnet ?: candidates.firstOrNull()
    }

    companion object {
        private const val TAG = "DlnaSsdpServer"
        private const val SSDP_MULTICAST_IP = "239.255.255.250"
        private const val SSDP_PORT = 1900
        private const val RECV_BUFFER_SIZE = 4096
        private const val ALIVE_INTERVAL_MS = 600_000L
        private const val SERVER_HEADER = "Linux/5.15 UPnP/1.0 MelodistTV/1.0 DLNADOC/1.50"

        internal fun isMSearchPacket(payload: String): Boolean {
            val firstLine =
                payload
                    .lineSequence()
                    .firstOrNull()
                    ?.trim()
                    .orEmpty()
            return firstLine.startsWith("M-SEARCH", ignoreCase = true)
        }

        internal fun parseHeaders(payload: String): Map<String, String> {
            val map = LinkedHashMap<String, String>()
            for (line in payload.lineSequence().drop(1)) {
                val idx = line.indexOf(':')
                if (idx <= 0) continue
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                map[key] = value
            }
            return map
        }

        internal fun buildMSearchResponse(
            location: String,
            st: String,
            usn: String,
        ): String =
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("CACHE-CONTROL: max-age=1800\r\n")
                append("EXT:\r\n")
                append("LOCATION: ").append(location).append("\r\n")
                append("SERVER: ").append(SERVER_HEADER).append("\r\n")
                append("ST: ").append(st).append("\r\n")
                append("USN: ").append(usn).append("\r\n")
                append("\r\n")
            }

        internal fun buildNotifyMessage(
            location: String,
            nt: String,
            usn: String,
            nts: String,
        ): String =
            buildString {
                append("NOTIFY * HTTP/1.1\r\n")
                append("HOST: 239.255.255.250:1900\r\n")
                append("CACHE-CONTROL: max-age=1800\r\n")
                append("LOCATION: ").append(location).append("\r\n")
                append("NT: ").append(nt).append("\r\n")
                append("NTS: ").append(nts).append("\r\n")
                append("SERVER: ").append(SERVER_HEADER).append("\r\n")
                append("USN: ").append(usn).append("\r\n")
                append("\r\n")
            }
    }
}
