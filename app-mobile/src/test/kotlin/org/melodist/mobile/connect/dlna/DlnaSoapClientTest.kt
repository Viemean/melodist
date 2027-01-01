package org.melodist.mobile.connect.dlna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.melodist.model.Song

class DlnaSoapClientTest {
    @Test
    fun `parsePositionInfo decodes xml entities in TrackURI`() {
        val xml =
            """
            <s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">
              <s:Body>
                <u:GetPositionInfoResponse xmlns:u="urn:schemas-upnp-org:service:AVTransport:1">
                  <TrackDuration>00:03:05</TrackDuration>
                  <TrackURI>http://192.168.110.8:8766/stream/proxy?url=http%3A%2F%2Fa.mp3&amp;token=abc</TrackURI>
                  <RelTime>00:01:13</RelTime>
                </u:GetPositionInfoResponse>
              </s:Body>
            </s:Envelope>
            """.trimIndent()

        val info = DlnaSoapClient.parsePositionInfo(xml)

        assertEquals(185_000L, info.durationMs)
        assertEquals(73_000L, info.positionMs)
        assertEquals("http://192.168.110.8:8766/stream/proxy?url=http%3A%2F%2Fa.mp3&token=abc", info.trackUri)
    }

    @Test
    fun `parsePositionInfo treats blank and NOT_IMPLEMENTED TrackURI as null`() {
        val xml =
            "<GetPositionInfoResponse>" +
                "<TrackDuration>00:01:00</TrackDuration>" +
                "<TrackURI>NOT_IMPLEMENTED</TrackURI>" +
                "<RelTime>00:00:10</RelTime>" +
                "</GetPositionInfoResponse>"
        assertNull(DlnaSoapClient.parsePositionInfo(xml).trackUri)
    }

    @Test
    fun `buildDidlMetadata escapes song fields and preserves protocolInfo`() {
        val song =
            Song(
                songMid = "mid_1",
                name = "A & B <Live>",
                singer = "Artist \"X\"",
                album = "Album '1'",
            )
        val didl =
            DlnaSoapClient.buildDidlMetadata(
                streamUrl = "http://192.168.110.8:8766/a?x=1&y=2",
                coverUrl = "https://example.com/c.jpg?a=1&b=2",
                song = song,
                mimeType = "audio/flac",
            )

        assertTrue(didl.contains("<dc:title>A &amp; B &lt;Live&gt;</dc:title>"))
        assertTrue(didl.contains("<upnp:artist>Artist &quot;X&quot;</upnp:artist>"))
        assertTrue(didl.contains("<upnp:album>Album &apos;1&apos;</upnp:album>"))
        assertTrue(didl.contains("""<res protocolInfo="http-get:*:audio/flac:*">http://192.168.110.8:8766/a?x=1&amp;y=2</res>"""))
    }

    @Test
    fun `unescapeXml does not double-unescape amp entities`() {
        assertEquals("&lt;tag&gt; & \"x\" 'y'", DlnaSoapClient.unescapeXml("&amp;lt;tag&amp;gt; &amp; &quot;x&quot; &apos;y&apos;"))
    }
}
