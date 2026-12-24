package org.melodist.connect.dlna

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.StringReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory

/**
 * UPnP/DLNA DMR HTTP 服务端，处理设备描述、SCPD、SOAP 控制分发与 GENA 订阅。
 */
class DlnaDmrHttpServer(
    private val udn: String,
    private val friendlyNameProvider: () -> String,
    private val handler: DlnaDmrHandler,
    private val genaRegistry: DlnaGenaRegistry,
    private val preferredPort: Int = 49152,
    private val sinkProtocolInfoProvider: () -> String = { DlnaXmlTemplates.SINK_PROTOCOL_INFO },
    private val iconBytesProvider: () -> ByteArray? = { null },
) {
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var serverSocket: ServerSocket? = null
    private var acceptJob: Job? = null
    private val clientSockets = ConcurrentHashMap.newKeySet<Socket>()

    var actualPort: Int = preferredPort
        private set

    fun isRunning(): Boolean = serverSocket != null && serverSocket?.isClosed == false

    fun start() {
        if (isRunning()) return
        val ss =
            try {
                ServerSocket(preferredPort).also { actualPort = it.localPort }
            } catch (_: IOException) {
                ServerSocket(0).also { actualPort = it.localPort }
            }
        serverSocket = ss
        Log.i(TAG, "DLNA DMR HTTP server listening on port $actualPort")

        acceptJob =
            scope.launch {
                while (isActive && !ss.isClosed) {
                    try {
                        val socket = ss.accept()
                        clientSockets.add(socket)
                        launch { handleClient(socket) }
                    } catch (e: IOException) {
                        if (!ss.isClosed) {
                            Log.w(TAG, "Accept error", e)
                        }
                        break
                    }
                }
            }
    }

    fun stop() {
        acceptJob?.cancel()
        acceptJob = null
        closeSocketQuietly(serverSocket)
        serverSocket = null
        clientSockets.forEach { closeSocketQuietly(it) }
        clientSockets.clear()
        genaRegistry.clear()
    }

    private fun closeSocketQuietly(closeable: java.io.Closeable?) {
        if (closeable == null) return
        try {
            closeable.close()
        } catch (e: IOException) {
            Log.d(TAG, "Error closing DLNA socket", e)
        }
    }

    private suspend fun handleClient(socket: Socket) {
        try {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val output = socket.getOutputStream()

            val requestLine =
                try {
                    readLine(input) ?: return
                } catch (_: HttpLineTooLongException) {
                    writeTextResponse(output, 400, "Bad Request", "text/plain", "Request line too long")
                    return
                }
            val parts = requestLine.split(" ")
            if (parts.size < 2) return
            val method = parts[0].uppercase()
            val path = parts[1].substringBefore('?')

            val headers = HashMap<String, String>()
            var headerCount = 0
            while (true) {
                val line =
                    try {
                        readLine(input) ?: break
                    } catch (_: HttpLineTooLongException) {
                        writeTextResponse(output, 431, "Request Header Fields Too Large", "text/plain", "Header too large")
                        return
                    }
                if (line.isEmpty()) break
                headerCount++
                if (headerCount > MAX_HEADER_COUNT) {
                    writeTextResponse(output, 431, "Request Header Fields Too Large", "text/plain", "Too many headers")
                    return
                }
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }

            val rawContentLength = headers["content-length"]?.toLongOrNull() ?: 0L
            if (rawContentLength < 0L) {
                writeTextResponse(output, 400, "Bad Request", "text/plain", "Invalid Content-Length")
                return
            }
            if (rawContentLength > MAX_BODY_BYTES.toLong()) {
                writeTextResponse(output, 413, "Payload Too Large", "text/plain", "Payload Too Large")
                return
            }
            val contentLength = rawContentLength.toInt()
            val bodyBytes =
                if (contentLength > 0) {
                    val buf = ByteArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val r = input.read(buf, read, contentLength - read)
                        if (r <= 0) break
                        read += r
                    }
                    buf.copyOf(read)
                } else {
                    ByteArray(0)
                }
            val bodyText = bodyBytes.toString(Charsets.UTF_8)

            when (method) {
                "GET" -> handleGet(path, output, headOnly = false)
                "HEAD" -> handleGet(path, output, headOnly = true)
                "POST" -> handlePost(path, headers, bodyText, output)
                "SUBSCRIBE" -> handleSubscribe(path, headers, output)
                "UNSUBSCRIBE" -> handleUnsubscribe(headers, output)
                else -> writeTextResponse(output, 405, "Method Not Allowed", "text/plain", "Method Not Allowed")
            }
        } catch (e: Exception) {
            if (e !is CancellationException && e !is IOException) {
                Log.w(TAG, "Client handling error", e)
            }
        } finally {
            clientSockets.remove(socket)
            closeSocketQuietly(socket)
        }
    }

    private fun handleGet(
        path: String,
        output: OutputStream,
        headOnly: Boolean,
    ) {
        when (path) {
            "/dlna/description.xml" -> {
                val hasIcon = iconBytesProvider() != null
                val xml = DlnaXmlTemplates.buildDeviceDescription(udn, friendlyNameProvider(), hasIcon = hasIcon)
                writeTextResponse(output, 200, "OK", "text/xml; charset=\"utf-8\"", xml, headOnly = headOnly)
            }

            "/dlna/icon.png" -> {
                val iconBytes = iconBytesProvider()
                if (iconBytes != null && iconBytes.isNotEmpty()) {
                    writeBytesResponse(output, 200, "OK", "image/png", iconBytes, headOnly = headOnly)
                } else {
                    writeTextResponse(output, 404, "Not Found", "text/plain", "Not Found", headOnly = headOnly)
                }
            }

            "/dlna/scpd/AVTransport.xml" -> {
                writeTextResponse(
                    output,
                    200,
                    "OK",
                    "text/xml; charset=\"utf-8\"",
                    DlnaXmlTemplates.AV_TRANSPORT_SCPD,
                    headOnly = headOnly,
                )
            }

            "/dlna/scpd/RenderingControl.xml" -> {
                writeTextResponse(
                    output,
                    200,
                    "OK",
                    "text/xml; charset=\"utf-8\"",
                    DlnaXmlTemplates.RENDERING_CONTROL_SCPD,
                    headOnly = headOnly,
                )
            }

            "/dlna/scpd/ConnectionManager.xml" -> {
                writeTextResponse(
                    output,
                    200,
                    "OK",
                    "text/xml; charset=\"utf-8\"",
                    DlnaXmlTemplates.CONNECTION_MANAGER_SCPD,
                    headOnly = headOnly,
                )
            }

            else -> {
                writeTextResponse(output, 404, "Not Found", "text/plain", "Not Found", headOnly = headOnly)
            }
        }
    }

    private suspend fun handlePost(
        path: String,
        headers: Map<String, String>,
        bodyText: String,
        output: OutputStream,
    ) {
        val soapHeader = headers["soapaction"]?.trim()?.trim('"').orEmpty()
        val parsed = parseSoapBody(bodyText)
        val actionName = soapHeader.substringAfter('#', "").ifBlank { parsed.actionName }
        val serviceType =
            soapHeader.substringBefore('#', "").ifBlank { parsed.serviceType }.ifBlank {
                defaultServiceTypeForPath(path)
            }

        try {
            val responseInner =
                when (path) {
                    "/dlna/control/AVTransport" -> dispatchAvTransport(actionName, parsed.args)
                    "/dlna/control/RenderingControl" -> dispatchRenderingControl(actionName, parsed.args)
                    "/dlna/control/ConnectionManager" -> dispatchConnectionManager(actionName)
                    else -> throw DlnaSoapFaultException(401, "Invalid Action")
                }
            val envelope = DlnaXmlTemplates.buildSoapResponse(serviceType, actionName, responseInner)
            writeTextResponse(output, 200, "OK", "text/xml; charset=\"utf-8\"", envelope)
        } catch (fault: DlnaSoapFaultException) {
            val faultXml = DlnaXmlTemplates.buildSoapFault(fault.errorCode, fault.message)
            writeTextResponse(output, 500, "Internal Server Error", "text/xml; charset=\"utf-8\"", faultXml)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "SOAP action $actionName failed", e)
            val faultXml = DlnaXmlTemplates.buildSoapFault(501, e.message ?: "Action Failed")
            writeTextResponse(output, 500, "Internal Server Error", "text/xml; charset=\"utf-8\"", faultXml)
        }
    }

    private suspend fun dispatchAvTransport(
        action: String,
        args: Map<String, String>,
    ): String {
        validateInstanceId(args)
        return when (action) {
            "SetAVTransportURI" -> {
                val uri = args["CurrentURI"]?.trim().orEmpty()
                if (uri.isEmpty()) soapFault(402, "Invalid Args: CurrentURI is empty")
                val rawMeta = args["CurrentURIMetaData"].orEmpty()
                val metadata = DlnaDidlParser.parse(rawMeta, uri)
                handler.onSetAVTransportUri(uri, rawMeta, metadata)
                ""
            }

            "SetNextAVTransportURI" -> {
                val uri = args["NextURI"]?.trim().orEmpty()
                val rawMeta = args["NextURIMetaData"].orEmpty()
                val metadata = DlnaDidlParser.parse(rawMeta, uri)
                handler.onSetNextAVTransportUri(uri, rawMeta, metadata)
                ""
            }

            "Play" -> {
                val speed = args["Speed"]?.trim().orEmpty().ifBlank { "1" }
                handler.onPlay(speed)
                ""
            }

            "Pause" -> {
                handler.onPause()
                ""
            }

            "Stop" -> {
                handler.onStop()
                ""
            }

            "Seek" -> {
                val unit = args["Unit"]?.trim().orEmpty().ifBlank { "REL_TIME" }
                if (!unit.equals("REL_TIME", ignoreCase = true) && !unit.equals("ABS_TIME", ignoreCase = true)) {
                    soapFault(710, "Seek mode not supported")
                }
                val target = args["Target"]?.trim().orEmpty()
                val targetMs = DlnaTimeUtils.parseDurationMs(target)
                handler.onSeek(targetMs)
                ""
            }

            "Next" -> {
                handler.onNext()
                ""
            }

            "Previous" -> {
                handler.onPrevious()
                ""
            }

            "GetTransportInfo" -> {
                val state = handler.getTransportState().wireValue
                """<CurrentTransportState>$state</CurrentTransportState><CurrentTransportStatus>OK</CurrentTransportStatus><CurrentSpeed>1</CurrentSpeed>"""
            }

            "GetPositionInfo" -> {
                val snap = handler.getPositionSnapshot()
                val durStr = DlnaTimeUtils.formatDuration(snap.trackDurationMs)
                val posStr = DlnaTimeUtils.formatDuration(snap.positionMs)
                val metaEsc = DlnaXmlTemplates.escapeXml(snap.currentMetaData)
                val uriEsc = DlnaXmlTemplates.escapeXml(snap.currentUri)
                """<Track>1</Track><TrackDuration>$durStr</TrackDuration><TrackMetaData>$metaEsc</TrackMetaData><TrackURI>$uriEsc</TrackURI><RelTime>$posStr</RelTime><AbsTime>$posStr</AbsTime><RelCount>2147483647</RelCount><AbsCount>2147483647</AbsCount>"""
            }

            "GetMediaInfo" -> {
                val snap = handler.getPositionSnapshot()
                val durStr = DlnaTimeUtils.formatDuration(snap.trackDurationMs)
                val nrTracks = if (snap.currentUri.isBlank()) 0 else 1
                """<NrTracks>$nrTracks</NrTracks><MediaDuration>$durStr</MediaDuration><CurrentURI>${DlnaXmlTemplates.escapeXml(
                    snap.currentUri,
                )}</CurrentURI><CurrentURIMetaData>${DlnaXmlTemplates.escapeXml(
                    snap.currentMetaData,
                )}</CurrentURIMetaData><NextURI>${DlnaXmlTemplates.escapeXml(
                    snap.nextUri,
                )}</NextURI><NextURIMetaData>${DlnaXmlTemplates.escapeXml(
                    snap.nextMetaData,
                )}</NextURIMetaData><PlayMedium>NETWORK</PlayMedium><RecordMedium>NOT_IMPLEMENTED</RecordMedium><WriteStatus>NOT_IMPLEMENTED</WriteStatus>"""
            }

            "GetCurrentTransportActions" -> {
                val actions = transportActionsForState(handler.getTransportState())
                """<Actions>$actions</Actions>"""
            }

            "GetDeviceCapabilities" -> {
                """<PlayMedia>NETWORK</PlayMedia><RecMedia>NOT_IMPLEMENTED</RecMedia><RecQualityModes>NOT_IMPLEMENTED</RecQualityModes>"""
            }

            "GetTransportSettings" -> {
                """<PlayMode>NORMAL</PlayMode><RecQualityMode>NOT_IMPLEMENTED</RecQualityMode>"""
            }

            "SetPlayMode" -> {
                val playMode = args["NewPlayMode"]?.trim().orEmpty()
                if (playMode.isEmpty()) soapFault(402, "Invalid Args: NewPlayMode is empty")
                handler.onSetPlayMode(playMode)
                ""
            }

            else -> {
                soapFault(401, "Invalid Action: $action")
            }
        }
    }

    private fun soapFault(
        errorCode: Int,
        message: String,
    ): Nothing = throw DlnaSoapFaultException(errorCode, message)

    private suspend fun dispatchRenderingControl(
        action: String,
        args: Map<String, String>,
    ): String {
        validateInstanceId(args)
        return when (action) {
            "GetVolume" -> {
                """<CurrentVolume>${handler.getVolume()}</CurrentVolume>"""
            }

            "SetVolume" -> {
                val vol =
                    args["DesiredVolume"]?.trim()?.toIntOrNull()?.coerceIn(0, 100)
                        ?: throw DlnaSoapFaultException(402, "Invalid DesiredVolume")
                handler.setVolume(vol)
                ""
            }

            "GetMute" -> {
                """<CurrentMute>${if (handler.getMute()) 1 else 0}</CurrentMute>"""
            }

            "SetMute" -> {
                val raw = args["DesiredMute"]?.trim().orEmpty()
                val mute = raw == "1" || raw.equals("true", ignoreCase = true)
                handler.setMute(mute)
                ""
            }

            "ListPresets" -> {
                """<CurrentPresetNameList>FactoryDefaults</CurrentPresetNameList>"""
            }

            "SelectPreset" -> {
                ""
            }

            else -> {
                throw DlnaSoapFaultException(401, "Invalid Action: $action")
            }
        }
    }

    private fun validateInstanceId(args: Map<String, String>) {
        val instanceId = args["InstanceID"]?.trim()
        if (!instanceId.isNullOrEmpty() && instanceId != "0") {
            throw DlnaSoapFaultException(718, "Invalid InstanceID: $instanceId")
        }
    }

    private fun dispatchConnectionManager(action: String): String =
        when (action) {
            "GetProtocolInfo" -> {
                val sink = DlnaXmlTemplates.escapeXml(sinkProtocolInfoProvider())
                """<Source></Source><Sink>$sink</Sink>"""
            }

            "GetCurrentConnectionIDs" -> {
                """<ConnectionIDs>0</ConnectionIDs>"""
            }

            "GetCurrentConnectionInfo" -> {
                """<RcsID>0</RcsID><AVTransportID>0</AVTransportID><ProtocolInfo></ProtocolInfo><PeerConnectionManager></PeerConnectionManager><PeerConnectionID>-1</PeerConnectionID><Direction>Input</Direction><Status>OK</Status>"""
            }

            else -> {
                throw DlnaSoapFaultException(401, "Invalid Action: $action")
            }
        }

    private fun handleSubscribe(
        path: String,
        headers: Map<String, String>,
        output: OutputStream,
    ) {
        val sid = headers["sid"]?.trim()
        val timeoutSec = DlnaGenaRegistry.parseTimeoutSeconds(headers["timeout"])
        val sub =
            if (!sid.isNullOrBlank()) {
                genaRegistry.renew(sid, timeoutSec)
            } else {
                val initialXml = buildInitialEventXmlForPath(path)
                genaRegistry.subscribe(path, headers["callback"], timeoutSec, initialXml)
            }
        if (sub == null) {
            writeTextResponse(output, 412, "Precondition Failed", "text/plain", "")
            return
        }
        val headerStr =
            buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("SID: ").append(sub.sid).append("\r\n")
                append("TIMEOUT: Second-").append(timeoutSec).append("\r\n")
                append("Content-Length: 0\r\n")
                append("Connection: close\r\n\r\n")
            }
        output.write(headerStr.toByteArray(Charsets.UTF_8))
        output.flush()
    }

    private fun handleUnsubscribe(
        headers: Map<String, String>,
        output: OutputStream,
    ) {
        val sid = headers["sid"]?.trim().orEmpty()
        if (sid.isEmpty() || !genaRegistry.unsubscribe(sid)) {
            writeTextResponse(output, 412, "Precondition Failed", "text/plain", "")
            return
        }
        writeTextResponse(output, 200, "OK", "text/plain", "")
    }

    private fun buildInitialEventXmlForPath(path: String): String? =
        when (path) {
            "/dlna/event/AVTransport" -> {
                val state = handler.getTransportState()
                val snap = handler.getPositionSnapshot()
                DlnaXmlTemplates.buildAvTransportLastChange(
                    transportState = state.wireValue,
                    currentTrackUri = snap.currentUri,
                    currentTrackDuration = DlnaTimeUtils.formatDuration(snap.trackDurationMs),
                    currentActions = transportActionsForState(state),
                )
            }

            "/dlna/event/RenderingControl" -> {
                DlnaXmlTemplates.buildRenderingControlLastChange(
                    volume = handler.getVolume(),
                    mute = handler.getMute(),
                )
            }

            else -> {
                null
            }
        }

    private fun defaultServiceTypeForPath(path: String): String =
        when (path) {
            "/dlna/control/AVTransport" -> DlnaXmlTemplates.SERVICE_AV_TRANSPORT
            "/dlna/control/RenderingControl" -> DlnaXmlTemplates.SERVICE_RENDERING_CONTROL
            "/dlna/control/ConnectionManager" -> DlnaXmlTemplates.SERVICE_CONNECTION_MANAGER
            else -> DlnaXmlTemplates.SERVICE_AV_TRANSPORT
        }

    private fun writeTextResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        body: String,
        headOnly: Boolean = false,
    ) {
        writeBytesResponse(output, code, reason, contentType, body.toByteArray(Charsets.UTF_8), headOnly = headOnly)
    }

    private fun writeBytesResponse(
        output: OutputStream,
        code: Int,
        reason: String,
        contentType: String,
        bytes: ByteArray,
        headOnly: Boolean = false,
    ) {
        val headers =
            buildString {
                append("HTTP/1.1 ")
                    .append(code)
                    .append(' ')
                    .append(reason)
                    .append("\r\n")
                append("Content-Type: ").append(contentType).append("\r\n")
                append("Content-Length: ").append(bytes.size).append("\r\n")
                append("EXT:\r\n")
                append("Connection: close\r\n\r\n")
            }
        output.write(headers.toByteArray(Charsets.UTF_8))
        if (!headOnly && bytes.isNotEmpty()) {
            output.write(bytes)
        }
        output.flush()
    }

    private fun readLine(input: InputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null else buffer.toString(Charsets.UTF_8.name())
            }
            if (b == '\n'.code) {
                val arr = buffer.toByteArray()
                val len = if (arr.isNotEmpty() && arr[arr.size - 1] == '\r'.code.toByte()) arr.size - 1 else arr.size
                return String(arr, 0, len, Charsets.UTF_8)
            }
            if (buffer.size() >= MAX_HTTP_LINE_BYTES) {
                throw HttpLineTooLongException("HTTP line exceeded $MAX_HTTP_LINE_BYTES bytes")
            }
            buffer.write(b)
        }
    }

    private class HttpLineTooLongException(
        message: String,
    ) : IOException(message)

    internal data class ParsedSoapRequest(
        val actionName: String,
        val serviceType: String,
        val args: Map<String, String>,
    )

    companion object {
        private const val TAG = "DlnaDmrHttpServer"
        private const val MAX_BODY_BYTES = 1024 * 1024
        private const val MAX_HTTP_LINE_BYTES = 16 * 1024
        private const val MAX_HEADER_COUNT = 100

        fun transportActionsForState(state: DlnaTransportState): String =
            when (state) {
                DlnaTransportState.PLAYING -> "Pause,Stop,Seek,Next,Previous"
                DlnaTransportState.PAUSED_PLAYBACK -> "Play,Stop,Seek,Next,Previous"
                DlnaTransportState.STOPPED, DlnaTransportState.TRANSITIONING -> "Play,Stop,Seek"
                DlnaTransportState.NO_MEDIA_PRESENT -> "Stop"
            }

        internal fun parseSoapBody(xmlText: String): ParsedSoapRequest {
            if (xmlText.isBlank()) return ParsedSoapRequest("", "", emptyMap())
            return runCatching {
                val factory =
                    DocumentBuilderFactory.newInstance().apply {
                        isNamespaceAware = true
                    }
                val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xmlText)))
                val allNodes = doc.getElementsByTagName("*")
                var bodyElement: Element? = null
                for (i in 0 until allNodes.length) {
                    val node = allNodes.item(i)
                    if (node.nodeType == Node.ELEMENT_NODE) {
                        val el = node as Element
                        val local = el.localName ?: el.tagName.substringAfter(':')
                        if (local.equals("Body", ignoreCase = true)) {
                            bodyElement = el
                            break
                        }
                    }
                }
                val actionElement =
                    bodyElement?.let { body ->
                        (0 until body.childNodes.length)
                            .asSequence()
                            .map { body.childNodes.item(it) }
                            .firstOrNull { it.nodeType == Node.ELEMENT_NODE } as? Element
                    } ?: return ParsedSoapRequest("", "", emptyMap())

                val actionName = actionElement.localName ?: actionElement.tagName.substringAfter(':')
                val serviceType = actionElement.namespaceURI.orEmpty()
                val args = LinkedHashMap<String, String>()
                val children = actionElement.childNodes
                for (i in 0 until children.length) {
                    val child = children.item(i)
                    if (child.nodeType == Node.ELEMENT_NODE) {
                        val argEl = child as Element
                        val argName = argEl.localName ?: argEl.tagName.substringAfter(':')
                        args[argName] = argEl.textContent.orEmpty()
                    }
                }
                ParsedSoapRequest(actionName, serviceType, args)
            }.getOrDefault(ParsedSoapRequest("", "", emptyMap()))
        }
    }
}
