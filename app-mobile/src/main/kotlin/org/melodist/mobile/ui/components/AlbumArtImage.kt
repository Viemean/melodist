package org.melodist.mobile.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import org.melodist.api.MusicApiService
import org.melodist.api.MusicApiVisual
import org.melodist.api.getSongVisualMid
import org.melodist.core.ui.R as CoreUiR

/**
 * 统一风格的专辑封面展示组件。
 * 包含圆角边框与阴影效果；
 * 支持多清晰度候选列表 (candidates) 与自动降级重试；
 * 支持针对无专辑封面单曲自动异步解析视觉 MID (Visual MID)；
 * 配置 FilterQuality.Medium 抗锯齿滤波；
 * 默认关闭 crossfade，仅当 elevation > 0 时配置阴影参数。
 */
@Composable
fun AlbumArtImage(
    coverUrl: String?,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    candidates: List<String>? = null,
    songMid: String? = null,
    shape: Shape = RoundedCornerShape(10.dp),
    elevation: Dp = 8.dp,
    border: BorderStroke? = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
    placeholderIconSize: Dp = 28.dp,
    crossfade: Boolean = false,
    targetSizePx: Int? = null,
    spotColor: Color = Color.Black.copy(alpha = 0.45f),
    ambientColor: Color = Color.Black.copy(alpha = 0.25f),
    placeholderContent: (@Composable () -> Unit)? = null,
) {
    val context = LocalContext.current

    var dynamicVisualMid by remember(songMid) {
        mutableStateOf(
            if (!songMid.isNullOrBlank()) {
                MusicApiVisual.getCachedVisualMid(songMid).orEmpty()
            } else {
                ""
            },
        )
    }

    LaunchedEffect(songMid, coverUrl, candidates) {
        if (coverUrl.isNullOrBlank() &&
            candidates.isNullOrEmpty() &&
            dynamicVisualMid.isBlank() &&
            !songMid.isNullOrBlank() &&
            !songMid.startsWith("webdav_") &&
            !songMid.startsWith("local_")
        ) {
            val vsMid = MusicApiService().getSongVisualMid(songMid)
            if (!vsMid.isNullOrBlank()) {
                dynamicVisualMid = vsMid
            }
        }
    }

    val candidateList =
        remember(coverUrl, candidates, dynamicVisualMid) {
            val list = mutableListOf<String>()
            if (!candidates.isNullOrEmpty()) {
                candidates.forEach { c ->
                    if (c.isNotBlank() && !list.contains(c)) list.add(c)
                }
            } else if (!coverUrl.isNullOrBlank()) {
                list.add(coverUrl)
            } else if (dynamicVisualMid.isNotBlank()) {
                list.addAll(MusicApiVisual.getSingleCoverCandidates(dynamicVisualMid))
            }
            list
        }

    var candidateIndex by remember(candidateList) { mutableIntStateOf(0) }
    val effectiveUrl = candidateList.getOrNull(candidateIndex)

    val surfaceModifier =
        if (elevation > 0.dp) {
            modifier.shadow(
                elevation = elevation,
                shape = shape,
                spotColor = spotColor,
                ambientColor = ambientColor,
            )
        } else {
            modifier
        }

    Surface(
        modifier = surfaceModifier,
        shape = shape,
        border = border,
        color = MaterialTheme.colorScheme.surfaceVariant,
    ) {
        if (effectiveUrl.isNullOrBlank()) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                if (placeholderContent != null) {
                    placeholderContent()
                } else {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_music_note),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.size(placeholderIconSize),
                    )
                }
            }
        } else {
            val lastMemoryCacheKeyRef = remember(songMid ?: effectiveUrl) { MemoryCacheKeyRef() }

            val imageRequest =
                remember(effectiveUrl, crossfade, targetSizePx) {
                    ImageRequest
                        .Builder(context)
                        .data(effectiveUrl)
                        .crossfade(crossfade)
                        .apply {
                            if (targetSizePx != null && targetSizePx > 0) {
                                size(targetSizePx, targetSizePx)
                            }
                            lastMemoryCacheKeyRef.value?.let {
                                placeholderMemoryCacheKey(it)
                            }
                        }.precision(coil3.size.Precision.INEXACT)
                        .build()
                }

            AsyncImage(
                model = imageRequest,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                filterQuality = FilterQuality.Medium,
                onSuccess = { state ->
                    lastMemoryCacheKeyRef.value = state.result.memoryCacheKey
                },
                onError = {
                    if (candidateIndex < candidateList.size) {
                        candidateIndex++
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

private class MemoryCacheKeyRef(
    var value: coil3.memory.MemoryCache.Key? = null,
)
