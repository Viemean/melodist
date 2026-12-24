package org.melodist.mobile.ui.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import androidx.collection.LruCache
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap

object LocalDirectoryCoverLoader {
    private const val MAX_MEMORY_CACHE_KB = 8 * 1024
    private const val MAX_NEGATIVE_CACHE_ENTRIES = 512

    private val memoryCache =
        object : LruCache<String, Bitmap>(MAX_MEMORY_CACHE_KB) {
            override fun sizeOf(
                key: String,
                value: Bitmap,
            ): Int = (value.allocationByteCount / 1024).coerceAtLeast(1)
        }
    private val negativeCache = ConcurrentHashMap<String, Boolean>()

    fun getCached(path: String): Bitmap? {
        val bmp = memoryCache[path]
        return if (bmp != null && !bmp.isRecycled) bmp else null
    }

    fun isCached(path: String): Boolean = memoryCache[path] != null || negativeCache.containsKey(path)

    private fun markNegative(path: String) {
        if (negativeCache.size >= MAX_NEGATIVE_CACHE_ENTRIES) {
            negativeCache.clear()
        }
        negativeCache[path] = true
    }

    suspend fun loadEmbeddedCover(path: String): Bitmap? =
        withContext(Dispatchers.IO) {
            val existing = memoryCache[path]
            if (existing != null && !existing.isRecycled) {
                return@withContext existing
            }
            if (negativeCache.containsKey(path)) {
                return@withContext null
            }

            val file = File(path)
            if (!file.exists() || !file.isFile || file.length() < 1024L) {
                markNegative(path)
                return@withContext null
            }

            var retriever: MediaMetadataRetriever? = null
            try {
                retriever = MediaMetadataRetriever()
                retriever.setDataSource(path)
                val picture = retriever.embeddedPicture
                if (picture != null && picture.isNotEmpty()) {
                    val options =
                        BitmapFactory.Options().apply {
                            inJustDecodeBounds = true
                        }
                    BitmapFactory.decodeByteArray(picture, 0, picture.size, options)
                    val targetSize = 500
                    var sampleSize = 1
                    while (options.outWidth / (sampleSize * 2) >= targetSize &&
                        options.outHeight / (sampleSize * 2) >= targetSize
                    ) {
                        sampleSize *= 2
                    }
                    val decodeOptions =
                        BitmapFactory.Options().apply {
                            inSampleSize = sampleSize
                            inPreferredConfig = Bitmap.Config.RGB_565
                        }
                    val bitmap = BitmapFactory.decodeByteArray(picture, 0, picture.size, decodeOptions)
                    if (bitmap != null) {
                        memoryCache.put(path, bitmap)
                        bitmap
                    } else {
                        markNegative(path)
                        null
                    }
                } else {
                    markNegative(path)
                    null
                }
            } catch (_: Exception) {
                markNegative(path)
                null
            } finally {
                try {
                    retriever?.release()
                } catch (_: Exception) {
                }
            }
        }

    fun clear() {
        memoryCache.evictAll()
        negativeCache.clear()
    }
}
