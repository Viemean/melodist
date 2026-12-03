package org.melodist.core.connect.dlna

import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 从 UPnP `DIDL-Lite` 元数据中提取的媒体信息。
 */
data class DlnaMediaMetadata(
    val title: String,
    val artist: String,
    val album: String,
    val coverUrl: String?,
    val durationMs: Long,
    val mimeType: String?,
    val protocolInfo: String?,
    val hasExplicitMetadata: Boolean = false,
    val upnpClass: String? = null,
)

/**
 * DIDL-Lite 元数据解析器，处理 XML 转义与缺省字段回退。
 */
object DlnaDidlParser {
    private val UNESCAPED_AMP_REGEX = Regex("&(?!amp;|lt;|gt;|quot;|apos;|#\\d+;|#x[0-9a-fA-F]+;)")

    fun parse(
        rawMetaData: String?,
        streamUrl: String,
    ): DlnaMediaMetadata {
        val fallbackTitle = extractFallbackTitle(streamUrl)
        val trimmed = rawMetaData?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals("NOT_IMPLEMENTED", ignoreCase = true)) {
            return DlnaMediaMetadata(
                title = fallbackTitle,
                artist = "",
                album = "",
                coverUrl = null,
                durationMs = 0L,
                mimeType = null,
                protocolInfo = null,
            )
        }

        val normalizedXml = normalizeDidlXml(trimmed)
        return runCatching {
            parseXml(normalizedXml, fallbackTitle)
        }.getOrElse {
            DlnaMediaMetadata(
                title = fallbackTitle,
                artist = "",
                album = "",
                coverUrl = null,
                durationMs = 0L,
                mimeType = null,
                protocolInfo = null,
            )
        }
    }

    internal fun normalizeDidlXml(raw: String): String {
        var current = raw.trim()
        // 部分 DMC 会将 DIDL-Lite 作为文本节点二次转义后传入
        if (!current.startsWith("<") && current.contains("&lt;")) {
            current = unescapeXmlEntities(current)
        }
        return current.replace(UNESCAPED_AMP_REGEX, "&amp;")
    }

    private fun parseXml(
        xmlText: String,
        fallbackTitle: String,
    ): DlnaMediaMetadata {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
            }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xmlText)))

        var title = ""
        var creator = ""
        var artist = ""
        var album = ""
        var coverUrl: String? = null
        var durationMs = 0L
        var mimeType: String? = null
        var protocolInfo: String? = null
        var upnpClass: String? = null

        val allNodes = doc.getElementsByTagName("*")
        for (i in 0 until allNodes.length) {
            val node = allNodes.item(i)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            val elem = node as Element
            when (localTagName(elem.tagName)) {
                "title" -> {
                    if (title.isBlank()) title = elem.textContent.orEmpty().trim()
                }

                "creator" -> {
                    if (creator.isBlank()) creator = elem.textContent.orEmpty().trim()
                }

                "artist" -> {
                    if (artist.isBlank()) artist = elem.textContent.orEmpty().trim()
                }

                "album" -> {
                    if (album.isBlank()) album = elem.textContent.orEmpty().trim()
                }

                "class" -> {
                    if (upnpClass.isNullOrBlank()) {
                        upnpClass =
                            elem.textContent
                                .orEmpty()
                                .trim()
                                .ifBlank { null }
                    }
                }

                "albumArtURI" -> {
                    if (coverUrl.isNullOrBlank()) {
                        coverUrl =
                            elem.textContent
                                .orEmpty()
                                .trim()
                                .ifBlank { null }
                    }
                }

                "res" -> {
                    val proto = elem.getAttribute("protocolInfo")
                    if (proto.isNotBlank() && protocolInfo == null) {
                        protocolInfo = proto
                        mimeType = extractMimeFromProtocolInfo(proto)
                    }
                    val durAttr = elem.getAttribute("duration")
                    if (durAttr.isNotBlank() && durationMs <= 0L) {
                        durationMs = DlnaTimeUtils.parseDurationMs(durAttr)
                    }
                }
            }
        }

        val hasExplicit = title.isNotBlank() || artist.isNotBlank() || creator.isNotBlank()
        return DlnaMediaMetadata(
            title = title.ifBlank { fallbackTitle },
            artist = artist.ifBlank { creator },
            album = album,
            coverUrl = coverUrl,
            durationMs = durationMs,
            mimeType = mimeType,
            protocolInfo = protocolInfo,
            hasExplicitMetadata = hasExplicit,
            upnpClass = upnpClass,
        )
    }

    fun inferMimeFromUrl(
        streamUrl: String,
        upnpClass: String? = null,
    ): String? {
        if (streamUrl.isBlank()) return null
        val path = runCatching { URI(streamUrl).path.orEmpty() }.getOrDefault(streamUrl)
        val ext = path.substringAfterLast('/', "").substringAfterLast('.', "").lowercase()
        val isExplicitAudio = upnpClass?.contains("audioItem", ignoreCase = true) == true
        return MIME_BY_EXTENSION[ext]
            ?: if (ext == "mp4") {
                if (isExplicitAudio) "audio/mp4" else "video/mp4"
            } else {
                null
            }
    }

    private val MIME_BY_EXTENSION =
        mapOf(
            "mp3" to "audio/mpeg",
            "flac" to "audio/flac",
            "wav" to "audio/wav",
            "m4a" to "audio/mp4",
            "aac" to "audio/aac",
            "ogg" to "audio/ogg",
            "opus" to "audio/opus",
            "dsf" to "audio/dsd",
            "dff" to "audio/dsd",
            "dsd" to "audio/dsd",
            "ac3" to "audio/ac3",
            "eac3" to "audio/eac3",
            "dts" to "audio/vnd.dts",
            "wma" to "audio/x-ms-wma",
            "ape" to "audio/ape",
            "mkv" to "video/x-matroska",
            "avi" to "video/x-msvideo",
            "mov" to "video/quicktime",
            "wmv" to "video/x-ms-wmv",
            "flv" to "video/x-flv",
            "webm" to "video/webm",
            "ts" to "video/mp2t",
            "m2ts" to "video/mp2t",
            "m4v" to "video/x-m4v",
            "3gp" to "video/3gpp",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "png" to "image/png",
            "webp" to "image/webp",
            "gif" to "image/gif",
            "bmp" to "image/bmp",
        )

    internal fun extractMimeFromProtocolInfo(protocolInfo: String): String? {
        val parts = protocolInfo.split(':')
        if (parts.size < 3) return null
        return parts[2].trim().takeIf { it.isNotEmpty() && it != "*" }
    }

    internal fun extractFallbackTitle(streamUrl: String): String =
        runCatching {
            val path = URI(streamUrl).path.orEmpty()
            val lastSegment = path.substringAfterLast('/').substringBefore('?')
            val decoded = URLDecoder.decode(lastSegment, "UTF-8")
            decoded.substringBeforeLast('.').ifBlank { "DLNA 投屏音频" }
        }.getOrDefault("DLNA 投屏音频")

    private fun localTagName(rawName: String?): String = rawName?.substringAfter(':').orEmpty()

    private fun unescapeXmlEntities(input: String): String =
        input
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&amp;", "&")
}
