package org.melodist.mobile.hyper

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import org.melodist.mobile.lyricisland.LyricIslandHelper
import org.melodist.mobile.lyricisland.LyricIslandSnapshot

/**
 * 构造 HyperOS 3 超级岛（Focus Notification V3）所需的 `miui.focus.param` JSON 载荷。
 */
internal object HyperFocusV3PayloadBuilder {
    private const val BUSINESS_SCENE = "lyric_display"
    private const val PROTOCOL_VERSION = 1
    private const val ISLAND_PROPERTY_DEFAULT = 1
    private const val PIC_TYPE_PLAIN = 1
    private const val PIC_TYPE_RIGHT_TEXT = 2
    private const val PROGRESS_DEFAULT_COLOR = "#FF3482FF"
    private const val PROGRESS_UNREACH_COLOR = "#333333"
    private const val PROGRESS_MAX = 100
    private const val AOD_TITLE_MAX_UNITS = 16
    private const val ISLAND_LEFT_MAX_UNITS = 12
    private const val ISLAND_RIGHT_MAX_UNITS = 12
    private const val KEY_PIC_APP = "miui.focus.pic_app"
    private const val KEY_PIC_ISLAND = "miui.focus.pic_island"
    private const val KEY_PIC_SMALL_ISLAND = "miui.land.pic_island"

    fun buildParamJson(
        snapshot: LyricIslandSnapshot,
        packageName: String,
        hasIslandArtwork: Boolean,
        accentHex: String = PROGRESS_DEFAULT_COLOR,
    ): String {
        val aodTitle =
            LyricIslandHelper
                .truncateCapsuleText(snapshot.displayLyric, maxUnits = AOD_TITLE_MAX_UNITS)
                .ifBlank { "♪" }
        val (leftLyric, rightLyric) =
            LyricIslandHelper.splitCapsuleText(
                text = snapshot.displayLyric,
                leftMaxUnits = ISLAND_LEFT_MAX_UNITS,
                rightMaxUnits = ISLAND_RIGHT_MAX_UNITS,
            )
        val islandTitle = leftLyric.ifBlank { "♪" }
        val islandRightTitle =
            rightLyric
                .ifBlank {
                    LyricIslandHelper.truncateCapsuleText(
                        snapshot.transLyric.ifBlank { snapshot.songName },
                        maxUnits = ISLAND_RIGHT_MAX_UNITS,
                    )
                }.ifBlank { "♪" }
        val islandPicKey = if (hasIslandArtwork) KEY_PIC_ISLAND else KEY_PIC_APP
        val smallIslandPicKey = if (hasIslandArtwork) KEY_PIC_SMALL_ISLAND else KEY_PIC_APP
        val progress = snapshot.progressPercent.coerceIn(0, PROGRESS_MAX)

        return buildJsonObject {
            putJsonObject("param_v2") {
                put("business", BUSINESS_SCENE)
                put("protocol", PROTOCOL_VERSION)
                put("isShowNotification", true)
                put("enableFloat", false)
                put("updatable", true)
                put("islandFirstFloat", false)
                put("aodTitle", aodTitle)
                put("ticker", snapshot.displayLyric.ifBlank { snapshot.fullLyric })
                put("tickerPic", KEY_PIC_APP)
                putJsonObject("chatInfo") {
                    put("picProfile", islandPicKey)
                    put("title", snapshot.fullLyric)
                    put("content", snapshot.subtitle)
                    put("appIconPkg", packageName)
                }
                if (snapshot.progressPercent >= 0) {
                    putJsonObject("progressInfo") {
                        put("progress", progress)
                        put("colorProgress", accentHex)
                        put("colorProgressEnd", accentHex)
                    }
                }
                putJsonObject("param_island") {
                    put("islandProperty", ISLAND_PROPERTY_DEFAULT)
                    putJsonObject("bigIslandArea") {
                        putJsonObject("imageTextInfoLeft") {
                            put("type", PIC_TYPE_PLAIN)
                            putJsonObject("picInfo") {
                                put("type", PIC_TYPE_PLAIN)
                                put("pic", islandPicKey)
                            }
                            putJsonObject("textInfo") {
                                put("title", islandTitle)
                                put("narrowFont", false)
                            }
                        }
                        putJsonObject("imageTextInfoRight") {
                            put("type", PIC_TYPE_RIGHT_TEXT)
                            putJsonObject("textInfo") {
                                put("title", islandRightTitle)
                                put("narrowFont", false)
                            }
                        }
                    }
                    putJsonObject("smallIslandArea") {
                        putJsonObject("combinePicInfo") {
                            putJsonObject("picInfo") {
                                put("type", PIC_TYPE_PLAIN)
                                put("pic", smallIslandPicKey)
                            }
                            putJsonObject("progressInfo") {
                                put("progress", progress)
                                put("colorReach", accentHex)
                                put("colorUnReach", PROGRESS_UNREACH_COLOR)
                            }
                        }
                    }
                }
            }
        }.toString()
    }
}
