package org.melodist.mobile.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.unit.Dp
import coil3.compose.AsyncImage
import org.melodist.core.ui.R as CoreUiR

/**
 * 圆形用户头像组件，链接为空时展示默认占位图标。
 */
@Composable
fun UserAvatarImage(
    url: String,
    size: Dp,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
    placeholderBackground: Color = MaterialTheme.colorScheme.surfaceContainerHighest,
    placeholderTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    fallbackIcon: ImageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
    fallbackIconScale: Float = 0.55f,
) {
    Box(
        modifier =
            modifier
                .size(size)
                .clip(CircleShape)
                .background(placeholderBackground),
        contentAlignment = Alignment.Center,
    ) {
        if (url.isNotBlank()) {
            AsyncImage(
                model = url,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Icon(
                imageVector = fallbackIcon,
                contentDescription = null,
                tint = placeholderTint,
                modifier = Modifier.size(size * fallbackIconScale),
            )
        }
    }
}
