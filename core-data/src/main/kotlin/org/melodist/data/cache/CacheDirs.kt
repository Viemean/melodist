package org.melodist.data.cache

/**
 * 全仓统一的缓存子目录与特殊保留文件名常量。
 */
object CacheDirs {
    const val IMAGE_CACHE = "image_cache"
    const val COIL_CACHE = "coil_cache"
    const val COVERS = "covers"
    const val LOCAL_COVERS = "local_covers"
    const val WEBDAV = "webdav"

    const val LYRICS = "lyrics"
    const val MATCHED_LYRICS = "matched_lyrics"
    const val CACHED_LYRICS = "cached_lyrics"
    const val LYRIC_OFFSETS_FILE = "lyric_offsets.json"

    const val MEDIA_CACHE = "media_cache"

    val imageBucketDirs: Set<String> =
        setOf(
            IMAGE_CACHE,
            COIL_CACHE,
            LOCAL_COVERS,
            COVERS,
        )

    val lyricBucketItems: Set<String> =
        setOf(
            LYRICS,
            MATCHED_LYRICS,
            CACHED_LYRICS,
            LYRIC_OFFSETS_FILE,
        )

    val preservedCoverDirs: Set<String> =
        setOf(
            COVERS,
            LOCAL_COVERS,
            IMAGE_CACHE,
            MEDIA_CACHE,
        )

    val preservedFiles: Set<String> = setOf(LYRIC_OFFSETS_FILE)
}
