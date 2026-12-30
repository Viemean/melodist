package org.melodist.api

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.melodist.model.WebDavServer
import javax.xml.parsers.DocumentBuilder
import javax.xml.parsers.DocumentBuilderFactory
import javax.xml.parsers.ParserConfigurationException

class WebDavServiceTest {
    @Test
    fun testBuildFullUriStandard() {
        val server = WebDavServer(url = "http://192.168.1.100:5005/dav", rootPath = "/dav")
        val uri = WebDavService.buildFullUri(server, "/dav/Music/test.flac")
        assertEquals("http://192.168.1.100:5005/dav/Music/test.flac", uri.toString())
    }

    @Test
    fun testBuildFullUriRelative() {
        val server = WebDavServer(url = "http://192.168.1.100:5005/dav/", rootPath = "/dav")
        val uri = WebDavService.buildFullUri(server, "Music/test.flac")
        assertEquals("http://192.168.1.100:5005/dav/Music/test.flac", uri.toString())
    }

    @Test
    fun testInferTitleArtistHyphen() {
        val (title, artist) = WebDavService.inferTitleArtist("周杰伦 - 晴天.flac")
        assertEquals("晴天", title)
        assertEquals("周杰伦", artist)
    }

    @Test
    fun testInferTitleArtistNumbered() {
        val (title, artist) = WebDavService.inferTitleArtist("01. 七里香.mp3")
        assertEquals("七里香", title)
        assertEquals("WebDAV 音频", artist)
    }

    @Test
    fun testBuildFullUriPreservesPlusSignAndSpace() {
        val server = WebDavServer(url = "http://192.168.1.100:5005/dav", rootPath = "/dav")
        val uri = WebDavService.buildFullUri(server, "/dav/Music/A+B Track.flac")
        assertEquals("http://192.168.1.100:5005/dav/Music/A%2BB%20Track.flac", uri.toString())
        assertEquals("/dav/Music/A+B Track.flac", WebDavService.decodeUriPath(uri.rawPath))
    }

    @Test
    fun testConfigureSecureDocumentBuilderFactoryToleratesUnsupportedXInclude() {
        val stubFactory =
            object : DocumentBuilderFactory() {
                override fun newDocumentBuilder(): DocumentBuilder = throw UnsupportedOperationException()

                override fun setAttribute(
                    name: String?,
                    value: Any?,
                ) = Unit

                override fun getAttribute(name: String?): Any? = null

                override fun setFeature(
                    name: String?,
                    value: Boolean,
                ): Unit = throw ParserConfigurationException("unsupported")

                override fun getFeature(name: String?): Boolean = false
            }

        val configured = WebDavService.configureSecureDocumentBuilderFactory(stubFactory)
        assertTrue(configured.isNamespaceAware)
        assertFalse(configured.isExpandEntityReferences)
    }
}
