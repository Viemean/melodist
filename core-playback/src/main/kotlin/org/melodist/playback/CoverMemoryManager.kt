package org.melodist.playback

import android.content.Context
import android.util.Log
import coil3.SingletonImageLoader
import org.melodist.model.CoverUrlResolver
import org.melodist.model.Song

/**
 * 封面大图内存管理器。
 * 核心策略：
 * - 内存滑动窗口：播放时仅在内存中保留“前一首、当前首、后一首”共 3 首曲目的大图，多余的大图及时卸载回磁盘；
 * - 连续切换曲目时触发未命中曲目缓存的主动驱逐；
 * - 歌单与专辑详情大图即用即清：退出详情页时定向卸载其大图缓存。
 */
object CoverMemoryManager {
    private const val TAG = "CoverMemoryManager"

    /**
     * 针对指定封面 URL，将其从 Coil 内存缓存中即时卸载释放
     */
    fun evictCoverFromMemory(
        context: Context,
        url: String,
    ) {
        if (url.isBlank()) return
        try {
            val memCache = SingletonImageLoader.get(context).memoryCache ?: return
            val cleanUrl = url.substringBefore('?')
            val keysToRemove = memCache.keys.filter { it.key.contains(cleanUrl) }
            for (key in keysToRemove) {
                memCache.remove(key)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to evict cover from memoryCache: $url", e)
        }
    }

    /**
     * 归一化封面缓存 key：去除查询参数与 CDN 分辨率标记（如 R500x500 / R1200x1200），
     * 避免队列中保存的缩略图 URL 无法匹配播放器实际缓存的大图 key。
     */
    private fun normalizeCoverKey(url: String): String {
        val clean = url.substringBefore('?')
        return CoverUrlResolver.extractRawCdnUrl(clean) ?: clean
    }

    /**
     * 滑动窗口内存裁剪：在内存中严格保留 [prevSong], [currSong], [nextSong] 对应的大图，其余大图移出内存。
     */
    fun trimMemoryWindow(
        context: Context,
        prevSong: Song?,
        currSong: Song?,
        nextSong: Song?,
    ) {
        try {
            val memCache = SingletonImageLoader.get(context).memoryCache ?: return
            val activeSongs = listOfNotNull(prevSong, currSong, nextSong)
            val keepKeys =
                activeSongs
                    .flatMap { song ->
                        listOfNotNull(
                            song.rawCoverUrl.takeIf { it.isNotBlank() }?.let(::normalizeCoverKey),
                            song.coverUrl.takeIf { it.isNotBlank() }?.let(::normalizeCoverKey),
                        )
                    }.filter { it.isNotBlank() }
                    .toSet()

            val keysToEvict =
                memCache.keys.filter { key ->
                    val keyStr = key.key
                    val isRawOrLarge =
                        keyStr.contains("cover_raw_") ||
                            keyStr.contains("webdav_raw_") ||
                            keyStr.contains("M000") ||
                            keyStr.contains("R1200x1200")
                    if (!isRawOrLarge) return@filter false
                    val normalizedKey = normalizeCoverKey(keyStr)
                    keepKeys.none { keep -> normalizedKey.contains(keep) }
                }

            for (k in keysToEvict) {
                memCache.remove(k)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to trim memory cache window", e)
        }
    }
}
