package org.melodist.connect.mcp

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal object McpToolSchemas {
    val KNOWN_TOOLS: Set<String> =
        setOf(
            "search_music",
            "get_lyrics",
            "set_favorite",
            "play",
            "add_to_queue",
            "get_user_playlists",
            "get_collection_songs",
            "get_recommendations",
            "get_playback_history",
            "get_listening_report",
            "get_song_memory",
            "control_playback",
            "get_playback_status",
            "get_playback_queue",
        )

    fun buildToolsList(): JsonArray =
        buildJsonArray {
            add(
                buildJsonObject {
                    put("name", "search_music")
                    put("description", "搜索单曲、歌单、专辑或歌手。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "query",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "搜索关键词")
                                        },
                                    )
                                    put(
                                        "type",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("song"))
                                                    add(JsonPrimitive("playlist"))
                                                    add(JsonPrimitive("album"))
                                                    add(JsonPrimitive("singer"))
                                                },
                                            )
                                            put("description", "默认 song")
                                        },
                                    )
                                    put(
                                        "page",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "页码，从 1 开始")
                                        },
                                    )
                                    put(
                                        "pageSize",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "每页条数，默认 20，最大 50")
                                        },
                                    )
                                },
                            )
                            put("required", buildJsonArray { add(JsonPrimitive("query")) })
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_lyrics")
                    put("description", "获取时间戳歌词；省略 songMid 时取当前播放曲目。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "songMid",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "曲目 songMid，缺省为当前播放")
                                        },
                                    )
                                    put(
                                        "type",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("original"))
                                                    add(JsonPrimitive("translation"))
                                                    add(JsonPrimitive("both"))
                                                },
                                            )
                                            put("description", "默认 original")
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "set_favorite")
                    put("description", "收藏或取消收藏单曲（取消需开启删除权限）；省略 songMid 时为当前曲目。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "songMid",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "曲目 songMid，缺省为当前播放")
                                        },
                                    )
                                    put(
                                        "favorite",
                                        buildJsonObject {
                                            put("type", "boolean")
                                            put("description", "true 收藏，false 取消收藏")
                                        },
                                    )
                                },
                            )
                            put("required", buildJsonArray { add(JsonPrimitive("favorite")) })
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "play")
                    put(
                        "description",
                        "立即播放单曲、歌单、专辑、歌手、我的喜欢、历史或推荐流（daily 每日推荐/guess 猜你喜欢/million 百万收藏）；会替换队列，插播请用 add_to_queue。",
                    )
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "target",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("song"))
                                                    add(JsonPrimitive("playlist"))
                                                    add(JsonPrimitive("album"))
                                                    add(JsonPrimitive("singer"))
                                                    add(JsonPrimitive("favorites"))
                                                    add(JsonPrimitive("daily"))
                                                    add(JsonPrimitive("guess"))
                                                    add(JsonPrimitive("million"))
                                                    add(JsonPrimitive("history"))
                                                },
                                            )
                                        },
                                    )
                                    put(
                                        "id",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "song/playlist/album/singer 必填：songMid/歌名、歌单 tid、albumMid/专辑名或 singerMid/歌手名")
                                        },
                                    )
                                },
                            )
                            put("required", buildJsonArray { add(JsonPrimitive("target")) })
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "add_to_queue")
                    put("description", "将单曲加入队列而不打断当前播放。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "id",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "songMid、songId 或关键词")
                                        },
                                    )
                                    put(
                                        "position",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("next"))
                                                    add(JsonPrimitive("end"))
                                                },
                                            )
                                            put("description", "默认 next（下一首）")
                                        },
                                    )
                                },
                            )
                            put("required", buildJsonArray { add(JsonPrimitive("id")) })
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_user_playlists")
                    put("description", "获取当前用户的自建与收藏歌单列表。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {})
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_collection_songs")
                    put("description", "获取指定歌单或专辑的曲目列表。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "type",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("playlist"))
                                                    add(JsonPrimitive("album"))
                                                },
                                            )
                                        },
                                    )
                                    put(
                                        "id",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "歌单 tid 或专辑 albumMid")
                                        },
                                    )
                                    put(
                                        "page",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "页码，默认 1")
                                        },
                                    )
                                    put(
                                        "pageSize",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "每页条数，默认 30，最大 100")
                                        },
                                    )
                                },
                            )
                            put(
                                "required",
                                buildJsonArray {
                                    add(JsonPrimitive("type"))
                                    add(JsonPrimitive("id"))
                                },
                            )
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_recommendations")
                    put("description", "获取每日推荐、猜你喜欢、百万收藏或我的喜欢曲目。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "category",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("daily"))
                                                    add(JsonPrimitive("guess"))
                                                    add(JsonPrimitive("million"))
                                                    add(JsonPrimitive("favorites"))
                                                },
                                            )
                                        },
                                    )
                                    put(
                                        "page",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "页码，默认 1（favorites 有效）")
                                        },
                                    )
                                    put(
                                        "pageSize",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "每页条数，默认 20，最大 50")
                                        },
                                    )
                                },
                            )
                            put("required", buildJsonArray { add(JsonPrimitive("category")) })
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_playback_history")
                    put("description", "获取单曲、专辑或歌单的最近播放记录。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "type",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("song"))
                                                    add(JsonPrimitive("album"))
                                                    add(JsonPrimitive("playlist"))
                                                },
                                            )
                                            put("description", "默认 song")
                                        },
                                    )
                                    put(
                                        "limit",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "最大条数，默认 20，最大 50")
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_listening_report")
                    put("description", "获取日/周/月/年听歌统计、常听歌手与单曲排行。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "period",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("day"))
                                                    add(JsonPrimitive("week"))
                                                    add(JsonPrimitive("month"))
                                                    add(JsonPrimitive("year"))
                                                },
                                            )
                                            put("description", "默认 day")
                                        },
                                    )
                                    put(
                                        "date",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "可选日期，如 '20261121' 或 '202611'")
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_song_memory")
                    put("description", "获取单曲回忆日记（首听、累计次数、趋势等）；省略 songMid 时取当前曲目。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "songMid",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "曲目 songMid，缺省为当前播放")
                                        },
                                    )
                                    put(
                                        "includeRecords",
                                        buildJsonObject {
                                            put("type", "boolean")
                                            put("description", "是否包含收听流水明细，默认 false")
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "control_playback")
                    put("description", "控制播放：启停、切歌、循环模式、跳转进度或按队列下标播放。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "action",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("play"))
                                                    add(JsonPrimitive("pause"))
                                                    add(JsonPrimitive("next"))
                                                    add(JsonPrimitive("previous"))
                                                    add(JsonPrimitive("loop_mode"))
                                                    add(JsonPrimitive("seek"))
                                                    add(JsonPrimitive("play_index"))
                                                },
                                            )
                                        },
                                    )
                                    put(
                                        "mode",
                                        buildJsonObject {
                                            put("type", "string")
                                            put(
                                                "enum",
                                                buildJsonArray {
                                                    add(JsonPrimitive("list_repeat"))
                                                    add(JsonPrimitive("single_repeat"))
                                                    add(JsonPrimitive("shuffle"))
                                                },
                                            )
                                            put("description", "action=loop_mode 时可选，缺省则循环切换")
                                        },
                                    )
                                    put(
                                        "positionSeconds",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "action=seek 时必填，单位秒")
                                        },
                                    )
                                    put(
                                        "index",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "action=play_index 时必填，从 0 开始")
                                        },
                                    )
                                },
                            )
                            put("required", buildJsonArray { add(JsonPrimitive("action")) })
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_playback_status")
                    put("description", "获取当前播放状态、进度、循环模式与队列总数。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put("properties", buildJsonObject {})
                        },
                    )
                },
            )

            add(
                buildJsonObject {
                    put("name", "get_playback_queue")
                    put("description", "分页获取当前播放队列。")
                    put(
                        "inputSchema",
                        buildJsonObject {
                            put("type", "object")
                            put(
                                "properties",
                                buildJsonObject {
                                    put(
                                        "offset",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "起始下标，默认 0")
                                        },
                                    )
                                    put(
                                        "limit",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "返回条数，默认 50，最大 100")
                                        },
                                    )
                                },
                            )
                        },
                    )
                },
            )
        }
}
