package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.melodist.model.LyricLine
import java.util.Base64

/*
 * 歌词领域扩展：双语歌词拉取、传统降级接口与时间戳对齐纠偏
 */

/**
 * 获取歌曲双语同步歌词
 */
suspend fun MusicApiService.getLyrics(
    songMid: String,
    songId: Long = 0L,
    songName: String = "",
    singer: String = "",
): List<LyricLine> =
    withContext(Dispatchers.IO) {
        if (songMid.isBlank() && songId <= 0L && songName.isBlank()) return@withContext emptyList()
        var rawLyric = ""
        var rawTrans = ""
        var rawRoma = ""

        if (songMid.isNotBlank() || songId > 0L) {
            val payload =
                """
                {"comm":{"ct":24,"cv":0},"playLyricInfo":{"module":"music.musichallSong.PlayLyricInfo","method":"GetPlayLyricInfo","param":{"songMID":"$songMid","songID":$songId,"qrc":1,"trans":1,"roma":1,"isHQ":1,"crypt":1}}}
                """.trimIndent()

            try {
                val respJson = postGateway(payload)
                val root = Json.parseToJsonElement(respJson).jsonObject
                val playLyricInfo = root["playLyricInfo"]?.jsonObject
                val code = playLyricInfo?.get("code")?.jsonPrimitive?.intOrNull ?: 0
                if (code == 0) {
                    val data = playLyricInfo?.get("data")?.jsonObject
                    val lyricField = data?.get("lyric")?.jsonPrimitive?.contentOrNull
                    val transField = data?.get("trans")?.jsonPrimitive?.contentOrNull
                    val romaField = data?.get("roma")?.jsonPrimitive?.contentOrNull

                    fun isHexCipher(s: String) = s.length > 100 && s.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }

                    if (!lyricField.isNullOrBlank()) {
                        rawLyric =
                            if (isHexCipher(lyricField)) {
                                QrcDecoder.decodeQrc(lyricField)
                            } else {
                                decodeBase64(lyricField)
                            }
                    }

                    if (!transField.isNullOrBlank()) {
                        rawTrans =
                            if (isHexCipher(transField)) {
                                QrcDecoder.decodeQrc(transField)
                            } else {
                                decodeBase64(transField).ifBlank { transField }
                            }
                    }

                    if (!romaField.isNullOrBlank()) {
                        rawRoma =
                            if (isHexCipher(romaField)) {
                                QrcDecoder.decodeQrc(romaField)
                            } else {
                                decodeBase64(romaField).ifBlank { romaField }
                            }
                    }
                }

                // 若主网关返回空，尝试传统歌词接口降级拉取
                if (rawLyric.isBlank() && songMid.isNotBlank()) {
                    val fallback = fetchLegacyLyric(songMid)
                    if (fallback.first.isNotBlank()) {
                        rawLyric = fallback.first
                        if (rawTrans.isBlank()) {
                            rawTrans = fallback.second
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                try {
                    if (songMid.isNotBlank()) {
                        val fallback = fetchLegacyLyric(songMid)
                        if (fallback.first.isNotBlank()) {
                            rawLyric = fallback.first
                            rawTrans = fallback.second
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    ApiLogger.w("MusicApiLyric", "fetchLegacyLyric fallback failed: songMid=$songMid", e)
                }
            }
        }

        // 仅对未提供明确 songMid/songId 的非在线曲目，在无歌词时尝试通过歌名与歌手检索匹配
        val isOnlineTrack = songMid.isNotBlank() || songId > 0L
        if (!isOnlineTrack && rawLyric.isBlank() && songName.isNotBlank()) {
            try {
                val cleanTitle = songName.replace(Regex("""\s*[\(\[（【].*?[\)\]）】]"""), "").trim().ifBlank { songName.trim() }
                val cleanSinger =
                    singer
                        .substringBefore('/')
                        .substringBefore('&')
                        .substringBefore(',')
                        .trim()
                val queries = mutableListOf<String>()
                if (cleanSinger.isNotBlank() && cleanSinger != "未知歌手" && cleanSinger != "Unknown") {
                    queries.add("$cleanTitle $cleanSinger")
                }
                queries.add(cleanTitle)

                for (q in queries) {
                    val candidates = search(q, page = 1, pageSize = 5)
                    for (cand in candidates) {
                        if (cand.songMid == songMid && songMid.isNotBlank()) continue
                        val candClean = cand.name.replace(Regex("""\s*[\(\[（【].*?[\)\]）】]"""), "").trim()
                        val isTitleMatch =
                            candClean.equals(cleanTitle, ignoreCase = true) ||
                                cand.name.contains(cleanTitle, ignoreCase = true) ||
                                cleanTitle.contains(candClean, ignoreCase = true)
                        if (!isTitleMatch) continue

                        val candLyrics = getLyrics(cand.songMid, cand.songId)
                        if (candLyrics.isNotEmpty()) {
                            return@withContext candLyrics
                        }
                    }
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ApiLogger.w("MusicApiLyric", "fetchAlternativeLyric failed", e)
            }
        }

        if (rawLyric.isNotBlank()) {
            LyricParser.parseMergedLyrics(rawLyric, rawTrans, rawRoma)
        } else {
            emptyList()
        }
    }

private suspend fun MusicApiService.fetchLegacyLyric(songMid: String): Pair<String, String> =
    withContext(Dispatchers.IO) {
        val url =
            "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=$songMid&g_tk=5381&loginUin=0&hostUin=0&format=json&inCharset=utf8&outCharset=utf8&notice=0&platform=yqq.json&needNewCode=0"
        try {
            val resp = getUrl(url)
            val root = Json.parseToJsonElement(resp).jsonObject
            val rawLyric = decodeBase64(root["lyric"]?.jsonPrimitive?.contentOrNull)
            val rawTrans = decodeBase64(root["trans"]?.jsonPrimitive?.contentOrNull)
            Pair(rawLyric, rawTrans)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Pair("", "")
        }
    }

private fun decodeBase64(source: String?): String {
    if (source.isNullOrBlank()) return ""
    val clean = source.replace("\r", "").replace("\n", "").trim()
    if (clean.isEmpty()) return ""
    return try {
        val bytes =
            try {
                Base64.getDecoder().decode(clean)
            } catch (_: Exception) {
                Base64.getMimeDecoder().decode(clean)
            }
        String(bytes, Charsets.UTF_8)
    } catch (_: Exception) {
        ""
    }
}
