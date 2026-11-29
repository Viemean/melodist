package org.melodist.mobile.util

import org.melodist.data.RawCoverHelper
import org.melodist.model.Song
import org.melodist.playback.PlaybackManager

/**
 * 移动端封面缓存与网络策略解析器
 */
object MobileCoverCacheResolver {
    /**
     * 根据当前移动端网络环境与原图缓存状态，计算用于播放界面的候选封面列表：
     * - 移动网络下无原图缓存：最大加载 1200 分辨率，回退 800 -> 500；
     * - 移动网络下已有原图缓存：直接加载原图；
     * - WiFi 或有线网络下：首选原图直出。
     */
    fun resolveCandidates(song: Song?): List<String> {
        if (song == null) return emptyList()
        val isCellular = PlaybackManager.isCellularNetwork()
        return song.resolvePlayerCoverCandidates(isCellular = isCellular)
    }

    /**
     * 莫奈取色候选链：
     * - 500x500 缩略图：优先复用歌曲列表与抽屉已缓存的缩略图，避免重复网络请求并降低解码开销；
     * - 1200x1200 播放器大图：若 500 图像未能解析则回退至播放器常规大图。
     */
    fun resolvePaletteCandidates(song: Song?): List<String> {
        if (song == null) return emptyList()
        val url = song.coverUrl
        if (url.isBlank()) return emptyList()

        val isLocal = url.startsWith("/") || url.startsWith("file://")
        if (isLocal) {
            val matchingRaw = song.rawCoverUrl.takeIf { it.isNotBlank() } ?: RawCoverHelper.findMatchingRawCoverUrl(url)
            return if (!matchingRaw.isNullOrBlank() && matchingRaw != url) {
                listOf(matchingRaw, url)
            } else {
                listOf(url)
            }
        }

        val url500 =
            org.melodist.model.CoverUrlResolver
                .replaceDimension(url, 500)
        val url1200 =
            org.melodist.model.CoverUrlResolver
                .replaceDimension(url, 1200)

        return if (url500 == url1200) {
            listOf(url)
        } else {
            listOf(url500, url1200)
        }
    }
}
