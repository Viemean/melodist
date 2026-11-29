package org.melodist.core.connect.mcp

import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.addSongToFavorite
import org.melodist.api.deleteSongFromFavorite
import org.melodist.api.getDailyRecommendDetail
import org.melodist.api.getFavoriteSongsDetail
import org.melodist.api.getGuessRecommendSongs
import org.melodist.api.getListeningRecordReport
import org.melodist.api.getLyrics
import org.melodist.api.getMillionRecommendDetail
import org.melodist.api.getSongDiary
import org.melodist.api.getSongListenRecords
import org.melodist.api.resolveSongId
import org.melodist.api.search
import org.melodist.api.searchAlbums
import org.melodist.api.searchArtists
import org.melodist.api.searchPlaylists
import org.melodist.model.ListeningReportPeriod
import org.melodist.model.Song
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

internal class McpToolHandlers(
    private val playbackHandler: McpPlaybackHandler,
    private val isDeleteAllowedProvider: () -> Boolean,
    private val getCurrentPlayingMid: () -> String?,
    private val json: Json,
) {
    private fun textResult(text: String): McpToolResult = McpToolResult(content = listOf(McpContent(text = text)))

    private fun errorResult(text: String): McpToolResult = McpToolResult(content = listOf(McpContent(text = text)), isError = true)

    suspend fun execute(
        name: String,
        args: JsonObject,
    ): McpToolResult =
        try {
            when (name) {
                "search_music" -> handleSearchMusic(args)
                "get_lyrics" -> handleGetLyrics(args)
                "set_favorite" -> handleSetFavorite(args)
                "play" -> handlePlay(args)
                "control_playback" -> handleControlPlayback(args)
                "get_playback_status" -> handleGetPlaybackStatus()
                "get_playback_queue" -> handleGetPlaybackQueue(args)
                "get_recommendations" -> handleGetRecommendations(args)
                "get_playback_history" -> handleGetPlaybackHistory(args)
                "get_listening_report" -> handleGetListeningReport(args)
                "get_song_memory" -> handleGetSongMemory(args)
                else -> errorResult("Unknown tool: $name")
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error executing tool: $name", e)
            errorResult("Execution error in $name: ${e.message}")
        }

    private suspend fun handleSearchMusic(args: JsonObject): McpToolResult {
        val query = args["query"]?.jsonPrimitive?.content.orEmpty()
        if (query.isBlank()) {
            return errorResult("Parameter 'query' cannot be empty")
        }
        val type = args["type"]?.jsonPrimitive?.content?.lowercase() ?: "song"
        val page = args["page"]?.jsonPrimitive?.intOrNull ?: 1
        val pageSize = (args["pageSize"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 50)

        val api = MusicApiService()
        return when (type) {
            "playlist" -> {
                val playlists = api.searchPlaylists(query, page, pageSize)
                val array =
                    buildJsonArray {
                        playlists.forEach { pl ->
                            add(
                                buildJsonObject {
                                    put("id", pl.tid)
                                    put("title", pl.name)
                                    put("creator", pl.creator)
                                    put("songCount", pl.songCount)
                                    put("coverUrl", pl.picUrl)
                                },
                            )
                        }
                    }
                textResult(json.encodeToString(array))
            }

            "album" -> {
                val albums = api.searchAlbums(query, page, pageSize)
                val array =
                    buildJsonArray {
                        albums.forEach { alb ->
                            add(
                                buildJsonObject {
                                    put("albumMid", alb.mid)
                                    put("title", alb.title)
                                    put("singer", alb.artist)
                                    put("songCount", alb.songCount)
                                    put("publishDate", alb.pubTime.toString())
                                    put("coverUrl", alb.coverUrl)
                                },
                            )
                        }
                    }
                textResult(json.encodeToString(array))
            }

            "singer", "artist" -> {
                val artists = api.searchArtists(query, page, pageSize)
                val array =
                    buildJsonArray {
                        artists.forEach { art ->
                            add(
                                buildJsonObject {
                                    put("singerMid", art.mid)
                                    put("name", art.name)
                                    put("songCount", art.songCount)
                                    put("albumCount", art.albumCount)
                                    put("avatarUrl", art.avatarUrl)
                                },
                            )
                        }
                    }
                textResult(json.encodeToString(array))
            }

            else -> {
                val songs = api.search(query, page, pageSize)
                val array =
                    buildJsonArray {
                        songs.forEach { s ->
                            add(
                                buildJsonObject {
                                    put("songMid", s.songMid)
                                    put("songId", s.songId)
                                    put("title", s.name)
                                    put("singer", s.singer)
                                    put("album", s.album)
                                    put("durationSeconds", s.durationSeconds)
                                    put("coverUrl", s.coverUrl)
                                },
                            )
                        }
                    }
                textResult(json.encodeToString(array))
            }
        }
    }

    private suspend fun handleGetLyrics(args: JsonObject): McpToolResult {
        val midArg = args["songMid"]?.jsonPrimitive?.content
        val songMid = if (midArg.isNullOrBlank()) getCurrentPlayingMid() else midArg

        if (songMid.isNullOrBlank()) {
            return errorResult("No song specified and no song is currently playing")
        }

        val lines = MusicApiService().getLyrics(songMid = songMid)
        if (lines.isEmpty()) {
            return textResult("No lyrics found for songMid: $songMid")
        }

        val type = args["type"]?.jsonPrimitive?.content?.lowercase() ?: "original"

        if (type == "translation" && lines.all { it.transText.isNullOrBlank() }) {
            return textResult("No translated lyrics available for songMid: $songMid")
        }

        val hasTranslation = lines.any { !it.transText.isNullOrBlank() }

        val formattedText =
            buildString {
                lines.forEach { line ->
                    val min = (line.timestampMs / 1000) / 60
                    val sec = (line.timestampMs / 1000) % 60
                    val ms = (line.timestampMs % 1000) / 10
                    val timeTag = String.format("[%02d:%02d.%02d]", min, sec, ms)
                    when (type) {
                        "translation" -> {
                            val trans = line.transText
                            if (!trans.isNullOrBlank()) {
                                append(timeTag).append(" ").append(trans).append("\n")
                            }
                        }

                        "both" -> {
                            append(timeTag).append(" ").append(line.text)
                            if (!line.transText.isNullOrBlank()) {
                                append(" (").append(line.transText).append(")")
                            }
                            append("\n")
                        }

                        else -> {
                            append(timeTag).append(" ").append(line.text).append("\n")
                        }
                    }
                }
                if (type != "both" && type != "translation" && hasTranslation) {
                    append("\n[提示：本曲含中文翻译，传入 type=\"translation\" 仅获取翻译，或 \"both\" 获取对照]\n")
                }
            }.trimEnd()

        return textResult(formattedText)
    }

    private suspend fun handleSetFavorite(args: JsonObject): McpToolResult {
        val favorite =
            args["favorite"]?.jsonPrimitive?.booleanOrNull
                ?: return errorResult("Parameter 'favorite' (boolean) is required")

        val midArg = args["songMid"]?.jsonPrimitive?.content
        val songMid = if (midArg.isNullOrBlank()) getCurrentPlayingMid() else midArg

        if (songMid.isNullOrBlank()) {
            return errorResult("No song specified and no song is currently playing")
        }

        if (!favorite && !isDeleteAllowedProvider()) {
            return errorResult(
                "Permission denied: '允许 AI 删除内容' 门禁开关未启用，无法取消收藏。请在 Melodist 设置中开启该权限后再试。",
            )
        }

        val api = MusicApiService()
        val resolvedId = api.resolveSongId(songMid)
        val success =
            if (favorite) {
                api.addSongToFavorite(resolvedId, songMid)
            } else {
                api.deleteSongFromFavorite(resolvedId, songMid)
            }

        return if (success) {
            val actionText = if (favorite) "收藏成功" else "已取消收藏"
            textResult("歌曲 ($songMid) $actionText")
        } else {
            errorResult("操作失败，可能需要登录或网络异常")
        }
    }

    private suspend fun handlePlay(args: JsonObject): McpToolResult {
        val rawTarget = args["target"]?.jsonPrimitive?.content?.lowercase()
        val target =
            when (rawTarget) {
                "favorite", "fav", "like" -> "favorites"
                else -> rawTarget
            } ?: return errorResult("Parameter 'target' is required")
        val id = args["id"]?.jsonPrimitive?.content ?: ""

        if (target in listOf("song", "playlist") && id.isBlank()) {
            return errorResult("Parameter 'id' is required when target is '$target'")
        }

        val result = playbackHandler.play(target, id)
        return if (result.isSuccess) {
            textResult(result.getOrNull() ?: "Playback initiated")
        } else {
            errorResult("Failed to play $target: ${result.exceptionOrNull()?.message}")
        }
    }

    private suspend fun handleGetRecommendations(args: JsonObject): McpToolResult {
        val rawCategory = args["category"]?.jsonPrimitive?.content?.lowercase()
        val category =
            when (rawCategory) {
                "favorite", "fav", "like" -> "favorites"
                else -> rawCategory
            } ?: return errorResult("Parameter 'category' is required")
        val page = args["page"]?.jsonPrimitive?.intOrNull ?: 1
        val pageSize = (args["pageSize"]?.jsonPrimitive?.intOrNull ?: 20).coerceIn(1, 50)

        if (!UserSession.isLoggedIn) {
            return errorResult("User is not logged in to Melodist. Please login in the app first.")
        }

        val api = MusicApiService()
        var description: String? = null
        var totalCount: Int? = null
        val songs: List<Song> =
            try {
                when (category) {
                    "daily" -> {
                        val detail = api.getDailyRecommendDetail()
                        description = detail.description
                        detail.songs
                    }

                    "guess" -> {
                        api.getGuessRecommendSongs(count = pageSize)
                    }

                    "million" -> {
                        val detail = api.getMillionRecommendDetail()
                        description = detail.title
                        detail.songs
                    }

                    "favorites" -> {
                        val favDetail = api.getFavoriteSongsDetail(page = page, pageSize = pageSize)
                        totalCount = favDetail.total
                        favDetail.songs
                    }

                    else -> {
                        return errorResult(
                            "Unsupported recommendation category: $category. " +
                                "Expected 'daily', 'guess', 'million', or 'favorites'",
                        )
                    }
                }
            } catch (e: Exception) {
                return errorResult("Failed to fetch $category recommendations: ${e.message}")
            }

        val songsJson =
            buildJsonArray {
                songs.forEach { s ->
                    add(
                        buildJsonObject {
                            put("songMid", s.songMid)
                            put("songId", s.songId)
                            put("title", s.name)
                            put("singer", s.singer)
                            put("album", s.album)
                            put("durationSeconds", s.durationSeconds)
                            put("coverUrl", s.coverUrl)
                        },
                    )
                }
            }

        val resultJson =
            buildJsonObject {
                put("category", category)
                if (totalCount != null) {
                    put("totalCount", totalCount)
                }
                if (!description.isNullOrBlank()) {
                    put("description", description)
                }
                put("count", songs.size)
                put("songs", songsJson)
            }

        return textResult(json.encodeToString(resultJson))
    }

    private suspend fun handleGetPlaybackHistory(args: JsonObject): McpToolResult {
        val type = args["type"]?.jsonPrimitive?.content?.lowercase() ?: "song"
        val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 20
        val result = playbackHandler.getPlaybackHistory(type, limit)
        return if (result.isSuccess) {
            val array = result.getOrNull() ?: buildJsonArray {}
            textResult(json.encodeToString(array))
        } else {
            errorResult("Failed to get playback history: ${result.exceptionOrNull()?.message}")
        }
    }

    private suspend fun handleGetListeningReport(args: JsonObject): McpToolResult {
        if (!UserSession.isLoggedIn) {
            return errorResult("User is not logged in to Melodist. Please login in the app first.")
        }

        val periodStr = args["period"]?.jsonPrimitive?.content?.lowercase() ?: "day"
        val date = args["date"]?.jsonPrimitive?.content
        val period =
            when (periodStr) {
                "day" -> ListeningReportPeriod.Day
                "week" -> ListeningReportPeriod.Week
                "month" -> ListeningReportPeriod.Month
                "year" -> ListeningReportPeriod.Year
                else -> ListeningReportPeriod.Day
            }

        return try {
            val report = MusicApiService().getListeningRecordReport(period, date)
            val metricFocus =
                when (report.period) {
                    ListeningReportPeriod.Day, ListeningReportPeriod.Week -> "duration"
                    ListeningReportPeriod.Month -> "song_count"
                    ListeningReportPeriod.Year -> "both"
                }
            val metricNote =
                when (report.period) {
                    ListeningReportPeriod.Day -> {
                        "日度报告官方统计重心为听歌时长（listenTimeMinutes），总首数未单独统计（为 0），单曲收听频次请参阅 rankSongs。"
                    }

                    ListeningReportPeriod.Week -> {
                        "周度报告官方统计重心为日均时长（listenTimeMinutes），总首数未单独统计（为 0），单曲收听频次请参阅 rankSongs。"
                    }

                    ListeningReportPeriod.Month -> {
                        "月度报告官方统计重心为总首数（listenSongCount），官方接口未单独统计累计总时长（为 0）。"
                    }

                    ListeningReportPeriod.Year -> {
                        "年度报告包含累计时长与累计首数宏观盘点。"
                    }
                }
            val resultObj =
                buildJsonObject {
                    put("period", report.period.label)
                    put("dateKey", report.dateKey)
                    put("title", report.title)
                    put("metricFocus", metricFocus)
                    put("metricNote", metricNote)
                    put("listenTimeMinutes", report.listenTimeSec / 60)
                    put("listenTimeSec", report.listenTimeSec)
                    put("listenSongCount", report.listenCnt)
                    put("activeHour", report.activeHour)
                    put("beatPercentage", (report.percent * 100).toInt())
                    put(
                        "topSingers",
                        buildJsonArray {
                            report.topSingers.forEach { s ->
                                add(
                                    buildJsonObject {
                                        put("rank", s.rank)
                                        put("singerName", s.singerName)
                                        put("listenTimeMinutes", s.listenTimeSec / 60)
                                        put("coverUrl", s.singerCoverUrl)
                                    },
                                )
                            }
                        },
                    )
                    put(
                        "rankSongs",
                        buildJsonArray {
                            report.rankSongs.forEach { r ->
                                add(
                                    buildJsonObject {
                                        put("rank", r.rankNo)
                                        put("title", r.song.name)
                                        put("singer", r.song.singer)
                                        put("songMid", r.song.songMid)
                                        put("listenCount", r.listenCnt)
                                    },
                                )
                            }
                        },
                    )
                    put(
                        "highlights",
                        buildJsonArray {
                            report.highlights.forEach { h ->
                                add(
                                    buildJsonObject {
                                        put("title", h.title)
                                        put("subtitle", h.subtitle)
                                        put("tips", h.tips)
                                        put("repeatCount", h.repeatCnt)
                                    },
                                )
                            }
                        },
                    )
                    report.textBlock?.let { tb ->
                        put("musicalTasteDescription", tb.text)
                    }
                    put(
                        "availableDates",
                        buildJsonArray {
                            report.availableDates.take(15).forEach { add(JsonPrimitive(it)) }
                        },
                    )
                }
            textResult(json.encodeToString(resultObj))
        } catch (e: Exception) {
            errorResult("Failed to fetch listening report: ${e.message}")
        }
    }

    private suspend fun handleGetSongMemory(args: JsonObject): McpToolResult {
        val midArg = args["songMid"]?.jsonPrimitive?.content
        val songMid = if (midArg.isNullOrBlank()) getCurrentPlayingMid() else midArg

        if (songMid.isNullOrBlank()) {
            return errorResult("No song specified and no song is currently playing")
        }

        if (!UserSession.isLoggedIn) {
            return errorResult("User not logged in")
        }

        val includeRecords = args["includeRecords"]?.jsonPrimitive?.booleanOrNull ?: false

        return try {
            val diary = MusicApiService().getSongDiary(songMid)
            if (diary == null) {
                return textResult("No memory diary data found for songMid: $songMid")
            }

            val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

            val resultObj =
                buildJsonObject {
                    put("songMid", diary.songMid.ifBlank { songMid })
                    put("title", diary.title)
                    put("singer", diary.subTitle)
                    put("coverUrl", diary.coverUrl)
                    put(
                        "firstListen",
                        buildJsonObject {
                            put("dateCn", diary.firstLsnTimeCn)
                            put("time", diary.firstLsnTime)
                            put("device", diary.firstLsnDevice)
                            put("daysTogether", diary.firstLsnDayCnt)
                        },
                    )
                    put(
                        "favorite",
                        buildJsonObject {
                            put("date", diary.favDate)
                            put("description", diary.favBottom)
                        },
                    )
                    put(
                        "totalPlays",
                        buildJsonObject {
                            put("countText", diary.totalLsnCountText)
                            put("description", diary.totalLsnBottom)
                            put(
                                "yearlyDistribution",
                                buildJsonArray {
                                    val years = diary.totalLsnYears
                                    val counts = diary.totalLsnCounts
                                    val minSize = minOf(years.size, counts.size)
                                    for (i in 0 until minSize) {
                                        add(
                                            buildJsonObject {
                                                put("year", years[i])
                                                put("count", counts[i])
                                            },
                                        )
                                    }
                                },
                            )
                        },
                    )
                    put(
                        "recentListen",
                        buildJsonObject {
                            put("countText", diary.recentLsnCountText)
                            put("description", diary.recentLsnBottom)
                        },
                    )
                    put(
                        "lastListen",
                        buildJsonObject {
                            put("date", diary.lastLsnDate)
                            put("time", diary.lastLsnTime)
                        },
                    )
                    if (diary.milestoneTitle.isNotBlank() || diary.milestoneTime.isNotBlank() || diary.milestoneBottom.isNotBlank()) {
                        put(
                            "milestone",
                            buildJsonObject {
                                put("title", diary.milestoneTitle)
                                put("time", diary.milestoneTime)
                                put("description", diary.milestoneBottom)
                            },
                        )
                    }
                    put("hasListenRecord", diary.hasListenRecord)

                    if (includeRecords && diary.hasListenRecord) {
                        val recordsPage = MusicApiService().getSongListenRecords(songMid)
                        put(
                            "records",
                            buildJsonArray {
                                recordsPage?.items?.forEach { item ->
                                    add(
                                        buildJsonObject {
                                            put("timestampSec", item.timestampSec)
                                            if (item.timestampSec > 0L) {
                                                val formatted = formatter.format(Instant.ofEpochSecond(item.timestampSec))
                                                put("playedAt", formatted)
                                            }
                                            put("device", item.device)
                                            put("source", item.source)
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
            textResult(json.encodeToString(resultObj))
        } catch (e: Exception) {
            errorResult("Failed to fetch song memory: ${e.message}")
        }
    }

    private suspend fun handleControlPlayback(args: JsonObject): McpToolResult {
        val action =
            args["action"]?.jsonPrimitive?.content?.lowercase()
                ?: return errorResult("Parameter 'action' is required")
        val mode = args["mode"]?.jsonPrimitive?.content?.lowercase()

        val result = playbackHandler.controlPlayback(action, mode)
        return if (result.isSuccess) {
            textResult(result.getOrNull() ?: "Control action $action succeeded")
        } else {
            errorResult("Control action $action failed: ${result.exceptionOrNull()?.message}")
        }
    }

    private suspend fun handleGetPlaybackStatus(): McpToolResult {
        val result = playbackHandler.getPlaybackStatus()
        return if (result.isSuccess) {
            val statusObj = result.getOrNull() ?: buildJsonObject {}
            textResult(json.encodeToString(statusObj))
        } else {
            errorResult("Failed to get playback status: ${result.exceptionOrNull()?.message}")
        }
    }

    private suspend fun handleGetPlaybackQueue(args: JsonObject): McpToolResult {
        val offset =
            args["offset"]?.jsonPrimitive?.intOrNull
                ?: args["queueOffset"]?.jsonPrimitive?.intOrNull
                ?: 0
        val limit =
            args["limit"]?.jsonPrimitive?.intOrNull
                ?: args["queueLimit"]?.jsonPrimitive?.intOrNull
                ?: 50
        val result = playbackHandler.getPlaybackQueue(offset, limit)
        return if (result.isSuccess) {
            val queueObj = result.getOrNull() ?: buildJsonObject {}
            textResult(json.encodeToString(queueObj))
        } else {
            errorResult("Failed to get playback queue: ${result.exceptionOrNull()?.message}")
        }
    }

    companion object {
        private const val TAG = "McpDispatcher"
    }
}
