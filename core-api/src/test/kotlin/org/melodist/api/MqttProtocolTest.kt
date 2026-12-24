package org.melodist.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class MqttProtocolTest {
    @Test
    fun testBuildConnectPacket() {
        val bytes =
            MqttProtocol.buildConnectPacket(
                clientId = "test_client",
                authMethod = "pass",
                userProperties = listOf("tmeAppID" to "qqmusic"),
            )
        assertNotNull(bytes)
        assertEquals(0x10.toByte(), bytes[0])
    }

    @Test
    fun testBuildSubscribePacket() {
        val bytes =
            MqttProtocol.buildSubscribePacket(
                packetId = 1,
                topic = "management.qrcode_login/test_uuid",
                userProperties = listOf("authorization" to "tmelogin"),
            )
        assertNotNull(bytes)
        assertEquals((0x82).toByte(), bytes[0])
    }

    @Test
    fun testBuildSubscribePacketUsesUtf8ByteLengthForNonAscii() {
        val topic = "音乐/测试"
        val utf8Bytes = topic.toByteArray(Charsets.UTF_8)
        val packet = MqttProtocol.buildSubscribePacket(packetId = 1, topic = topic)
        // Fixed header (0x82, remainingLen) + packetId(2) + propsLen(1) + topicLen(2) + topicUtf8 + qos(1)
        val expectedRemainingLen = 2 + 1 + 2 + utf8Bytes.size + 1
        assertEquals(expectedRemainingLen, packet[1].toInt() and 0xFF)
        val writtenTopicLen = ((packet[5].toInt() and 0xFF) shl 8) or (packet[6].toInt() and 0xFF)
        assertEquals(utf8Bytes.size, writtenTopicLen)
    }

    @Test
    fun testParseMalformedAndTruncatedPacketsDoNotThrow() {
        // 5-byte malformed variable byte integer
        assertNull(MqttProtocol.parsePacket(byteArrayOf(0x20, 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x80.toByte(), 0x01)))
        // Truncated remaining length
        assertNull(MqttProtocol.parsePacket(byteArrayOf(0x30)))
        // Truncated PUBLISH topic string
        val pub = MqttProtocol.parsePacket(byteArrayOf(0x30, 0x04, 0x00, 0x10, 0x41, 0x42))
        assertNotNull(pub)
    }

    @Test
    fun testFetchOfficialAppQrCode() =
        kotlinx.coroutines.runBlocking {
            val service = LoginApiService()
            val qr = service.fetchOfficialAppQrCode()
            assertNotNull(qr)
            assertNotNull(qr.identifier)
            assert(qr.imageBytes.isNotEmpty())
            val status = service.pollOfficialAppQrStatus(qr.identifier)
            assertNotNull(status)
            service.cancelOfficialAppSession(qr.identifier)
        }
}
