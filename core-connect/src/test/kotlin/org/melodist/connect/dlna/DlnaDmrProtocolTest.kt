package org.melodist.connect.dlna

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DlnaDmrProtocolTest {
    @Test
    fun `didl parser handles double escaped xml and unescaped ampersands`() {
        val rawMeta =
            "&lt;DIDL-Lite xmlns=&quot;urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/&quot; " +
                "xmlns:dc=&quot;http://purl.org/dc/elements/1.1/&quot; " +
                "xmlns:upnp=&quot;urn:schemas-upnp-org:metadata-1-0/upnp/&quot;&gt;" +
                "&lt;item id=&quot;1&quot;&gt;" +
                "&lt;dc:title&gt;Rock & Roll&lt;/dc:title&gt;" +
                "&lt;upnp:artist&gt;Artist A & B&lt;/upnp:artist&gt;" +
                "&lt;upnp:album&gt;Live Album&lt;/upnp:album&gt;" +
                "&lt;upnp:albumArtURI&gt;http://192.168.1.10/cover.jpg?w=300&h=300&lt;/upnp:albumArtURI&gt;" +
                "&lt;res protocolInfo=&quot;http-get:*:audio/flac:*&quot; duration=&quot;0:04:15.500&quot;&gt;http://192.168.1.10/track.flac&lt;/res&gt;" +
                "&lt;/item&gt;&lt;/DIDL-Lite&gt;"

        val parsed = DlnaDidlParser.parse(rawMeta, "http://192.168.1.10/track.flac")
        assertEquals("Rock & Roll", parsed.title)
        assertEquals("Artist A & B", parsed.artist)
        assertEquals("Live Album", parsed.album)
        assertEquals("http://192.168.1.10/cover.jpg?w=300&h=300", parsed.coverUrl)
        assertEquals("audio/flac", parsed.mimeType)
        assertEquals(255_000L, parsed.durationMs)
    }

    @Test
    fun `didl parser falls back to decoded url filename when metadata missing`() {
        val parsed = DlnaDidlParser.parse("", "http://192.168.1.20:8080/music/%E5%A4%9C%E6%9B%B2.flac?token=1")
        assertEquals("夜曲", parsed.title)
        assertEquals("", parsed.artist)
        assertEquals(false, parsed.hasExplicitMetadata)
        assertEquals("audio/dsd", DlnaDidlParser.inferMimeFromUrl("http://192.168.1.20/test.dsf"))
        assertEquals("video/x-matroska", DlnaDidlParser.inferMimeFromUrl("http://192.168.1.20/movie.mkv"))
        assertEquals("video/mp4", DlnaDidlParser.inferMimeFromUrl("http://192.168.1.20/clip.mp4"))
        assertEquals(
            "audio/mp4",
            DlnaDidlParser.inferMimeFromUrl("http://192.168.1.20/song.mp4", "object.item.audioItem.musicTrack"),
        )
    }

    @Test
    fun `time utils formats and parses dlna durations`() {
        assertEquals("00:00:00", DlnaTimeUtils.formatDuration(0L))
        assertEquals("01:02:03", DlnaTimeUtils.formatDuration(3723_000L))
        assertEquals(3723_000L, DlnaTimeUtils.parseDurationMs("1:02:03.450"))
        assertEquals(185_000L, DlnaTimeUtils.parseDurationMs("03:05"))
        assertEquals(0L, DlnaTimeUtils.parseDurationMs("invalid"))
    }

    @Test
    fun `gena registry parses callback urls and timeouts`() {
        val urls = DlnaGenaRegistry.parseCallbackUrls("<http://192.168.1.5:9000/notify> <http://10.0.0.2:9001/cb>")
        assertEquals(listOf("http://192.168.1.5:9000/notify", "http://10.0.0.2:9001/cb"), urls)
        assertEquals(1800, DlnaGenaRegistry.parseTimeoutSeconds("Second-1800"))
        assertEquals(3600, DlnaGenaRegistry.parseTimeoutSeconds("Second-infinite"))
    }

    @Test
    fun `gena registry rejects loopback link-local and public callback urls`() {
        assertTrue(DlnaGenaRegistry.isSafeCallbackUrl("http://192.168.1.5:9000/notify"))
        assertTrue(DlnaGenaRegistry.isSafeCallbackUrl("http://10.0.0.2:9001/cb"))
        assertFalse(DlnaGenaRegistry.isSafeCallbackUrl("http://127.0.0.1:8090/mcp"))
        assertFalse(DlnaGenaRegistry.isSafeCallbackUrl("http://169.254.169.254/latest/meta-data/"))
        assertFalse(DlnaGenaRegistry.isSafeCallbackUrl("http://8.8.8.8:80/cb"))
        assertFalse(DlnaGenaRegistry.isSafeCallbackUrl("http://0.0.0.0:80/cb"))

        val registry = DlnaGenaRegistry()
        assertNull(registry.subscribe("/dlna/event/AVTransport", "<http://127.0.0.1:8090/mcp>", 300, null))
    }

    @Test
    fun `soap response escapes serviceType and sanitizes actionName`() {
        val xml =
            DlnaXmlTemplates.buildSoapResponse(
                serviceType = "urn:test\" injected=\"1",
                actionName = "Play><evil",
                bodyXml = "",
            )
        assertTrue(xml.contains("xmlns:u=\"urn:test&quot; injected=&quot;1\""))
        assertTrue(xml.contains("<u:PlayevilResponse "))
        assertFalse(xml.contains("<evil"))
    }

    @Test
    fun `ssdp helper identifies m-search and builds valid response`() {
        val packet = "M-SEARCH * HTTP/1.1\r\nHOST: 239.255.255.250:1900\r\nMAN: \"ssdp:discover\"\r\nST: ssdp:all\r\nMX: 2\r\n\r\n"
        assertTrue(DlnaSsdpServer.isMSearchPacket(packet))
        val headers = DlnaSsdpServer.parseHeaders(packet)
        assertEquals("ssdp:all", headers["st"])
        val response = DlnaSsdpServer.buildMSearchResponse("http://192.168.1.9:49152/dlna/description.xml", "upnp:rootdevice", "uuid:123::upnp:rootdevice")
        assertTrue(response.contains("LOCATION: http://192.168.1.9:49152/dlna/description.xml"))
    }

    @Test
    fun `http server serves description xml and dispatches soap actions`() {
        val fakeHandler = FakeDmrHandler()
        val gena = DlnaGenaRegistry()
        val server =
            DlnaDmrHttpServer(
                udn = "test-udn-001",
                friendlyNameProvider = { "Melodist LivingRoom TV" },
                handler = fakeHandler,
                genaRegistry = gena,
                preferredPort = 0,
                iconBytesProvider = { byteArrayOf(1, 2, 3, 4) },
            )
        server.start()
        try {
            val client = OkHttpClient()
            val baseUrl = "http://127.0.0.1:${server.actualPort}"

            val descResp = client.newCall(Request.Builder().url("$baseUrl/dlna/description.xml").build()).execute()
            assertEquals(200, descResp.code)
            val descBody = descResp.body.string()
            assertTrue(descBody.contains("Melodist LivingRoom TV"))
            assertTrue(descBody.contains("urn:schemas-upnp-org:device:MediaRenderer:1"))
            assertTrue(descBody.contains("<url>/dlna/icon.png</url>"))

            val headResp =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("$baseUrl/dlna/description.xml")
                            .head()
                            .build(),
                    ).execute()
            assertEquals(200, headResp.code)
            assertEquals("", headResp.body.string())

            val iconResp = client.newCall(Request.Builder().url("$baseUrl/dlna/icon.png").build()).execute()
            assertEquals(200, iconResp.code)
            assertEquals(4, iconResp.body.bytes().size)

            val setUriSoap =
                """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
  <s:Body>
    <u:SetAVTransportURI xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
      <InstanceID>0</InstanceID>
      <CurrentURI>http://127.0.0.1:8000/test.flac</CurrentURI>
      <CurrentURIMetaData>&lt;DIDL-Lite&gt;&lt;item&gt;&lt;dc:title&gt;Cyan Blue&lt;/dc:title&gt;&lt;/item&gt;&lt;/DIDL-Lite&gt;</CurrentURIMetaData>
    </u:SetAVTransportURI>
  </s:Body>
</s:Envelope>"""
            val soapResp =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("$baseUrl/dlna/control/AVTransport")
                            .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#SetAVTransportURI\"")
                            .post(setUriSoap.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                            .build(),
                    ).execute()
            assertEquals(200, soapResp.code)
            assertEquals("http://127.0.0.1:8000/test.flac", fakeHandler.lastUri)
            assertNotNull(fakeHandler.lastMetadata)
            assertEquals("Cyan Blue", fakeHandler.lastMetadata?.title)

            val setVolSoap =
                """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
  <s:Body>
    <u:SetVolume xmlns:u="urn:schemas-upnp-org:service:RenderingControl:1">
      <InstanceID>0</InstanceID>
      <Channel>Master</Channel>
      <DesiredVolume>68</DesiredVolume>
    </u:SetVolume>
  </s:Body>
</s:Envelope>"""
            val volResp =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("$baseUrl/dlna/control/RenderingControl")
                            .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:RenderingControl:1#SetVolume\"")
                            .post(setVolSoap.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                            .build(),
                    ).execute()
            assertEquals(200, volResp.code)
            assertEquals(68, fakeHandler.getVolume())

            val badSeekSoap =
                """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
  <s:Body>
    <u:Seek xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
      <InstanceID>0</InstanceID>
      <Unit>TRACK_NR</Unit>
      <Target>2</Target>
    </u:Seek>
  </s:Body>
</s:Envelope>"""
            val faultResp =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("$baseUrl/dlna/control/AVTransport")
                            .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#Seek\"")
                            .post(badSeekSoap.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                            .build(),
                    ).execute()
            assertEquals(500, faultResp.code)
            assertTrue(faultResp.body.string().contains("<errorCode>710</errorCode>"))

            val badPlayModeSoap =
                """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
  <s:Body>
    <u:SetPlayMode xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
      <InstanceID>0</InstanceID>
      <NewPlayMode>SHUFFLE</NewPlayMode>
    </u:SetPlayMode>
  </s:Body>
</s:Envelope>"""
            val playModeResp =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("$baseUrl/dlna/control/AVTransport")
                            .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#SetPlayMode\"")
                            .post(badPlayModeSoap.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                            .build(),
                    ).execute()
            assertEquals(500, playModeResp.code)
            assertTrue(playModeResp.body.string().contains("<errorCode>712</errorCode>"))

            val badInstanceSoap =
                """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
  <s:Body>
    <u:GetTransportInfo xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
      <InstanceID>9</InstanceID>
    </u:GetTransportInfo>
  </s:Body>
</s:Envelope>"""
            val instanceResp =
                client
                    .newCall(
                        Request
                            .Builder()
                            .url("$baseUrl/dlna/control/AVTransport")
                            .addHeader("SOAPACTION", "\"urn:schemas-upnp-org:service:AVTransport:1#GetTransportInfo\"")
                            .post(badInstanceSoap.toRequestBody("text/xml; charset=utf-8".toMediaType()))
                            .build(),
                    ).execute()
            assertEquals(500, instanceResp.code)
            assertTrue(instanceResp.body.string().contains("<errorCode>718</errorCode>"))
        } finally {
            server.stop()
        }
    }

    private class FakeDmrHandler : DlnaDmrHandler {
        var lastUri: String? = null
        var lastMetadata: DlnaMediaMetadata? = null
        private var state = DlnaTransportState.NO_MEDIA_PRESENT
        private var volume = 50
        private var mute = false

        override suspend fun onSetAVTransportUri(
            uri: String,
            rawMetaData: String,
            metadata: DlnaMediaMetadata,
        ) {
            lastUri = uri
            lastMetadata = metadata
            state = DlnaTransportState.STOPPED
        }

        override suspend fun onSetNextAVTransportUri(
            uri: String,
            rawMetaData: String,
            metadata: DlnaMediaMetadata,
        ) = Unit

        override suspend fun onPlay(speed: String) {
            state = DlnaTransportState.PLAYING
        }

        override suspend fun onPause() {
            state = DlnaTransportState.PAUSED_PLAYBACK
        }

        override suspend fun onStop() {
            state = DlnaTransportState.STOPPED
        }

        override suspend fun onSeek(positionMs: Long) = Unit

        override suspend fun onNext() = Unit

        override suspend fun onPrevious() = Unit

        override fun getTransportState(): DlnaTransportState = state

        override fun getPositionSnapshot(): DlnaPositionSnapshot = DlnaPositionSnapshot(currentUri = lastUri.orEmpty())

        override fun getVolume(): Int = volume

        override suspend fun setVolume(volume: Int) {
            this.volume = volume
        }

        override fun getMute(): Boolean = mute

        override suspend fun setMute(mute: Boolean) {
            this.mute = mute
        }
    }
}
