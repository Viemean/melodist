package org.melodist.tv.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.melodist.api.MusicApiService
import org.melodist.api.getSongVisualMid
import org.melodist.model.CoverUrlResolver
import org.melodist.tv.ui.theme.rememberIsLowPerformanceTv

private const val COVER_DIMENSION_LOW_RAM = 800
private const val COVER_DIMENSION_STANDARD = 1200

/**
 * 支持多分辨率降级与边缘安全裁切的封面组件
 */
@Composable
fun MelodistAsyncImage(
    coverUrl: String,
    albumMid: String = "",
    artistMid: String = "",
    visualMid: String = "",
    songMid: String = "",
    contentDescription: String? = null,
    modifier: Modifier = Modifier,
    shape: Shape? = null,
    bleedCrop: Boolean = false,
    contentScale: ContentScale = ContentScale.Crop,
    filterQuality: FilterQuality = FilterQuality.High,
    preferRawCover: Boolean = false,
    decodeSizePx: Int? = null,
    errorContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current
    val isLowPerformanceTv = rememberIsLowPerformanceTv()
    var dynamicVisualMid by remember(songMid) { mutableStateOf("") }
    var lastSuccessPainter by remember { mutableStateOf<Painter?>(null) }
    var resolvedRawLocalCover by remember(coverUrl, preferRawCover) { mutableStateOf<String?>(null) }

    LaunchedEffect(coverUrl, preferRawCover) {
        val isLocalFile = coverUrl.startsWith("/") || coverUrl.startsWith("file://")
        resolvedRawLocalCover =
            if (preferRawCover && isLocalFile && coverUrl.isNotBlank()) {
                val normalized = if (coverUrl.startsWith("/")) "file://$coverUrl" else coverUrl
                withContext(Dispatchers.IO) {
                    org.melodist.data.RawCoverHelper
                        .findMatchingRawCoverUrl(normalized)
                }
            } else {
                null
            }
    }

    LaunchedEffect(songMid, coverUrl, albumMid, visualMid) {
        if (coverUrl.isBlank() &&
            albumMid.isBlank() &&
            visualMid.isBlank() &&
            dynamicVisualMid.isBlank() &&
            songMid.isNotBlank() &&
            !songMid.startsWith("webdav_")
        ) {
            val vsMid = MusicApiService().getSongVisualMid(songMid)
            if (!vsMid.isNullOrBlank()) {
                dynamicVisualMid = vsMid
            }
        }
    }

    val effectiveVisualMid = visualMid.ifBlank { dynamicVisualMid }

    val candidates =
        remember(coverUrl, albumMid, artistMid, effectiveVisualMid, resolvedRawLocalCover, isLowPerformanceTv) {
            val list = mutableListOf<String>()
            val isLocalFile = coverUrl.startsWith("/") || coverUrl.startsWith("file://")
            if (isLocalFile && coverUrl.isNotBlank()) {
                val normalized = if (coverUrl.startsWith("/")) "file://$coverUrl" else coverUrl
                val rawCandidate = resolvedRawLocalCover
                if (!rawCandidate.isNullOrBlank() && rawCandidate != normalized) {
                    list.add(rawCandidate)
                }
                list.add(normalized)
            } else {
                // 3GB 及以上设备统一请求 1200x1200 封面以复用磁盘缓存；低内存设备回退 800x800 减轻解码压力
                if (coverUrl.isNotBlank()) {
                    val targetDimension =
                        if (isLowPerformanceTv) COVER_DIMENSION_LOW_RAM else COVER_DIMENSION_STANDARD
                    val upgraded = CoverUrlResolver.upgradeTvCoverUrl(coverUrl, targetDimension)
                    if (upgraded != coverUrl) {
                        list.add(upgraded)
                    }
                }
                if (albumMid.isNotBlank()) {
                    list.addAll(MusicApiService.getAlbumCoverCandidates(albumMid).filter { !list.contains(it) })
                }
                if (coverUrl.isNotBlank() && !list.contains(coverUrl)) {
                    list.add(coverUrl)
                }
                if (effectiveVisualMid.isNotBlank()) {
                    list.addAll(MusicApiService.getSingleCoverCandidates(effectiveVisualMid).filter { !list.contains(it) })
                }
                if (artistMid.isNotBlank()) {
                    list.addAll(MusicApiService.getArtistAvatarCandidates(artistMid).filter { !list.contains(it) })
                }
            }
            list
        }

    var candidateIndex by remember(candidates) { mutableIntStateOf(0) }
    var hasFailedAll by remember(candidates) { mutableStateOf(false) }
    val currentUrl = candidates.getOrNull(candidateIndex).orEmpty()

    if (!hasFailedAll && currentUrl.isNotEmpty()) {
        val finalModifier =
            remember(modifier, shape, bleedCrop) {
                var m = modifier
                if (shape != null) {
                    m = m.clip(shape)
                }
                if (bleedCrop) {
                    m =
                        m.graphicsLayer {
                            scaleX = 1.05f
                            scaleY = 1.05f
                        }
                }
                m
            }

        val imageRequest =
            remember(currentUrl, decodeSizePx) {
                ImageRequest
                    .Builder(context)
                    .data(currentUrl)
                    .apply {
                        if (decodeSizePx != null && decodeSizePx > 0) {
                            size(decodeSizePx, decodeSizePx)
                        }
                    }.crossfade(false)
                    .precision(coil3.size.Precision.INEXACT)
                    .build()
            }

        var isCurrentLoaded by remember(currentUrl) { mutableStateOf(false) }

        Box(
            modifier = finalModifier,
            contentAlignment = Alignment.Center,
        ) {
            val previous = lastSuccessPainter
            if (!isCurrentLoaded && previous != null) {
                Image(
                    painter = previous,
                    contentDescription = null,
                    contentScale = contentScale,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                modifier = Modifier.fillMaxSize(),
                contentScale = contentScale,
                filterQuality = filterQuality,
                onState = { state ->
                    if (state is AsyncImagePainter.State.Success) {
                        (state.result.image as? coil3.BitmapImage)?.bitmap?.setHasMipMap(true)
                        lastSuccessPainter = state.painter
                        isCurrentLoaded = true
                    } else if (state is AsyncImagePainter.State.Error) {
                        if (candidateIndex + 1 < candidates.size) {
                            candidateIndex++
                        } else {
                            hasFailedAll = true
                        }
                    }
                },
            )
        }
    } else if (errorContent != null) {
        val fallbackModifier =
            remember(modifier, shape) {
                var m = modifier
                if (shape != null) {
                    m = m.clip(shape)
                }
                m
            }
        androidx.compose.foundation.layout.Box(
            modifier = fallbackModifier,
            contentAlignment = androidx.compose.ui.Alignment.Center,
        ) {
            errorContent()
        }
    }
}
