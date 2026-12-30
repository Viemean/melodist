package org.melodist.playback

import android.net.Uri
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import org.melodist.api.MusicApiService
import org.melodist.model.AudioQualityTier
import org.melodist.model.Song
import java.io.File

class PlaybackMediaLoaderTest {
    private val fakeApiService = MusicApiService()

    @Test
    fun `buildMediaItem configures uri, id and cache key`() {
        val song =
            Song(
                songId = 101L,
                songMid = "test_mid_1",
                name = "Test Track",
                singer = "Artist",
            )
        val testUri = Uri.parse("https://example.com/audio.flac")
        val item = PlaybackMediaLoader.buildMediaItem(testUri, song, AudioQualityTier.HiRes)

        assertEquals("test_mid_1", item.mediaId)
        if (testUri != null) {
            assertEquals(testUri, item.localConfiguration?.uri)
            assertEquals(MediaCacheManager.getCacheKey(song.songMid, AudioQualityTier.HiRes), item.localConfiguration?.customCacheKey)
        }
    }

    @Test
    fun `resolveTarget returns LocalFile when audio file exists`(
        @TempDir tempDir: File,
    ) = runBlocking {
        val audioFile = File(tempDir, "sample.flac").apply { writeBytes(ByteArray(2048)) }
        val song =
            Song(
                songId = 1L,
                songMid = "local_track_1",
                name = "Local Song",
                singer = "Local Artist",
                localFilePath = audioFile.absolutePath,
                currentTier = AudioQualityTier.HiRes,
            )

        val result =
            PlaybackMediaLoader.resolveTarget(
                context = null,
                song = song,
                targetTier = AudioQualityTier.HiRes,
                apiService = fakeApiService,
                isSongFavorite = { false },
            )

        assertTrue(result is PlaybackTargetResult.LocalFile)
        val local = result as PlaybackTargetResult.LocalFile
        assertEquals(audioFile.absolutePath, local.localFile.absolutePath)
        assertEquals(AudioQualityTier.HiRes, local.actualTier)
    }

    @Test
    fun `resolveTarget returns Failure for missing local audio without proxy`() =
        runBlocking {
            val song =
                Song(
                    songId = 2L,
                    songMid = "local_missing",
                    name = "Missing Song",
                    singer = "Local Artist",
                    localFilePath = "/non/existent/path.flac",
                )

            val result =
                PlaybackMediaLoader.resolveTarget(
                    context = null,
                    song = song,
                    targetTier = AudioQualityTier.Standard,
                    apiService = fakeApiService,
                    isSongFavorite = { false },
                )

            assertTrue(result is PlaybackTargetResult.Failure)
            val failure = result as PlaybackTargetResult.Failure
            assertEquals(false, failure.allowRetry)
        }

    @Test
    fun `resolveTarget ignores prefetchedUrlInfo when cached tier mismatches targetTier`() =
        runBlocking {
            val song =
                Song(
                    songId = 3L,
                    songMid = "online_mismatch_mid",
                    name = "Online Song",
                    singer = "Artist",
                    isUnavailable = true,
                )
            val mismatchedPrefetch =
                song.songMid to
                    org.melodist.api.QualityResult(
                        url = "https://example.com/hq.mp3",
                        tier = AudioQualityTier.HQ,
                        badge = "HQ",
                    )

            val result =
                PlaybackMediaLoader.resolveTarget(
                    context = null,
                    song = song,
                    targetTier = AudioQualityTier.HiRes,
                    apiService = fakeApiService,
                    isSongFavorite = { false },
                    prefetchedUrlInfo = mismatchedPrefetch,
                )

            // Because prefetched HQ tier mismatches requested HiRes tier, it must fall through to unavailable check
            assertTrue(result is PlaybackTargetResult.Failure)
        }

    @Test
    fun `resolveTarget reports network error when prefetched or api result marks isNetworkError`() =
        runBlocking {
            val song =
                Song(
                    songId = 4L,
                    songMid = "online_net_err_mid",
                    name = "Offline Song",
                    singer = "Artist",
                )
            val networkErrorPrefetch =
                song.songMid to
                    org.melodist.api.QualityResult(
                        url = null,
                        tier = AudioQualityTier.HQ,
                        badge = "解析失败",
                        isNetworkError = true,
                    )

            val result =
                PlaybackMediaLoader.resolveTarget(
                    context = null,
                    song = song,
                    targetTier = AudioQualityTier.HQ,
                    apiService = fakeApiService,
                    isSongFavorite = { false },
                    prefetchedUrlInfo = networkErrorPrefetch,
                )

            assertTrue(result is PlaybackTargetResult.Failure)
            val failure = result as PlaybackTargetResult.Failure
            assertTrue(failure.isNetworkError)
            assertTrue(failure.allowRetry)
        }

    @Test
    fun `resolveTarget classifies real OkHttp IOException as network error instead of VIP restriction`() =
        runBlocking {
            val offlineClient =
                okhttp3.OkHttpClient
                    .Builder()
                    .addInterceptor {
                        throw java.net.UnknownHostException("Unable to resolve host \"u.y.qq.com\"")
                    }.build()
            val offlineApi = MusicApiService(client = offlineClient)
            val song =
                Song(
                    songId = 5L,
                    songMid = "001IGe9H11UXeG",
                    name = "My Jealousy (Original ver)",
                    singer = "3rd Coast",
                )

            val normalResult =
                PlaybackMediaLoader.resolveTarget(
                    context = null,
                    song = song,
                    targetTier = AudioQualityTier.HQ,
                    apiService = offlineApi,
                    isSongFavorite = { false },
                    forceTrial = false,
                )
            assertTrue(normalResult is PlaybackTargetResult.Failure)
            val normalFailure = normalResult as PlaybackTargetResult.Failure
            assertTrue(normalFailure.isNetworkError)
            assertTrue(normalFailure.allowRetry)

            val trialResult =
                PlaybackMediaLoader.resolveTarget(
                    context = null,
                    song = song,
                    targetTier = AudioQualityTier.Standard,
                    apiService = offlineApi,
                    isSongFavorite = { false },
                    forceTrial = true,
                )
            assertTrue(trialResult is PlaybackTargetResult.Failure)
            val trialFailure = trialResult as PlaybackTargetResult.Failure
            assertTrue(trialFailure.isNetworkError)
            assertTrue(trialFailure.allowRetry)
        }
}
