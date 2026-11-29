package org.melodist.mobile.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * 顶部双特色卡片容器：窄屏使用横向滑动卡片，宽屏（>= 600dp）自动等分铺满整行。
 */
@Composable
fun AdaptiveHeroCardRow(
    scrollKey: String,
    firstKey: String,
    secondKey: String,
    firstCard: @Composable (Modifier) -> Unit,
    secondCard: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        if (maxWidth >= 600.dp) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                firstCard(Modifier.weight(1f))
                secondCard(Modifier.weight(1f))
            }
        } else {
            val cardWidth = (maxWidth - 44.dp).coerceIn(280.dp, 360.dp)
            val scrollState = remember(scrollKey) { RotatingCardCoordinator.getOrCreateLazyListState(scrollKey) }

            LazyRow(
                state = scrollState,
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = firstKey) {
                    firstCard(Modifier.width(cardWidth))
                }
                item(key = secondKey) {
                    secondCard(Modifier.width(cardWidth))
                }
            }
        }
    }
}
