package org.melodist.api

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.melodist.model.AudioQualityTier
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

class MusicApiPlayReportTest {
    @Test
    fun `computeTimeKey generates expected uppercase md5 hex`() {
        val optime = 1760246338L
        val timeSec = 60L
        val uin = "12345678"
        // 1760246338 + 60 + 12345678 + gk2$Lh-&l4#!4iow
        val expected = md5Hex("17602463386012345678gk2\$Lh-&l4#!4iow").uppercase()
        val actual = computeTimeKey(optime, timeSec, uin)
        assertEquals(expected, actual)
    }

    @Test
    fun `buildPlayStreamXml formats valid xml payload`() {
        val deviceInfo =
            DeviceReportInfo(
                model = "TestDevice",
                osVersion = "14",
                sdkInt = 34,
                androidId = "0123456789abcdef",
                openUdid = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678",
            )
        val xml =
            buildPlayStreamXml(
                songId = 186016L,
                durationSec = 269L,
                playTimeSec = 60L,
                deviceInfo = deviceInfo,
                uin = "12345678",
                authst = "W_X_TEST_KEY",
                openid = "mock_open_id_123",
                accessToken = "mock_access_token_456",
                optime = 1760246338L,
            )

        assertTrue(xml.startsWith("<?xml version=\"1.0\" encoding=\"UTF-8\"?><root>"))
        assertTrue(xml.contains("<OpenUDID>a1b2c3d4e5f60718293a4b5c6d7e8f9012345678</OpenUDID>"))
        assertTrue(xml.contains("<aid>0123456789abcdef</aid>"))
        assertTrue(xml.contains("<phonetype>TestDevice</phonetype>"))
        assertTrue(xml.contains("<os_ver>14</os_ver>"))
        assertTrue(xml.contains("<devicelevel>34</devicelevel>"))
        assertTrue(xml.contains("<qq>12345678</qq>"))
        assertTrue(xml.contains("<tmeLoginType>1</tmeLoginType>")) // W_X key -> 1
        assertTrue(xml.contains("<psrf_qqopenid>mock_open_id_123</psrf_qqopenid>"))
        assertTrue(xml.contains("<psrf_qqaccess_token>mock_access_token_456</psrf_qqaccess_token>"))
        assertTrue(xml.contains("<v4ip>"))
        assertTrue(xml.contains("""songid="186016""""))
        assertTrue(xml.contains("""time="60""""))
        assertTrue(xml.contains("""audiotime="269""""))
        assertTrue(xml.contains("""play_duration_mi="60000""""))
        assertTrue(xml.contains("""singerid="0""""))
        assertTrue(xml.contains("""co_singer="""""))
        assertTrue(xml.contains("""listen_together="0""""))
        assertTrue(xml.endsWith("</root>"))
    }

    @Test
    fun `buildPlayStreamXml serializes singer, co_singer, playmode, speed and listen_together`() {
        val deviceInfo =
            DeviceReportInfo(
                model = "TestDevice",
                osVersion = "14",
                sdkInt = 34,
                androidId = "0123456789abcdef",
                openUdid = "a1b2c3d4e5f60718293a4b5c6d7e8f9012345678",
            )
        val xml =
            buildPlayStreamXml(
                songId = 186016L,
                durationSec = 269L,
                playTimeSec = 90L,
                deviceInfo = deviceInfo,
                uin = "12345678",
                authst = "Q_H_L_TEST",
                optime = 1760246338L,
                singerId = 4558L,
                coSingerIds = listOf(4558L, 1001L, 2002L),
                playMode = 3,
                repeatTimes = 2,
                playSpeed = 1.25f,
                listenTogether = true,
                qualityTier = AudioQualityTier.HiRes,
            )

        assertTrue(xml.contains("""singerid="4558""""))
        assertTrue(xml.contains("""co_singer="1001,2002""""))
        assertTrue(xml.contains("""playmode="3""""))
        assertTrue(xml.contains("""repeat_times="2""""))
        assertTrue(xml.contains("""play_speed="1.25""""))
        assertTrue(xml.contains("""listen_together="1""""))
        assertTrue(xml.contains("""filetype="8""""))
        assertTrue(xml.contains("""music_quality="2400""""))
    }

    @Test
    fun `resolveLocalIpv4Address returns non-empty valid ipv4 address`() {
        val ip = resolveLocalIpv4Address()
        assertTrue(ip.isNotBlank())
        val parts = ip.split(".")
        assertEquals(4, parts.size)
        assertTrue(parts.all { it.toIntOrNull() in 0..255 })
    }

    @Test
    fun `compressGzip accurately compresses data and preserves content upon decompression`() {
        val sample = "Test imusic_tj gzip stream payload verification content"
        val compressed = compressGzip(sample.toByteArray(Charsets.UTF_8))
        assertTrue(compressed.isNotEmpty())

        val decompressed =
            GZIPInputStream(ByteArrayInputStream(compressed)).use { stream ->
                stream.readBytes().toString(Charsets.UTF_8)
            }
        assertEquals(sample, decompressed)
    }
}
