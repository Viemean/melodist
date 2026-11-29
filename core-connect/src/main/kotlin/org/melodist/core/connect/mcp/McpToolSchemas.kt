package org.melodist.core.connect.mcp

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
                    put("description", "搜索音乐曲库，支持单曲、歌单、专辑或歌手关键词检索。")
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
                                            put("description", "搜索类型：song（单曲，默认）、playlist（歌单）、album（专辑）或 singer（歌手）")
                                        },
                                    )
                                    put(
                                        "page",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "分页页码，从 1 开始")
                                        },
                                    )
                                    put(
                                        "pageSize",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "每页结果数量，默认为 20")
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
                    put(
                        "description",
                        "获取单曲时间戳歌词。支持按需获取原文（默认）、仅中文翻译或双语对照。若省略 songMid，则默认获取当前正在播放歌曲的歌词。",
                    )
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
                                            put("description", "单曲唯一标识字符串（songMid）。缺省时默认为当前播放曲目。")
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
                                            put(
                                                "description",
                                                "歌词内容类型：'original'（纯原文，默认，节省上下文 Token）、'translation'（仅中文翻译）或 'both'（原文与中文翻译对照混排）",
                                            )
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
                    put("description", "添加或取消收藏单曲（加入或移出我的喜欢）。取消收藏操作需在系统设置中开启删除权限。")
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
                                            put("description", "单曲唯一标识字符串（songMid）。缺省时默认为当前播放曲目。")
                                        },
                                    )
                                    put(
                                        "favorite",
                                        buildJsonObject {
                                            put("type", "boolean")
                                            put("description", "操作指令：true 表示添加收藏，false 表示取消收藏")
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
                        "播放音乐与点播曲库。支持播放单曲、歌单、整张专辑、歌手热门歌曲合辑、用户收藏的音乐（我的喜欢/红心歌曲）或官方推荐流（每日推荐、猜你喜欢、百万收藏精选、最近播放历史足迹）。",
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
                                            put(
                                                "description",
                                                "播放目标类型：'song'（单曲）、'playlist'（歌单）、'album'（整张专辑）、'singer'（歌手热门曲目）、'favorites'（播放用户收藏的音乐/我的喜欢/红心歌曲）、'history'（历史足迹）或推荐流（'daily'每日推荐、'guess'猜你喜欢、'million'百万收藏）",
                                            )
                                        },
                                    )
                                    put(
                                        "id",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "目标标识符：单曲 songMid、歌单 ID、专辑 albumMid 或专辑名、歌手名或 singerMid（播放收藏音乐、推荐流及历史足迹时可省略）")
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
                    put("name", "get_recommendations")
                    put(
                        "description",
                        "获取个性化与官方推荐曲目列表：每日推荐、猜你喜欢、百万收藏精选或用户收藏夹。",
                    )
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
                                            put("description", "推荐类别：'daily'（每日推荐）、'guess'（猜你喜欢）、'million'（百万收藏）或 'favorites'（我的喜欢）")
                                        },
                                    )
                                    put(
                                        "page",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "分页页码（默认 1，主要用于 favorites 翻页）")
                                        },
                                    )
                                    put(
                                        "pageSize",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "每页返回曲目数量（默认 20，最大 50）")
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
                    put(
                        "description",
                        "获取单曲、专辑或歌单的历史播放足迹流水，包含精确到秒的时间戳与本地时间。",
                    )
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
                                            put("description", "足迹类型：'song'（单曲，默认）、'album'（专辑）或 'playlist'（歌单）")
                                        },
                                    )
                                    put(
                                        "limit",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "返回记录最大条数（默认 20，最大 50）")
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
                    put(
                        "description",
                        "获取听歌统计与周期分析报告（日/周度主打听歌时长分析，listenSongCount为0，单曲明细看rankSongs；月度主打总首数；年度为宏观时长与首数盘点）。包含常听歌手榜与音乐偏好解读。",
                    )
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
                                            put("description", "统计周期：'day'（日，默认）、'week'（周）、'month'（月）或 'year'（年）")
                                        },
                                    )
                                    put(
                                        "date",
                                        buildJsonObject {
                                            put("type", "string")
                                            put("description", "指定统计日期字符串（如日报告 '20261121'、月报告 '202611'；缺省时获取最新周期）")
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
                    put(
                        "description",
                        "获取单曲回忆日记：首次收听时间/设备、相伴天数、收藏日期、累计播放频次、历年趋势分布、最近收听及收听流水明细。若省略 songMid，则默认查询当前正在播放歌曲。",
                    )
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
                                            put("description", "单曲唯一标识字符串（songMid）。缺省时默认为当前播放曲目。")
                                        },
                                    )
                                    put(
                                        "includeRecords",
                                        buildJsonObject {
                                            put("type", "boolean")
                                            put("description", "是否拉取详细的历史收听时间戳与设备流水明细（默认 false）")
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
                    put("description", "执行基础播放控制：播放、暂停、上一首、下一首或切换循环模式。")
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
                                                },
                                            )
                                            put("description", "控制动作：'play'（播放）、'pause'（暂停）、'next'（下一首）、'previous'（上一首）或 'loop_mode'（切换循环模式）")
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
                                            put("description", "目标循环模式（仅在 action 为 'loop_mode' 时有效）：'list_repeat'（列表循环）、'single_repeat'（单曲循环）或 'shuffle'（随机播放）")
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
                    put(
                        "description",
                        "获取实时播放状态：当前曲目元数据、播放进度、暂停状态、循环模式及队列总曲目数。注意：若需查看接下来的待播列表或详细队列内容，请调用 get_playback_queue。",
                    )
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
                    put(
                        "description",
                        "获取当前播放器的待播列表/播放队列。仅在用户明确需要查看接下来播什么、待播列表或浏览队列内容时才按需调用。支持分页。",
                    )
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
                                            put("description", "播放队列切片起始下标（默认 0）")
                                        },
                                    )
                                    put(
                                        "limit",
                                        buildJsonObject {
                                            put("type", "integer")
                                            put("description", "返回的队列项数量（默认 50，最大 100）")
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
