package org.melodist.ui.cover

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

/**
 * 为无专辑封面的在线单曲异步解析视觉 MID。
 */
@Composable
fun rememberResolvedVisualMid(
    songMid: String?,
    shouldFetch: Boolean,
    cachedLookup: (String) -> String?,
    remoteFetcher: suspend (String) -> String?,
): String {
    val currentCachedLookup by rememberUpdatedState(cachedLookup)
    val currentRemoteFetcher by rememberUpdatedState(remoteFetcher)
    val isOnlineSongMid =
        !songMid.isNullOrBlank() &&
            !songMid.startsWith("webdav_") &&
            !songMid.startsWith("local_")

    var dynamicVisualMid by remember(songMid) {
        mutableStateOf(
            if (isOnlineSongMid) {
                currentCachedLookup(songMid).orEmpty()
            } else {
                ""
            },
        )
    }

    LaunchedEffect(songMid, shouldFetch) {
        if (shouldFetch && dynamicVisualMid.isBlank() && isOnlineSongMid) {
            val fetched = currentRemoteFetcher(songMid)
            if (!fetched.isNullOrBlank()) {
                dynamicVisualMid = fetched
            }
        }
    }

    return dynamicVisualMid
}
