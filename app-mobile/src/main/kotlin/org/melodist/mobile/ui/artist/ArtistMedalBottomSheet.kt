package org.melodist.mobile.ui.artist

import android.content.res.Configuration
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.mobile.ui.components.HideDialogStatusBarEffect
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.model.ArtistMedalInfo
import org.melodist.model.ArtistMedalSummary
import org.melodist.core.ui.R as CoreUiR

private fun mapMedalBtnStateText(btnState: Int): String =
    when (btnState) {
        1 -> "佩戴中"
        2 -> "未佩戴"
        3 -> "加速中"
        4 -> "未加速"
        5 -> "关注后领取"
        6, 7, 8 -> "未领取"
        else -> ""
    }

@Composable
private fun MedalInfoRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtistMedalBottomSheet(
    artistName: String,
    medalInfo: ArtistMedalInfo?,
    isLoading: Boolean,
    isClaiming: Boolean,
    showingAllMedals: Boolean,
    allMedals: List<ArtistMedalSummary>,
    isLoadingAllMedals: Boolean,
    onClaimMedal: (String) -> Unit,
    onOpenAllMedals: () -> Unit,
    onBackToDetail: (() -> Unit)? = null,
    onSelectMedal: (ArtistMedalSummary) -> Unit,
    onDismissRequest: () -> Unit,
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    val landscapeContentHeight = (configuration.screenHeightDp * 0.72f).dp
    val maxDetailHeight = 620.dp
    val maxGridHeight = 520.dp
    val gridColumns = if (isLandscape) 5 else 3

    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
    ) {
        HideDialogStatusBarEffect(hideStatusBar = isLandscape)

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = if (isLandscape) 4.dp else 12.dp),
        ) {
            AnimatedContent(
                targetState = showingAllMedals,
                transitionSpec = {
                    if (targetState) {
                        (
                            fadeIn(AppMotion.microEnterSpec()) +
                                slideInHorizontally(AppMotion.microEnterSpec()) { it / 6 }
                        ) togetherWith (
                            fadeOut(AppMotion.microExitSpec()) +
                                slideOutHorizontally(AppMotion.microExitSpec()) { -it / 6 }
                        )
                    } else {
                        (
                            fadeIn(AppMotion.microEnterSpec()) +
                                slideInHorizontally(AppMotion.microEnterSpec()) { -it / 6 }
                        ) togetherWith (
                            fadeOut(AppMotion.microExitSpec()) +
                                slideOutHorizontally(AppMotion.microExitSpec()) { it / 6 }
                        )
                    }
                },
                label = "ArtistMedalSheetTransition",
            ) { showAll ->
                Column(
                    modifier =
                        when {
                            isLandscape && showAll -> {
                                Modifier
                                    .fillMaxWidth()
                                    .height(landscapeContentHeight)
                            }

                            isLandscape -> {
                                Modifier
                                    .fillMaxWidth()
                                    .height(landscapeContentHeight)
                                    .verticalScroll(rememberScrollState())
                            }

                            showAll -> {
                                Modifier.fillMaxWidth()
                            }

                            else -> {
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = maxDetailHeight)
                                    .verticalScroll(rememberScrollState())
                            }
                        },
                ) {
                    when {
                        showAll -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = if (allMedals.isNotEmpty()) "全部乐迷勋章 (${allMedals.size})" else "全部乐迷勋章",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (onBackToDetail != null) {
                                    TextButton(onClick = onBackToDetail) {
                                        Text("返回")
                                    }
                                }
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            when {
                                isLoadingAllMedals -> {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(160.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                                    }
                                }

                                allMedals.isEmpty() -> {
                                    Box(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .height(140.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = "暂无已获得的乐迷勋章",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }

                                else -> {
                                    LazyVerticalGrid(
                                        columns = GridCells.Fixed(gridColumns),
                                        modifier =
                                            if (isLandscape) {
                                                Modifier
                                                    .fillMaxWidth()
                                                    .weight(1f)
                                            } else {
                                                Modifier
                                                    .fillMaxWidth()
                                                    .heightIn(max = maxGridHeight)
                                            },
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(16.dp),
                                        contentPadding = PaddingValues(bottom = 12.dp),
                                    ) {
                                        items(allMedals, key = { it.medalId }) { item ->
                                            Column(
                                                modifier =
                                                    Modifier
                                                        .fillMaxWidth()
                                                        .clip(RoundedCornerShape(12.dp))
                                                        .clickable { onSelectMedal(item) }
                                                        .padding(vertical = 6.dp, horizontal = 4.dp),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                AlbumArtImage(
                                                    coverUrl = item.picUrl,
                                                    contentDescription = item.name,
                                                    shape = RoundedCornerShape(10.dp),
                                                    modifier = Modifier.size(64.dp),
                                                )
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Text(
                                                    text = item.name,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                    textAlign = TextAlign.Center,
                                                )
                                                Text(
                                                    text = "Lv.${item.level}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary,
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        isLoading -> {
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(140.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                            }
                        }

                        medalInfo == null -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = onOpenAllMedals) {
                                    Text("全部勋章")
                                }
                            }
                            Box(
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .height(100.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "该歌手暂未开放乐迷勋章",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        else -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (medalInfo.picUrl.isNotBlank()) {
                                    AlbumArtImage(
                                        coverUrl = medalInfo.picUrl,
                                        contentDescription = medalInfo.name.ifBlank { artistName },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.size(56.dp),
                                    )
                                } else {
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.size(56.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_military_tech),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(28.dp),
                                            )
                                        }
                                    }
                                }
                                Spacer(modifier = Modifier.width(14.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = medalInfo.name.ifBlank { artistName },
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val currentAccText =
                                        medalInfo.accTitle
                                            .substringBefore("，")
                                            .substringBefore(",")
                                            .trim()
                                    if (currentAccText.isNotBlank()) {
                                        Spacer(modifier = Modifier.height(2.dp))
                                        Text(
                                            text = currentAccText,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.primary,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                TextButton(onClick = onOpenAllMedals) {
                                    Text("全部勋章")
                                }
                            }

                            Spacer(modifier = Modifier.height(16.dp))

                            val levelText =
                                if (medalInfo.level > 0) {
                                    if (medalInfo.sectionAlias.isNotBlank()) {
                                        "Lv.${medalInfo.level} · ${medalInfo.sectionAlias}"
                                    } else {
                                        "Lv.${medalInfo.level}"
                                    }
                                } else {
                                    "未获得"
                                }
                            val fanValueText =
                                medalInfo.proportionText.ifBlank {
                                    if (medalInfo.upperLimit > 0) {
                                        "${medalInfo.currentValue}/${medalInfo.upperLimit}"
                                    } else {
                                        "${medalInfo.currentValue}"
                                    }
                                }
                            val stateText = mapMedalBtnStateText(medalInfo.btnState)

                            MedalInfoRow("勋章等级", levelText)
                            Spacer(modifier = Modifier.height(10.dp))
                            MedalInfoRow("乐迷值", fanValueText)

                            if (medalInfo.upperLimit > 0) {
                                Spacer(modifier = Modifier.height(6.dp))
                                val progress = (medalInfo.currentValue.toFloat() / medalInfo.upperLimit.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }

                            if (stateText.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                MedalInfoRow("状态", stateText)
                            }

                            if (medalInfo.honors.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                MedalInfoRow("称号", medalInfo.honors.joinToString(" · "))
                            }

                            if (medalInfo.countyRankTitle.isNotBlank() && medalInfo.countyRankText.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                MedalInfoRow(medalInfo.countyRankTitle, medalInfo.countyRankText)
                            }

                            if (medalInfo.cityRankTitle.isNotBlank() && medalInfo.cityRankText.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                MedalInfoRow(medalInfo.cityRankTitle, medalInfo.cityRankText)
                            }

                            if (medalInfo.followDate.isNotBlank()) {
                                Spacer(modifier = Modifier.height(10.dp))
                                MedalInfoRow("关注日期", medalInfo.followDate)
                            }

                            if (medalInfo.stats.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(14.dp))
                                Surface(
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Row(
                                        modifier =
                                            Modifier
                                                .fillMaxWidth()
                                                .padding(vertical = 12.dp, horizontal = 8.dp),
                                        horizontalArrangement = Arrangement.SpaceEvenly,
                                    ) {
                                        medalInfo.stats.forEach { stat ->
                                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                                Text(
                                                    text = stat.value,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    fontWeight = FontWeight.Bold,
                                                    color = MaterialTheme.colorScheme.onSurface,
                                                )
                                                Spacer(modifier = Modifier.height(2.dp))
                                                Text(
                                                    text = stat.title,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            val showDisabledClaim = medalInfo.btnState == 5
                            val showEnabledClaim = medalInfo.btnState in 6..8
                            if (showDisabledClaim || showEnabledClaim) {
                                Spacer(modifier = Modifier.height(16.dp))
                                Button(
                                    onClick = { onClaimMedal(medalInfo.medalId) },
                                    enabled = showEnabledClaim && !isClaiming,
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Text(
                                        text =
                                            when {
                                                isClaiming -> "领取中..."
                                                showDisabledClaim -> "关注后领取"
                                                else -> "领取勋章"
                                            },
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(8.dp))
                        }
                    }
                }
            }
        }
    }
}
