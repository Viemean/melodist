package org.melodist.api

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.*
import org.melodist.model.ArtistMedalInfo
import org.melodist.model.ArtistMedalStat
import org.melodist.model.ArtistMedalSummary

/*
 * 歌手乐迷勋章与榜单扩展
 */

/**
 * 获取指定歌手的乐迷勋章详情（需要先解析歌手主页的 `medal_id`，再查询勋章状态与乐迷值）。
 */
suspend fun MusicApiService.getArtistMedalInfo(singerMid: String): ArtistMedalInfo? =
    withContext(Dispatchers.IO) {
        if (singerMid.isBlank() || !UserSession.isLoggedIn) return@withContext null
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2

        try {
            val headerPayload =
                """
                {
                  "comm": {
                    "ct": 11,
                    "cv": "13020508",
                    "v": "13020508",
                    "tmeAppID": "qqmusic",
                    "tmeLoginType": $loginType,
                    "format": "json",
                    "uid": "$uin",
                    "qq": "$uin",
                    "authst": "$authst"
                  },
                  "header": {
                    "module": "music.UnifiedHomepage.UnifiedHomepageSrv",
                    "method": "GetHomepageHeader",
                    "param": { "SingerMid": "$singerMid" }
                  }
                }
                """.trimIndent()
            val headerResp = postGateway(headerPayload)
            val medalId =
                Regex("""medal_id=(\d+)""")
                    .find(headerResp)
                    ?.groupValues
                    ?.getOrNull(1)
                    .orEmpty()
            if (medalId.isBlank()) return@withContext null
            getArtistMedalInfoByMedalId(medalId)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistMedal", "getArtistMedalInfo failed: singerMid=$singerMid", e)
            null
        }
    }

/**
 * 通过 `medalId` 获取歌手乐迷勋章详情（包含 `singerMid`、等级、乐迷值及榜单信息）。
 */
suspend fun MusicApiService.getArtistMedalInfoByMedalId(medalId: String): ArtistMedalInfo? =
    withContext(Dispatchers.IO) {
        if (medalId.isBlank() || !UserSession.isLoggedIn) return@withContext null
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2

        try {
            val medalPayload =
                """
                {
                  "comm": {
                    "ct": 11,
                    "cv": "13020508",
                    "v": "13020508",
                    "tmeAppID": "qqmusic",
                    "tmeLoginType": $loginType,
                    "format": "json",
                    "uid": "$uin",
                    "qq": "$uin",
                    "authst": "$authst"
                  },
                  "fans": {
                    "module": "music.medalHall.MedalHallHomepageSrv",
                    "method": "GetFansMedalPageHeader",
                    "param": { "MedalID": "$medalId", "EncUin": "" }
                  },
                  "rank": {
                    "module": "music.medalHall.MedalRankListSrv",
                    "method": "GetRankModule",
                    "param": { "MedalID": "$medalId", "FirstPageSize": 1, "From": 1 }
                  }
                }
                """.trimIndent()
            val medalResp = postGateway(medalPayload)
            val medalRoot = Json.parseToJsonElement(medalResp).jsonObject
            val fansObj = medalRoot["fans"]?.jsonObject ?: return@withContext null
            if (fansObj["code"]?.jsonPrimitive?.intOrNull != 0) return@withContext null
            val fansData = fansObj["data"]?.jsonObject ?: return@withContext null
            val basic = fansData["Basic"]?.jsonObject ?: return@withContext null
            val prop = basic["Proportion"]?.jsonObject
            val btnState =
                basic["BtnList"]
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("State")
                    ?.jsonPrimitive
                    ?.intOrNull ?: 0
            val accTitle =
                basic["AccWindow"]
                    ?.jsonObject
                    ?.get("Title")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val sectionAlias =
                basic["Section"]
                    ?.jsonObject
                    ?.get("Alias")
                    ?.jsonPrimitive
                    ?.contentOrNull
                    .orEmpty()
            val extend = fansData["Extend"]?.jsonObject
            var followDate = ""
            val stats =
                extend
                    ?.get("CardList")
                    ?.jsonArray
                    ?.mapNotNull { element ->
                        val card = element.jsonObject
                        val cardType = card["CardType"]?.jsonPrimitive?.intOrNull ?: 0
                        val title = card["Title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val detail = card["Detail"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val desc = card["Desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (cardType == 1) {
                            detail.toLongOrNull()?.takeIf { it > 0L }?.let { days ->
                                followDate =
                                    java.time.LocalDate
                                        .now()
                                        .minusDays(days)
                                        .toString()
                            }
                        }
                        if (cardType == 5 || title.isBlank() || detail.isBlank()) {
                            null
                        } else {
                            ArtistMedalStat(title = title, value = "$detail$desc")
                        }
                    }.orEmpty()
            val honors =
                extend
                    ?.get("HonorList")
                    ?.jsonArray
                    ?.mapNotNull { element ->
                        val honor = element.jsonObject
                        val pre = honor["Pre"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val title = honor["Title"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val desc = honor["Desc"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val text = "$pre$title $desc".trim()
                        text.takeIf { it.isNotBlank() }
                    }.orEmpty()

            val rankData = medalRoot["rank"]?.jsonObject?.get("data")?.jsonObject
            val rankTabs =
                rankData
                    ?.get("GroupList")
                    ?.jsonArray
                    ?.firstOrNull()
                    ?.jsonObject
                    ?.get("Tabs")
                    ?.jsonArray

            suspend fun resolveRankTab(tabType: Int): Pair<String, String> {
                val tabObj =
                    rankTabs
                        ?.firstOrNull { it.jsonObject["Type"]?.jsonPrimitive?.intOrNull == tabType }
                        ?.jsonObject ?: return "" to ""
                val title = tabObj["Name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (title.isBlank()) return "" to ""

                val isFirstShow = tabObj["FirstShow"]?.jsonPrimitive?.booleanOrNull == true
                val fixedInfo =
                    if (isFirstShow) {
                        rankData["FirstTabDetail"]
                            ?.jsonObject
                            ?.get("FixedInfo")
                            ?.jsonObject
                    } else {
                        val tabPayload =
                            """
                            {
                              "comm": {
                                "ct": 11,
                                "cv": "13020508",
                                "v": "13020508",
                                "tmeAppID": "qqmusic",
                                "tmeLoginType": $loginType,
                                "format": "json",
                                "uid": "$uin",
                                "qq": "$uin",
                                "authst": "$authst"
                              },
                              "tab": {
                                "module": "music.medalHall.MedalRankListSrv",
                                "method": "GetRankTabDetail",
                                "param": { "MedalID": "$medalId", "TabID": $tabType, "FirstPageSize": 1, "From": 1 }
                              }
                            }
                            """.trimIndent()
                        val tabResp = postGateway(tabPayload)
                        Json
                            .parseToJsonElement(tabResp)
                            .jsonObject["tab"]
                            ?.jsonObject
                            ?.get("data")
                            ?.jsonObject
                            ?.get("Detail")
                            ?.jsonObject
                            ?.get("FixedInfo")
                            ?.jsonObject
                    }
                val pos =
                    fixedInfo
                        ?.get("Position")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty()
                val descList =
                    fixedInfo
                        ?.get("DescList")
                        ?.jsonArray
                        ?.mapNotNull {
                            it.jsonObject["Desc"]
                                ?.jsonPrimitive
                                ?.contentOrNull
                                ?.takeIf { d -> d.isNotBlank() }
                        }.orEmpty()
                val posText = if (pos.isNotBlank() && pos != "-") "第${pos}名" else "暂未上榜"
                return title to (listOf(posText) + descList).joinToString(" · ")
            }

            val (countyRankTitle, countyRankText) = resolveRankTab(6)
            val (cityRankTitle, cityRankText) = resolveRankTab(2)

            ArtistMedalInfo(
                medalId = medalId,
                singerMid = basic["SingerMid"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                name = basic["Name"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                picUrl = basic["PicURL"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                level = basic["Level"]?.jsonPrimitive?.intOrNull ?: 0,
                sectionAlias = sectionAlias,
                proportionText =
                    prop
                        ?.get("Text")
                        ?.jsonPrimitive
                        ?.contentOrNull
                        .orEmpty(),
                currentValue = prop?.get("Current")?.jsonPrimitive?.intOrNull ?: 0,
                upperLimit = prop?.get("UpperLimit")?.jsonPrimitive?.intOrNull ?: 0,
                btnState = btnState,
                accTitle = accTitle,
                stats = stats,
                honors = honors,
                countyRankTitle = countyRankTitle,
                countyRankText = countyRankText,
                cityRankTitle = cityRankTitle,
                cityRankText = cityRankText,
                followDate = followDate,
            )
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistMedal", "getArtistMedalInfoByMedalId failed: medalId=$medalId", e)
            null
        }
    }

/**
 * 获取当前账号已拥有的全部歌手乐迷勋章列表（`TabID = 2`）。
 */
suspend fun MusicApiService.getAllArtistMedals(): List<ArtistMedalSummary> =
    withContext(Dispatchers.IO) {
        if (!UserSession.isLoggedIn) return@withContext emptyList()
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2
        val payload =
            """
            {
              "comm": {
                "ct": 11,
                "cv": "13020508",
                "v": "13020508",
                "tmeAppID": "qqmusic",
                "tmeLoginType": $loginType,
                "format": "json",
                "uid": "$uin",
                "qq": "$uin",
                "authst": "$authst"
              },
              "tab2": {
                "module": "music.medalHall.MedalHallHomepageSrv",
                "method": "GetHomepageTabDetail",
                "param": { "EncUin": "", "TabID": 2 }
              }
            }
            """.trimIndent()
        try {
            val resp = postGateway(payload)
            val modules =
                Json
                    .parseToJsonElement(resp)
                    .jsonObject["tab2"]
                    ?.jsonObject
                    ?.get("data")
                    ?.jsonObject
                    ?.get("TabInfo")
                    ?.jsonObject
                    ?.get("ModuleList")
                    ?.jsonArray ?: return@withContext emptyList()
            modules
                .flatMap { mod ->
                    mod.jsonObject["MedalList"]?.jsonArray ?: emptyList()
                }.mapNotNull { el ->
                    val obj = el.jsonObject
                    val medalId = obj["MedalID"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val level = obj["Level"]?.jsonPrimitive?.intOrNull ?: 0
                    val name = obj["Name"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    val picUrl = obj["PicURL"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (medalId.isBlank() || level <= 0 || name.isBlank()) {
                        null
                    } else {
                        ArtistMedalSummary(
                            medalId = medalId,
                            name = name,
                            picUrl = picUrl,
                            level = level,
                        )
                    }
                }.sortedByDescending { it.level }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistMedal", "getAllArtistMedals failed", e)
            emptyList()
        }
    }

/**
 * 领取指定 `medalId` 的乐迷勋章。
 */
suspend fun MusicApiService.receiveArtistMedal(medalId: String): Boolean =
    withContext(Dispatchers.IO) {
        if (medalId.isBlank() || !UserSession.isLoggedIn) return@withContext false
        ensureMusicKeySafe()

        val uin = UserSession.profile.uin.ifBlank { "0" }
        val authst = UserSession.profile.musicKey
        val loginType = if (authst.startsWith("W_X")) 1 else 2
        val payload =
            """
            {
              "comm": {
                "ct": 11,
                "cv": "13020508",
                "v": "13020508",
                "tmeAppID": "qqmusic",
                "tmeLoginType": $loginType,
                "format": "json",
                "uid": "$uin",
                "qq": "$uin",
                "authst": "$authst"
              },
              "receive": {
                "module": "music.medalHall.MedalReceiveSrv",
                "method": "ReceiveMedal",
                "param": { "MedalID": "$medalId" }
              }
            }
            """.trimIndent()
        try {
            val resp = postGateway(payload)
            val receiveObj = Json.parseToJsonElement(resp).jsonObject["receive"]?.jsonObject
            receiveObj?.get("code")?.jsonPrimitive?.intOrNull == 0
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ApiLogger.w("MusicApiArtistMedal", "receiveArtistMedal failed: medalId=$medalId", e)
            false
        }
    }
