package org.melodist.data.cache

import android.content.ComponentCallbacks2
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MemoryCacheRegistryTest {
    @Test
    fun `clearAll invokes registered callbacks without propagating exceptions`() {
        var clearedA = false
        var clearedB = false
        MemoryCacheRegistry.register("test_faulty", onClear = { error("boom") })
        MemoryCacheRegistry.register("test_a", onClear = { clearedA = true })
        MemoryCacheRegistry.register("test_b", onClear = { clearedB = true })

        MemoryCacheRegistry.clearAll()

        assertTrue(clearedA)
        assertTrue(clearedB)
    }

    @Test
    fun `trimMemory triggers default clear only at background level or higher`() {
        var count = 0
        MemoryCacheRegistry.register("test_trim", onClear = { count++ })

        MemoryCacheRegistry.trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertEquals(0, count)

        MemoryCacheRegistry.trimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(1, count)
    }

    @Test
    fun `CacheDirs buckets cover expected directories`() {
        assertTrue(CacheDirs.IMAGE_CACHE in CacheDirs.imageBucketDirs)
        assertTrue(CacheDirs.COVERS in CacheDirs.imageBucketDirs)
        assertTrue(CacheDirs.MATCHED_LYRICS in CacheDirs.lyricBucketItems)
        assertTrue(CacheDirs.CACHED_LYRICS in CacheDirs.lyricBucketItems)
        assertTrue(CacheDirs.LYRIC_OFFSETS_FILE in CacheDirs.preservedFiles)
    }
}
