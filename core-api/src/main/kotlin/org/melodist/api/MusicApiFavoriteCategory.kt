package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import org.melodist.model.FavoriteCategoryFolder
import org.melodist.model.FavoriteCategoryResult
import org.melodist.model.FavoriteCategoryTab
import org.melodist.model.Song

private const val MAX_FAV_CATEGORY_SONGS = 1500
private val FAV_CATEGORY_EXPIRED_AUTH_CODES = setOf(1000, 1001, 40001)

/**
 * 获取“我喜欢”红心歌单的分类信息（推荐 / 流派 / 年代 / 歌手）。
 */
suspend fun MusicApiService.getFavoriteSongCategories(songs: List<Song>): FavoriteCategoryResult =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext FavoriteCategoryResult()
        val validSongs = songs.filter { it.songId > 0L }.take(MAX_FAV_CATEGORY_SONGS)
        if (validSongs.isEmpty()) return@withContext FavoriteCategoryResult()

        ensureMusicKeySafe()

        val songListArray =
            buildJsonArray {
                validSongs.forEach { song ->
                    add(
                        buildJsonObject {
                            put("song_id", song.songId)
                            // QQ 音乐红心分类协议中普通在线歌曲的 song_type 为 13
                            put("song_type", 13)
                            val singerIds = song.singerList.mapNotNull { it.id.takeIf { id -> id > 0L } }
                            put(
                                "singers_id",
                                buildJsonArray {
                                    singerIds.forEach { add(it) }
                                },
                            )
                        },
                    )
                }
            }

        fun buildPayload(
            uin: String,
            authst: String,
        ): String {
            val loginType = UserSession.loginType
            return buildJsonObject {
                put(
                    "comm",
                    buildJsonObject {
                        put("ct", 11)
                        put("cv", "13020508")
                        put("v", "13020508")
                        put("tmeAppID", "qqmusic")
                        put("tmeLoginType", loginType)
                        put("format", "json")
                        put("uin", uin)
                        put("uid", uin)
                        put("qq", uin)
                        put("authst", authst)
                    },
                )
                put(
                    "req_0",
                    buildJsonObject {
                        put("module", "music.mobileAsset.SongFavCategory")
                        put("method", "GetCategoryInfo")
                        put(
                            "param",
                            buildJsonObject {
                                put("songlist", songListArray)
                            },
                        )
                    },
                )
            }.toString()
        }

        try {
            var uin = UserSession.profile.uin.ifBlank { "0" }
            var authst = UserSession.profile.musicKey
            var respJson = postGateway(buildPayload(uin, authst))
            var root = Json.parseToJsonElement(respJson).jsonObject
            var rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
            var reqCode =
                root["req_0"]
                    ?.jsonObject
                    ?.get("code")
                    ?.jsonPrimitive
                    ?.intOrNull ?: -1

            if (rootCode in FAV_CATEGORY_EXPIRED_AUTH_CODES || reqCode in FAV_CATEGORY_EXPIRED_AUTH_CODES) {
                ApiLogger.i("MusicApiFavCat", "token expired (root=$rootCode, req=$reqCode), refreshing...")
                if (loginApiService.forceRefreshMusicKey()) {
                    uin = UserSession.profile.uin.ifBlank { "0" }
                    authst = UserSession.profile.musicKey
                    respJson = postGateway(buildPayload(uin, authst))
                    root = Json.parseToJsonElement(respJson).jsonObject
                    rootCode = root["code"]?.jsonPrimitive?.intOrNull ?: 0
                    reqCode =
                        root["req_0"]
                            ?.jsonObject
                            ?.get("code")
                            ?.jsonPrimitive
                            ?.intOrNull ?: -1
                }
            }

            val result = parseFavoriteCategoryResponse(respJson)
            val dataObj =
                root["req_0"]
                    ?.jsonObject
                    ?.get("data")
                    ?.let { it as? JsonObject }
            val dataCode = dataObj?.get("code")?.jsonPrimitive?.intOrNull ?: -1
            val totalFolders = result.tabs.sumOf { it.folders.size }
            ApiLogger.i(
                "MusicApiFavCat",
                "GetCategoryInfo songs=${validSongs.size}, rootCode=$rootCode, reqCode=$reqCode, dataCode=$dataCode, tabs=${result.tabs.size}, folders=$totalFolders",
            )
            result
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiFavCat", "getFavoriteSongCategories failed: ${e.message}")
            FavoriteCategoryResult()
        }
    }

internal fun parseFavoriteCategoryResponse(respJson: String): FavoriteCategoryResult {
    val root = Json.parseToJsonElement(respJson).jsonObject
    val req0 = root["req_0"]?.jsonObject ?: return FavoriteCategoryResult()
    val code = req0["code"]?.jsonPrimitive?.intOrNull ?: -1
    if (code != 0) return FavoriteCategoryResult()

    val data = req0["data"]?.jsonObject ?: return FavoriteCategoryResult()

    val tabSpecs =
        listOf(
            "t_Suggest" to "推荐",
            "t_Genre" to "流派",
            "t_Period" to "年代",
            "t_Artist" to "歌手",
        )

    val tabs =
        tabSpecs.mapNotNull { (fieldKey, fallbackTitle) ->
            val tabObj = data[fieldKey] as? JsonObject ?: return@mapNotNull null
            val tabTitle =
                tabObj["title"]
                    ?.jsonPrimitive
                    ?.contentOrNull
                    ?.trim()
                    .orEmpty()
                    .ifBlank { fallbackTitle }
            val folderArr = tabObj["list"] as? JsonArray ?: return@mapNotNull null

            val folders =
                folderArr.mapNotNull { elem ->
                    val folderObj = elem as? JsonObject ?: return@mapNotNull null
                    val title =
                        folderObj["title"]
                            ?.jsonPrimitive
                            ?.contentOrNull
                            ?.trim()
                            .orEmpty()
                    if (title.isBlank()) return@mapNotNull null
                    val id = folderObj["id"]?.jsonPrimitive?.longOrNull ?: 0L
                    val categoryKey = folderObj["category_key"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val idxArray = folderObj["list"] as? JsonArray
                    val songIds =
                        idxArray
                            ?.mapNotNull { idxElem ->
                                val idxObj = idxElem as? JsonObject ?: return@mapNotNull null
                                val songId = idxObj["song_id"]?.jsonPrimitive?.longOrNull ?: return@mapNotNull null
                                songId.takeIf { it > 0L }
                            }?.distinct()
                            .orEmpty()
                    if (songIds.isEmpty()) return@mapNotNull null
                    FavoriteCategoryFolder(
                        id = id,
                        title = title,
                        categoryKey = categoryKey,
                        songIds = songIds,
                    )
                }

            if (folders.isEmpty()) {
                null
            } else {
                FavoriteCategoryTab(
                    key = fieldKey,
                    title = tabTitle,
                    folders = folders,
                )
            }
        }

    return FavoriteCategoryResult(tabs = tabs)
}
