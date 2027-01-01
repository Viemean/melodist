package org.melodist.mobile.connect.dlna

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class DlnaDiscoveryManagerTest {
    @Test
    fun `resolveControlUrl resolves relative path with URLBase lacking trailing slash`() {
        val xml = "<root><URLBase>http://192.168.110.73:16458</URLBase></root>"
        val result =
            DlnaDiscoveryManager.resolveControlUrl(
                location = "http://192.168.110.73:16458/",
                rawCu = "AVTransport/ff3d3ffe-7d67-4f76-b9b8-e7ee7ff7bffe/control",
                xml = xml,
            )
        assertEquals("http://192.168.110.73:16458/AVTransport/ff3d3ffe-7d67-4f76-b9b8-e7ee7ff7bffe/control", result)
    }

    @Test
    fun `resolveControlUrl resolves relative path against location filename when URLBase absent`() {
        val xml = "<root></root>"
        val result =
            DlnaDiscoveryManager.resolveControlUrl(
                location = "http://192.168.1.50:8080/description.xml",
                rawCu = "AVTransport/control",
                xml = xml,
            )
        assertEquals("http://192.168.1.50:8080/AVTransport/control", result)
    }

    @Test
    fun `resolveControlUrl preserves absolute control URL`() {
        val xml = "<root></root>"
        val result =
            DlnaDiscoveryManager.resolveControlUrl(
                location = "http://192.168.1.50:8080/description.xml",
                rawCu = "http://192.168.1.50:9090/custom/control",
                xml = xml,
            )
        assertEquals("http://192.168.1.50:9090/custom/control", result)
    }

    @Test
    fun `resolveControlUrl resolves absolute path against host root`() {
        val xml = "<root></root>"
        val result =
            DlnaDiscoveryManager.resolveControlUrl(
                location = "http://192.168.1.50:8080/upnp/desc.xml",
                rawCu = "/control/avt",
                xml = xml,
            )
        assertEquals("http://192.168.1.50:8080/control/avt", result)
    }

    @Test
    fun `parseDeviceDescriptionXml keeps standard MediaRenderer even with QQMusic name`() {
        val xml =
            """
            <root xmlns="urn:schemas-upnp-org:device-1-0">
              <device>
                <deviceType>urn:schemas-upnp-org:device:MediaRenderer:1</deviceType>
                <friendlyName>QQMusic-Dell-G15-5511</friendlyName>
                <manufacturer>Melodist</manufacturer>
                <modelName>QQMusic Electron</modelName>
                <UDN>uuid:583f9506-d9c7-4b49-9b42-f3ae5ab7d631</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/dlna/control/AVTransport</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:RenderingControl:1</serviceType>
                    <controlURL>/dlna/control/RenderingControl</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
            """.trimIndent()

        val device =
            DlnaDiscoveryManager.parseDeviceDescriptionXml(
                location = "http://192.168.110.244:49152/dlna/description.xml",
                xml = xml,
            )

        assertNotNull(device)
        assertEquals("uuid:583f9506-d9c7-4b49-9b42-f3ae5ab7d631", device?.id)
        assertEquals("QQMusic-Dell-G15-5511", device?.name)
        assertEquals("http://192.168.110.244:49152/dlna/control/AVTransport", device?.controlUrl)
        assertEquals("http://192.168.110.244:49152/dlna/control/RenderingControl", device?.renderingControlUrl)
        assertEquals("Melodist", device?.manufacturer)
        assertEquals("QQMusic Electron", device?.modelName)
    }

    @Test
    fun `parseDeviceDescriptionXml keeps dual-protocol device with QQ Chinese name and QPlay`() {
        val xml =
            """
            <root>
              <device>
                <friendlyName>客厅QQ音乐音箱</friendlyName>
                <UDN>uuid:dual-protocol-speaker</UDN>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-tencent-com:service:QPlay:2</serviceType>
                    <controlURL>/qplay/control</controlURL>
                  </service>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>/avt/control</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
            """.trimIndent()

        val device =
            DlnaDiscoveryManager.parseDeviceDescriptionXml(
                location = "http://192.168.1.20:8080/desc.xml",
                xml = xml,
            )

        assertNotNull(device)
        assertEquals("客厅QQ音乐音箱", device?.name)
        assertEquals("http://192.168.1.20:8080/avt/control", device?.controlUrl)
    }

    @Test
    fun `parseDeviceDescriptionXml rejects QPlay-only device without AVTransport`() {
        val xml =
            """
            <root>
              <device>
                <friendlyName>QPlay Speaker</friendlyName>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-tencent-com:service:QPlay:2</serviceType>
                    <controlURL>/qplay/control</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
            """.trimIndent()

        val device =
            DlnaDiscoveryManager.parseDeviceDescriptionXml(
                location = "http://192.168.1.21:8080/desc.xml",
                xml = xml,
            )

        assertNull(device)
    }

    @Test
    fun `parseDeviceDescriptionXml rejects AVTransport text outside serviceType or empty controlURL`() {
        val nonServiceXml =
            """
            <root>
              <device>
                <friendlyName>Not A Renderer</friendlyName>
                <modelDescription>mentions AVTransport:1 only here</modelDescription>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:ConnectionManager:1</serviceType>
                    <controlURL>/cm/control</controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
            """.trimIndent()
        val emptyControlXml =
            """
            <root>
              <device>
                <friendlyName>Broken Renderer</friendlyName>
                <serviceList>
                  <service>
                    <serviceType>urn:schemas-upnp-org:service:AVTransport:1</serviceType>
                    <controlURL>   </controlURL>
                  </service>
                </serviceList>
              </device>
            </root>
            """.trimIndent()

        assertNull(DlnaDiscoveryManager.parseDeviceDescriptionXml("http://192.168.1.22:8080/desc.xml", nonServiceXml))
        assertNull(DlnaDiscoveryManager.parseDeviceDescriptionXml("http://192.168.1.23:8080/desc.xml", emptyControlXml))
    }

    @Test
    fun `extractLocationFromNotify parses alive notifications and ignores others`() {
        val aliveNotify =
            "NOTIFY * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "NTS: ssdp:alive\r\n" +
                "location: http://192.168.110.244:49152/dlna/description.xml\r\n\r\n"
        val byebyeNotify =
            "NOTIFY * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "NTS: ssdp:byebye\r\n" +
                "LOCATION: http://192.168.110.244:49152/dlna/description.xml\r\n\r\n"
        val mSearch =
            "M-SEARCH * HTTP/1.1\r\n" +
                "HOST: 239.255.255.250:1900\r\n" +
                "LOCATION: http://192.168.110.244:49152/dlna/description.xml\r\n\r\n"

        assertEquals(
            "http://192.168.110.244:49152/dlna/description.xml",
            DlnaDiscoveryManager.extractLocationFromNotify(aliveNotify),
        )
        assertNull(DlnaDiscoveryManager.extractLocationFromNotify(byebyeNotify))
        assertNull(DlnaDiscoveryManager.extractLocationFromNotify(mSearch))
    }
}
