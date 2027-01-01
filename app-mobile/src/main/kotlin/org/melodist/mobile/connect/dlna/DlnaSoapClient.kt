package org.melodist.mobile.connect.dlna

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.Song
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.regex.Pattern

data class DlnaPositionInfo(
    val positionMs: Long,
    val durationMs: Long,
    val trackUri: String? = null,
)

object DlnaSoapClient {
    private const val SERVICE_AV_TRANSPORT = "urn:schemas-upnp-org:service:AVTransport:1"
    private const val SERVICE_RENDERING_CONTROL = "urn:schemas-upnp-org:service:RenderingControl:1"

    private val client =
        OkHttpClient
            .Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .writeTimeout(8, TimeUnit.SECONDS)
            .build()

    private val trackDurationRegex = Pattern.compile("<TrackDuration>([^<]*)</TrackDuration>", Pattern.CASE_INSENSITIVE)
    private val trackUriRegex = Pattern.compile("<TrackURI>([^<]*)</TrackURI>", Pattern.CASE_INSENSITIVE)
    private val relTimeRegex = Pattern.compile("<RelTime>([^<]*)</RelTime>", Pattern.CASE_INSENSITIVE)
    private val transportStateRegex = Pattern.compile("<CurrentTransportState>([^<]*)</CurrentTransportState>", Pattern.CASE_INSENSITIVE)
    private val currentVolumeRegex = Pattern.compile("<CurrentVolume>([^<]*)</CurrentVolume>", Pattern.CASE_INSENSITIVE)

    suspend fun setAVTransportUri(
        controlUrl: String,
        streamUrl: String,
        coverUrl: String?,
        song: Song,
        mimeType: String = "audio/mpeg",
    ): Boolean =
        withContext(Dispatchers.IO) {
            val escapedStreamUrl = escapeXml(streamUrl)
            val escapedDidl = escapeXml(buildDidlMetadata(streamUrl, coverUrl, song, mimeType))
            val body =
                """<InstanceID>0</InstanceID><CurrentURI>$escapedStreamUrl</CurrentURI><CurrentURIMetaData>$escapedDidl</CurrentURIMetaData>"""

            sendSoap(controlUrl, SERVICE_AV_TRANSPORT, "SetAVTransportURI", body)
        }

    suspend fun setNextAVTransportUri(
        controlUrl: String,
        streamUrl: String,
        coverUrl: String?,
        song: Song,
        mimeType: String = "audio/mpeg",
    ): Boolean =
        withContext(Dispatchers.IO) {
            val escapedStreamUrl = escapeXml(streamUrl)
            val escapedDidl = escapeXml(buildDidlMetadata(streamUrl, coverUrl, song, mimeType))
            val body =
                """<InstanceID>0</InstanceID><NextURI>$escapedStreamUrl</NextURI><NextURIMetaData>$escapedDidl</NextURIMetaData>"""

            sendSoap(controlUrl, SERVICE_AV_TRANSPORT, "SetNextAVTransportURI", body)
        }

    internal fun buildDidlMetadata(
        streamUrl: String,
        coverUrl: String?,
        song: Song,
        mimeType: String = "audio/mpeg",
    ): String {
        val escapedTitle = escapeXml(song.name)
        val escapedSinger = escapeXml(song.singer)
        val escapedAlbum = escapeXml(song.album)
        val escapedStreamUrl = escapeXml(streamUrl)
        val albumArtTag =
            if (!coverUrl.isNullOrBlank()) {
                val escapedCover = escapeXml(coverUrl)
                """<upnp:albumArtURI dlna:profileID="JPEG_MED">$escapedCover</upnp:albumArtURI>"""
            } else {
                ""
            }

        return buildString {
            append("""<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" """)
            append("""xmlns:dc="http://purl.org/dc/elements/1.1/" """)
            append("""xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/" """)
            append("""xmlns:dlna="urn:schemas-dlna-org:metadata-1-0/">""")
            append("""<item id="1" parentID="0" restricted="1">""")
            append("<dc:title>").append(escapedTitle).append("</dc:title>")
            append("<dc:creator>").append(escapedSinger).append("</dc:creator>")
            append("<upnp:artist>").append(escapedSinger).append("</upnp:artist>")
            append("<upnp:album>").append(escapedAlbum).append("</upnp:album>")
            append("<upnp:class>object.item.audioItem.musicTrack</upnp:class>")
            append(albumArtTag)
            append("""<res protocolInfo="http-get:*:$mimeType:*">""").append(escapedStreamUrl).append("</res>")
            append("</item></DIDL-Lite>")
        }
    }

    suspend fun play(controlUrl: String): Boolean =
        withContext(Dispatchers.IO) {
            val body = "<InstanceID>0</InstanceID><Speed>1</Speed>"
            sendSoap(controlUrl, SERVICE_AV_TRANSPORT, "Play", body)
        }

    suspend fun pause(controlUrl: String): Boolean =
        withContext(Dispatchers.IO) {
            val body = "<InstanceID>0</InstanceID>"
            sendSoap(controlUrl, SERVICE_AV_TRANSPORT, "Pause", body)
        }

    suspend fun stop(controlUrl: String): Boolean =
        withContext(Dispatchers.IO) {
            val body = "<InstanceID>0</InstanceID>"
            sendSoap(controlUrl, SERVICE_AV_TRANSPORT, "Stop", body)
        }

    suspend fun seek(
        controlUrl: String,
        positionMs: Long,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val formatted = formatUpnpTime(positionMs.coerceAtLeast(0L))
            val body = "<InstanceID>0</InstanceID><Unit>REL_TIME</Unit><Target>$formatted</Target>"
            sendSoap(controlUrl, SERVICE_AV_TRANSPORT, "Seek", body)
        }

    suspend fun getPositionInfo(controlUrl: String): DlnaPositionInfo? =
        withContext(Dispatchers.IO) {
            val xml =
                sendSoapForResponse(controlUrl, SERVICE_AV_TRANSPORT, "GetPositionInfo", "<InstanceID>0</InstanceID>")
                    ?: return@withContext null
            parsePositionInfo(xml)
        }

    internal fun parsePositionInfo(xml: String): DlnaPositionInfo {
        val durationMs = parseUpnpTimeMs(extractTag(trackDurationRegex, xml)) ?: 0L
        val positionMs = parseUpnpTimeMs(extractTag(relTimeRegex, xml)) ?: 0L
        val rawTrackUri = extractTag(trackUriRegex, xml)?.trim().orEmpty()
        val trackUri = rawTrackUri.takeIf { it.isNotBlank() && !it.equals("NOT_IMPLEMENTED", ignoreCase = true) }?.let(::unescapeXml)
        return DlnaPositionInfo(
            positionMs = positionMs,
            durationMs = durationMs,
            trackUri = trackUri,
        )
    }

    suspend fun getTransportInfo(controlUrl: String): String? =
        withContext(Dispatchers.IO) {
            val xml =
                sendSoapForResponse(controlUrl, SERVICE_AV_TRANSPORT, "GetTransportInfo", "<InstanceID>0</InstanceID>")
                    ?: return@withContext null
            extractTag(transportStateRegex, xml)?.trim()?.uppercase(Locale.US)?.takeIf { it.isNotBlank() }
        }

    suspend fun getVolume(renderingControlUrl: String): Int? =
        withContext(Dispatchers.IO) {
            val body = "<InstanceID>0</InstanceID><Channel>Master</Channel>"
            val xml =
                sendSoapForResponse(renderingControlUrl, SERVICE_RENDERING_CONTROL, "GetVolume", body)
                    ?: return@withContext null
            extractTag(currentVolumeRegex, xml)?.trim()?.toIntOrNull()?.coerceIn(0, 100)
        }

    suspend fun setVolume(
        renderingControlUrl: String,
        volumePercent: Int,
    ): Boolean =
        withContext(Dispatchers.IO) {
            val clamped = volumePercent.coerceIn(0, 100)
            val body = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$clamped</DesiredVolume>"
            sendSoap(renderingControlUrl, SERVICE_RENDERING_CONTROL, "SetVolume", body)
        }

    private fun sendSoap(
        controlUrl: String,
        serviceType: String,
        action: String,
        innerXml: String,
    ): Boolean = sendSoapForResponse(controlUrl, serviceType, action, innerXml) != null

    private fun sendSoapForResponse(
        controlUrl: String,
        serviceType: String,
        action: String,
        innerXml: String,
    ): String? {
        val envelope =
            """<?xml version="1.0" encoding="utf-8"?><s:Envelope s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/" xmlns:s="http://schemas.xmlsoap.org/soap/envelope/"><s:Body><u:$action xmlns:u="$serviceType">$innerXml</u:$action></s:Body></s:Envelope>"""

        val requestBody = envelope.toRequestBody("text/xml; charset=utf-8".toMediaType())
        val request =
            Request
                .Builder()
                .url(controlUrl)
                .addHeader("SOAPAction", "\"$serviceType#$action\"")
                .addHeader("User-Agent", "DLNADOC/1.50")
                .post(requestBody)
                .build()

        return try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    Log.d("DlnaSoapClient", "SOAP $action HTTP ${response.code}")
                    return null
                }
                response.body?.string().orEmpty()
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w("DlnaSoapClient", "SOAP $action failed", e)
            null
        }
    }

    private fun extractTag(
        pattern: Pattern,
        xml: String,
    ): String? {
        val matcher = pattern.matcher(xml)
        return if (matcher.find()) matcher.group(1) else null
    }

    internal fun formatUpnpTime(ms: Long): String {
        val totalSeconds = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSeconds / 3600L
        val minutes = (totalSeconds % 3600L) / 60L
        val seconds = totalSeconds % 60L
        return String.format(Locale.US, "%02d:%02d:%02d", hours, minutes, seconds)
    }

    internal fun parseUpnpTimeMs(raw: String?): Long? {
        val trimmed = raw?.trim()?.substringBefore('.') ?: return null
        if (trimmed.isBlank() || trimmed.equals("NOT_IMPLEMENTED", ignoreCase = true)) return null
        val parts = trimmed.split(":")
        if (parts.size != 3) return null
        val h = parts[0].toLongOrNull() ?: return null
        val m = parts[1].toLongOrNull() ?: return null
        val s = parts[2].toLongOrNull() ?: return null
        return ((h * 3600L) + (m * 60L) + s) * 1000L
    }

    private fun escapeXml(str: String): String =
        str
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
            .replace("'", "&apos;")

    internal fun unescapeXml(str: String): String =
        str
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
}
