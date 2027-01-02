package org.melodist.connect.mcp

import android.util.Log
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import org.melodist.api.MusicApiService
import org.melodist.api.UserSession
import org.melodist.api.getAlbumSongs
import org.melodist.api.getDailyRecommendDetail
import org.melodist.api.getFavoriteSongsDetail
import org.melodist.api.getGuessRecommendSongs
import org.melodist.api.getListeningRecordReport
import org.melodist.api.getLyrics
import org.melodist.api.getMillionRecommendDetail
import org.melodist.api.getPlaylistSongs
import org.melodist.api.getPlaylists
import org.melodist.api.getSongDiary
import org.melodist.api.getSongListenRecords
import org.melodist.api.search
import org.melodist.api.searchAlbums
import org.melodist.api.searchArtists
import org.melodist.api.searchPlaylists
import org.melodist.model.ListeningReportPeriod
import org.melodist.model.Song
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal class McpToolHandlers(
    private val playbackHandler: McpPlaybackHandler,
    private val isDeleteAllowedProvider: () -> Boolean,
    private val getCurrentPlayingMid: () -> String?,
    private val json: Json,
) {
    private val apiService: MusicApiService by lazy { MusicApiService.shared }

    private fun textResult(text: String): McpToolResult = McpToolResult(content = listOf(McpContent(text = text)))

    private fun errorResult(text: String): McpToolResult = McpToolResult(content = listOf(McpContent(text = text)), isError = true)

    private fun JsonObject.stringArg(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.intArg(key: String): Int? = (this[key] as? JsonPrimitive)?.intOrNull

    private fun JsonObject.booleanArg(key: String): Boolean? = (this[key] as? JsonPrimitive)?.booleanOrNull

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
                "add_to_queue" -> handleAddToQueue(args)
                "get_user_playlists" -> handleGetUserPlaylists()
                "get_collection_songs" -> handleGetCollectionSongs(args)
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
            safeLogE("Error executing tool: $name", e)
            errorResult("Execution error in $name: ${e.message}")
        }

    private suspend fun handleSearchMusic(args: JsonObject): McpToolResult {
        val query = args.stringArg("query").orEmpty().trim()
        if (query.isBlank()) {
            return errorResult("Parameter 'query' cannot be empty")
        }
        val type = args.stringArg("type")?.lowercase() ?: "song"
        val page = (args.intArg("page") ?: 1).coerceAtLeast(1)
        val pageSize = (args.intArg("pageSize") ?: 20).coerceIn(1, 50)

        return when (type) {
            "playlist" -> {
                val playlists = apiService.searchPlaylists(query, page, pageSize)
                val array =
                    buildJsonArray {
                        playlists.forEach { pl ->
                            add(
                                buildJsonObject {
                                    put("id", pl.tid)
                                    put("title", pl.name)
                                    put("creator", pl.creator)
                                    put("songCount", pl.songCount)
                                },
                            )
                        }
                    }
                textResult(json.encodeToString(array))
            }

            "album" -> {
                val albums = apiService.searchAlbums(query, page, pageSize)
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
                                },
                            )
                        }
                    }
                textResult(json.encodeToString(array))
            }

            "singer" -> {
                val artists = apiService.searchArtists(query, page, pageSize)
                val array =
                    buildJsonArray {
                        artists.forEach { art ->
                            add(
                                buildJsonObject {
                                    put("singerMid", art.mid)
                                    put("name", art.name)
                                    put("songCount", art.songCount)
                                    put("albumCount", art.albumCount)
                                },
                            )
                        }
                    }
                textResult(json.encodeToString(array))
            }

            "song" -> {
                val songs = apiService.search(query, page, pageSize)
                textResult(json.encodeToString(encodeSongs(songs)))
            }

            else -> {
                errorResult("Unsupported search type: $type. Expected 'song', 'playlist', 'album', or 'singer'")
            }
        }
    }

    private suspend fun handleGetLyrics(args: JsonObject): McpToolResult {
        val midArg = args.stringArg("songMid")
        val songMid = if (midArg.isNullOrBlank()) getCurrentPlayingMid() else midArg

        if (songMid.isNullOrBlank()) {
            return errorResult("No song specified and no song is currently playing")
        }

        val lines = apiService.getLyrics(songMid = songMid)
        if (lines.isEmpty()) {
            return textResult("No lyrics found for songMid: $songMid")
        }

        val type = args.stringArg("type")?.lowercase() ?: "original"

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
                    val timeTag = String.format(Locale.US, "[%02d:%02d.%02d]", min, sec, ms)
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
            args.booleanArg("favorite")
                ?: return errorResult("Parameter 'favorite' (boolean) is required")

        val midArg = args.stringArg("songMid")
        val songMid = if (midArg.isNullOrBlank()) getCurrentPlayingMid() else midArg

        if (songMid.isNullOrBlank()) {
            return errorResult("No song specified and no song is currently playing")
        }

        if (!favorite && !isDeleteAllowedProvider()) {
            return errorResult(
                "Permission denied: '允许删除内容' 门禁开关未启用，无法取消收藏。请在 Melodist 设置中开启该权限后再试。",
            )
        }

        val result = playbackHandler.setFavorite(songMid, favorite)
        return if (result.isSuccess) {
            val actionText = if (favorite) "收藏成功" else "已取消收藏"
            textResult(result.getOrNull() ?: "歌曲 ($songMid) $actionText")
        } else {
            errorResult(result.exceptionOrNull()?.message ?: "操作失败，可能需要登录或网络异常")
        }
    }

    private suspend fun handlePlay(args: JsonObject): McpToolResult {
        val target =
            args.stringArg("target")?.lowercase()
                ?: return errorResult("Parameter 'target' is required")
        val id = args.stringArg("id")?.trim().orEmpty()

        if (target in TARGETS_REQUIRING_ID && id.isBlank()) {
            return errorResult("Parameter 'id' is required when target is '$target'")
        }

        val result = playbackHandler.play(target, id)
        return if (result.isSuccess) {
            textResult(result.getOrNull() ?: "Playback initiated")
        } else {
            errorResult("Failed to play $target: ${result.exceptionOrNull()?.message}")
        }
    }

    private suspend fun handleAddToQueue(args: JsonObject): McpToolResult {
        val id = args.stringArg("id")?.trim().orEmpty()
        if (id.isBlank()) {
            return errorResult("Parameter 'id' is required")
        }
        val position = args.stringArg("position")?.lowercase() ?: "next"
        if (position != "next" && position != "end") {
            return errorResult("Invalid position: '$position'. Expected 'next' or 'end'")
        }

        val result = playbackHandler.addToQueue(id, position)
        return if (result.isSuccess) {
            textResult(result.getOrNull() ?: "Added to queue")
        } else {
            errorResult("Failed to add to queue: ${result.exceptionOrNull()?.message}")
        }
    }

    private suspend fun handleGetUserPlaylists(): McpToolResult {
        if (!UserSession.isLoggedIn) {
            return errorResult("User is not logged in to Melodist. Please login in the app first.")
        }

        val playlists = apiService.getPlaylists(excludeMyFavorite = false)
        val array =
            buildJsonArray {
                playlists.forEach { pl ->
                    add(
                        buildJsonObject {
                            put("tid", pl.tid)
                            put("dirId", pl.dirId)
                            put("title", pl.name)
                            put("songCount", pl.songCount)
                            put("creator", pl.creator)
                            put("isCreated", pl.isCreated)
                            if (pl.isPrivate) {
                                put("isPrivate", true)
                            }
                        },
                    )
                }
            }
        return textResult(json.encodeToString(array))
    }

    private suspend fun handleGetCollectionSongs(args: JsonObject): McpToolResult {
        val type =
            args.stringArg("type")?.lowercase()
                ?: return errorResult("Parameter 'type' is required")
        val id = args.stringArg("id")?.trim().orEmpty()
        if (id.isBlank()) {
            return errorResult("Parameter 'id' cannot be empty")
        }
        val page = (args.intArg("page") ?: 1).coerceAtLeast(1)
        val pageSize = (args.intArg("pageSize") ?: 30).coerceIn(1, 100)

        return when (type) {
            "playlist" -> {
                val tid =
                    id.toLongOrNull()
                        ?: return errorResult("Invalid numeric playlist tid: $id")
                val songs = apiService.getPlaylistSongs(dirId = 0L, tid = tid, page = page, pageSize = pageSize)
                val resultObj =
                    buildJsonObject {
                        put("type", "playlist")
                        put("id", tid)
                        put("page", page)
                        put("count", songs.size)
                        put("songs", encodeSongs(songs))
                    }
                textResult(json.encodeToString(resultObj))
            }

            "album" -> {
                val songs = apiService.getAlbumSongs(id)
                val sliced = songs.drop((page - 1) * pageSize).take(pageSize)
                val resultObj =
                    buildJsonObject {
                        put("type", "album")
                        put("id", id)
                        put("totalCount", songs.size)
                        put("page", page)
                        put("count", sliced.size)
                        put("songs", encodeSongs(sliced))
                    }
                textResult(json.encodeToString(resultObj))
            }

            else -> {
                errorResult("Unsupported collection type: $type. Expected 'playlist' or 'album'")
            }
        }
    }

    private suspend fun handleGetRecommendations(args: JsonObject): McpToolResult {
        val category =
            args.stringArg("category")?.lowercase()
                ?: return errorResult("Parameter 'category' is required")
        val page = (args.intArg("page") ?: 1).coerceAtLeast(1)
        val pageSize = (args.intArg("pageSize") ?: 20).coerceIn(1, 50)

        if (!UserSession.isLoggedIn) {
            return errorResult("User is not logged in to Melodist. Please login in the app first.")
        }

        var description: String? = null
        var totalCount: Int? = null
        val songs: List<Song> =
            try {
                when (category) {
                    "daily" -> {
                        val detail = apiService.getDailyRecommendDetail()
                        description = detail.description
                        detail.songs
                    }

                    "guess" -> {
                        apiService.getGuessRecommendSongs(count = pageSize)
                    }

                    "million" -> {
                        val detail = apiService.getMillionRecommendDetail()
                        description = detail.title
                        detail.songs
                    }

                    "favorites" -> {
                        val favDetail = apiService.getFavoriteSongsDetail(page = page, pageSize = pageSize)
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
                put("songs", encodeSongs(songs))
            }

        return textResult(json.encodeToString(resultJson))
    }

    private suspend fun handleGetPlaybackHistory(args: JsonObject): McpToolResult {
        val type = args.stringArg("type")?.lowercase() ?: "song"
        val limit = args.intArg("limit") ?: 20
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

        val periodStr = args.stringArg("period")?.lowercase() ?: "day"
        val date = args.stringArg("date")
        val period =
            when (periodStr) {
                "day" -> ListeningReportPeriod.Day
                "week" -> ListeningReportPeriod.Week
                "month" -> ListeningReportPeriod.Month
                "year" -> ListeningReportPeriod.Year
                else -> return errorResult("Unsupported period: $periodStr. Expected 'day', 'week', 'month', or 'year'")
            }

        return try {
            val report = apiService.getListeningRecordReport(period, date)
            val resultObj =
                buildJsonObject {
                    put("period", report.period.label)
                    put("dateKey", report.dateKey)
                    put("title", report.title)
                    if (report.period != ListeningReportPeriod.Month || report.listenTimeSec > 0) {
                        put("listenTimeMinutes", report.listenTimeSec / 60)
                        put("listenTimeSec", report.listenTimeSec)
                    }
                    if (report.period == ListeningReportPeriod.Month ||
                        report.period == ListeningReportPeriod.Year ||
                        report.listenCnt > 0
                    ) {
                        put("listenSongCount", report.listenCnt)
                    }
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
        val midArg = args.stringArg("songMid")
        val songMid = if (midArg.isNullOrBlank()) getCurrentPlayingMid() else midArg

        if (songMid.isNullOrBlank()) {
            return errorResult("No song specified and no song is currently playing")
        }

        if (!UserSession.isLoggedIn) {
            return errorResult("User not logged in")
        }

        val includeRecords = args.booleanArg("includeRecords") ?: false

        return try {
            val diary = apiService.getSongDiary(songMid)
            if (diary == null) {
                return textResult("No memory diary data found for songMid: $songMid")
            }

            val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault())

            val resultObj =
                buildJsonObject {
                    put("songMid", diary.songMid.ifBlank { songMid })
                    put("title", diary.title)
                    put("singer", diary.subTitle)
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
                        val recordsPage = apiService.getSongListenRecords(songMid)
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
            args.stringArg("action")?.lowercase()
                ?: return errorResult("Parameter 'action' is required")
        val mode = args.stringArg("mode")?.lowercase()
        val positionSeconds = args.intArg("positionSeconds")
        val index = args.intArg("index")

        if (action == "seek" && (positionSeconds == null || positionSeconds < 0)) {
            return errorResult("Parameter 'positionSeconds' (non-negative integer) is required for 'seek'")
        }
        if (action == "play_index" && (index == null || index < 0)) {
            return errorResult("Parameter 'index' (non-negative integer) is required for 'play_index'")
        }

        val result = playbackHandler.controlPlayback(action, mode, positionSeconds, index)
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
        val offset = args.intArg("offset") ?: 0
        val limit = args.intArg("limit") ?: 50
        val result = playbackHandler.getPlaybackQueue(offset, limit)
        return if (result.isSuccess) {
            val queueObj = result.getOrNull() ?: buildJsonObject {}
            textResult(json.encodeToString(queueObj))
        } else {
            errorResult("Failed to get playback queue: ${result.exceptionOrNull()?.message}")
        }
    }

    private fun encodeSongs(songs: List<Song>) =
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
                    },
                )
            }
        }

    private fun safeLogE(
        message: String,
        tr: Throwable? = null,
    ) {
        try {
            if (tr != null) Log.e(TAG, message, tr) else Log.e(TAG, message)
        } catch (_: Throwable) {
        }
    }

    companion object {
        private const val TAG = "McpDispatcher"
        private val TARGETS_REQUIRING_ID = setOf("song", "playlist", "album", "singer")
    }
}
