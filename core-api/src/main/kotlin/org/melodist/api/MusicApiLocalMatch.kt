package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.melodist.model.Artist
import org.melodist.model.Song
import java.io.ByteArrayInputStream
import java.util.Base64
import java.util.zip.InflaterInputStream

private const val LOCAL_MATCH_URL = "https://c6.y.qq.com/lyric/fcgi-bin/fcg_local_match_new"
private const val LOCAL_MATCH_CID = 205361338
private const val LOCAL_MATCH_HEADER_SIZE = 5

data class LocalMatchQuery(
    val keyId: Int,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val durationSeconds: Int = 0,
    val fileName: String = "",
    val filePath: String = "",
)

/**
 * 批量通过歌名、歌手、专辑、时长与文件名免解码匹配在线曲库元数据（CID=205361338）。
 */
suspend fun MusicApiService.matchLocalSongs(queries: List<LocalMatchQuery>): Map<Int, Song> =
    withContext(Dispatchers.IO) {
        if (queries.isEmpty()) return@withContext emptyMap()

        val xmlBody = buildLocalMatchRequestXml(queries)
        val request =
            Request
                .Builder()
                .url(LOCAL_MATCH_URL)
                .post(xmlBody.toRequestBody("application/xml; charset=utf-8".toMediaType()))
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) QQMusic/13020508")
                .build()

        try {
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    ApiLogger.w("MusicApiLocalMatch", "matchLocalSongs HTTP ${response.code}")
                    return@withContext emptyMap()
                }
                val rawBytes = response.body.bytes()
                val jsonText = decodeLocalMatchResponseBytes(rawBytes)
                if (jsonText.isBlank()) return@withContext emptyMap()
                parseLocalMatchResponse(jsonText)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiLocalMatch", "matchLocalSongs failed: ${e.message}")
            emptyMap()
        }
    }

/**
 * 单曲本地元数据精准匹配快捷方法。
 */
suspend fun MusicApiService.matchLocalSong(query: LocalMatchQuery): Song? = matchLocalSongs(listOf(query))[query.keyId]

internal fun buildLocalMatchRequestXml(queries: List<LocalMatchQuery>): String {
    val encoder = Base64.getEncoder()

    fun b64(value: String): String =
        if (value.isEmpty()) {
            ""
        } else {
            encoder.encodeToString(value.toByteArray(Charsets.UTF_8))
        }

    return buildString {
        append("<?xml version=\"1.0\" encoding=\"utf-8\"?>")
        append("<root>")
        append("<cid>").append(LOCAL_MATCH_CID).append("</cid>")
        append("<ct>11</ct><cv>13020508</cv><v>13020508</v>")
        queries.forEach { q ->
            append("<item>")
            append("<duration>").append(q.durationSeconds.coerceAtLeast(0)).append("</duration>")
            append("<keyid>").append(q.keyId).append("</keyid>")
            append("<song>").append(b64(q.title)).append("</song>")
            append("<singer>").append(b64(q.artist)).append("</singer>")
            append("<album>").append(b64(q.album)).append("</album>")
            append("<filename>").append(b64(q.fileName)).append("</filename>")
            append("<filepath>").append(b64(q.filePath)).append("</filepath>")
            append("</item>")
        }
        append("</root>")
    }
}

internal fun decodeLocalMatchResponseBytes(raw: ByteArray): String {
    if (raw.isEmpty()) return ""
    // 响应通常为 5 字节固定头 + zlib 压缩 JSON；若首字节为 '{' 则直接按纯文本解码
    if (raw[0] == '{'.code.toByte()) {
        return raw.toString(Charsets.UTF_8)
    }
    val offset =
        if (raw.size > LOCAL_MATCH_HEADER_SIZE && raw[LOCAL_MATCH_HEADER_SIZE] == 0x78.toByte()) {
            LOCAL_MATCH_HEADER_SIZE
        } else if (raw[0] == 0x78.toByte()) {
            0
        } else {
            return raw.toString(Charsets.UTF_8)
        }
    val maxDecompressedBytes = 10 * 1024 * 1024
    return InflaterInputStream(ByteArrayInputStream(raw, offset, raw.size - offset)).use { stream ->
        val out = java.io.ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val read = stream.read(buf)
            if (read <= 0) break
            total += read
            if (total > maxDecompressedBytes) {
                ApiLogger.w("MusicApiLocalMatch", "Decompressed payload exceeds limit ($maxDecompressedBytes bytes)")
                return ""
            }
            out.write(buf, 0, read)
        }
        out.toString(Charsets.UTF_8.name())
    }
}

internal fun parseLocalMatchResponse(jsonText: String): Map<Int, Song> {
    val root = Json.parseToJsonElement(jsonText).jsonObject
    val code = root["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return emptyMap()

    val dataArr = root["data"] as? JsonArray ?: return emptyMap()
    val resultMap = LinkedHashMap<Int, Song>(dataArr.size)

    for (elem in dataArr) {
        val itemObj = elem as? JsonObject ?: continue
        val itemResult = itemObj["result"]?.jsonPrimitive?.intOrNull ?: -1
        if (itemResult != 0) continue

        val keyId = itemObj["keyid"]?.jsonPrimitive?.intOrNull ?: continue
        val info = itemObj["songinfo"] as? JsonObject ?: continue
        val songMid = info["mid"]?.jsonPrimitive?.contentOrNull.orEmpty()
        if (songMid.isBlank()) continue

        val songId = info["id"]?.jsonPrimitive?.longOrNull ?: 0L
        val name =
            info["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
                ?: info["title"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val duration = info["interval"]?.jsonPrimitive?.intOrNull ?: 0

        val singers =
            (info["singer"] as? JsonArray)
                ?.mapNotNull { sElem ->
                    val sObj = sElem as? JsonObject ?: return@mapNotNull null
                    val sName = sObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (sName.isBlank()) return@mapNotNull null
                    Artist(
                        id = sObj["id"]?.jsonPrimitive?.longOrNull ?: 0L,
                        mid = sObj["mid"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        name = sName,
                    )
                }.orEmpty()
        val singerText = singers.joinToString(" / ") { it.name }

        val albumObj = info["album"] as? JsonObject
        val albumName =
            albumObj
                ?.get("name")
                ?.jsonPrimitive
                ?.contentOrNull
                .orEmpty()
        val albumMid =
            albumObj
                ?.get("mid")
                ?.jsonPrimitive
                ?.contentOrNull
                .orEmpty()
        val albumId = albumObj?.get("id")?.jsonPrimitive?.longOrNull ?: 0L
        val fileObj = info["file"] as? JsonObject
        val mediaMid =
            fileObj
                ?.get("media_mid")
                ?.jsonPrimitive
                ?.contentOrNull
                .orEmpty()
        val mvVid = extractOfficialMvVid(info["mv"] as? JsonObject)
        val coverUrl =
            if (albumMid.isNotBlank()) {
                "https://y.gtimg.cn/music/photo_new/T002R500x500M000$albumMid.jpg"
            } else {
                ""
            }

        resultMap[keyId] =
            Song(
                songId = songId,
                songMid = songMid,
                name = name,
                singer = singerText,
                album = albumName,
                albumMid = albumMid,
                albumId = albumId,
                durationSeconds = duration,
                coverUrl = coverUrl,
                mediaMid = mediaMid,
                singerList = singers,
                mvVid = mvVid,
            )
    }

    return resultMap
}
