package org.melodist.mobile.ui.components.songlist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.melodist.mobile.ui.components.SongListDeleteType
import org.melodist.mobile.ui.theme.AppMotion
import org.melodist.core.ui.R as CoreUiR

/**
 * 歌曲列表悬浮操作与过滤组件
 */
@Composable
fun SongListFloatingActions(
    visible: Boolean,
    bottomPadding: Dp,
    // 过滤参数
    enableFilter: Boolean = true,
    customFilterClick: (() -> Unit)? = null,
    isFilterExpanded: Boolean,
    filterQuery: String,
    filterFocusRequester: FocusRequester,
    onFilterQueryChange: (String) -> Unit,
    onExpandFilter: () -> Unit,
    onCollapseFilter: () -> Unit,
    onClearFilter: () -> Unit,
    isMultiSelectMode: Boolean,
    isAllSelected: Boolean,
    enableDownload: Boolean,
    deleteType: SongListDeleteType,
    onToggleSelectAll: () -> Unit,
    onBatchDownloadClick: () -> Unit,
    onBatchDeleteClick: () -> Unit,
    onBatchAddClick: () -> Unit,
    onExitMultiSelect: () -> Unit,
    // 常规导航
    onScrollToTop: () -> Unit,
    onLocateCurrentPlaying: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val filterQueryState = rememberTextFieldState(filterQuery)
    val currentFilterQuery by rememberUpdatedState(filterQuery)
    val currentOnFilterQueryChange by rememberUpdatedState(onFilterQueryChange)

    LaunchedEffect(filterQuery) {
        if (filterQueryState.text.toString() != filterQuery) {
            filterQueryState.setTextAndPlaceCursorAtEnd(filterQuery)
        }
    }
    LaunchedEffect(filterQueryState) {
        snapshotFlow { filterQueryState.text }
            .collect {
                val currentText = it.toString()
                if (currentText != currentFilterQuery) {
                    currentOnFilterQueryChange(currentText)
                }
            }
    }
    AnimatedVisibility(
        visible = visible,
        enter =
            fadeIn(
                AppMotion
                    .microEnterSpec(),
            ) +
                scaleIn(
                    AppMotion
                        .microEnterSpec(),
                    initialScale = 0.8f,
                ),
        exit =
            fadeOut(
                AppMotion
                    .microExitSpec(),
            ) +
                scaleOut(
                    AppMotion
                        .microExitSpec(),
                    targetScale = 0.8f,
                ),
        modifier =
            modifier
                .imePadding()
                .padding(end = 16.dp, bottom = bottomPadding),
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(8.dp),
            horizontalAlignment = Alignment.End,
        ) {
            // 最上方：展开式胶囊过滤搜索条 / 过滤按钮
            if (enableFilter && (!isMultiSelectMode || isFilterExpanded || filterQuery.isNotEmpty())) {
                if (customFilterClick == null && isFilterExpanded) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        shadowElevation = 4.dp,
                        tonalElevation = 4.dp,
                        modifier =
                            Modifier
                                .height(40.dp)
                                .widthIn(min = 180.dp, max = 240.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(horizontal = 8.dp),
                        ) {
                            Icon(
                                imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_search),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp),
                            )
                            BasicTextField(
                                state = filterQueryState,
                                lineLimits = TextFieldLineLimits.SingleLine,
                                textStyle =
                                    MaterialTheme.typography.bodyMedium.copy(
                                        color = MaterialTheme.colorScheme.onSurface,
                                    ),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                onKeyboardAction = { onCollapseFilter() },
                                decorator = { innerTextField ->
                                    Box(
                                        modifier =
                                            Modifier
                                                .weight(1f)
                                                .padding(horizontal = 6.dp),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        if (filterQueryState.text.isEmpty()) {
                                            Text(
                                                text = "过滤曲目...",
                                                style = MaterialTheme.typography.bodyMedium,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                            )
                                        }
                                        innerTextField()
                                    }
                                },
                                modifier = Modifier.weight(1f).focusRequester(filterFocusRequester),
                            )
                            if (filterQuery.isNotEmpty()) {
                                IconButton(
                                    onClick = onClearFilter,
                                    modifier = Modifier.size(24.dp),
                                ) {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                                        contentDescription = "清空过滤",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = onCollapseFilter,
                                modifier = Modifier.size(24.dp),
                            ) {
                                Icon(
                                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_down),
                                    contentDescription = "收起过滤",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                } else {
                    SmallFloatingActionButton(
                        onClick = customFilterClick ?: onExpandFilter,
                        containerColor =
                            if (customFilterClick == null && filterQuery.isNotEmpty()) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                        contentColor =
                            if (customFilterClick == null && filterQuery.isNotEmpty()) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        elevation =
                            FloatingActionButtonDefaults.elevation(
                                defaultElevation = 3.dp,
                                pressedElevation = 6.dp,
                            ),
                        modifier = Modifier.requiredSize(40.dp),
                    ) {
                        Icon(
                            imageVector =
                                if (customFilterClick !=
                                    null
                                ) {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_search)
                                } else {
                                    ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_filter_list)
                                },
                            contentDescription = if (customFilterClick != null) "搜索歌曲" else "过滤歌曲",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            if (isMultiSelectMode) {
                // 全选 / 取消全选按钮
                SmallFloatingActionButton(
                    onClick = onToggleSelectAll,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation =
                        FloatingActionButtonDefaults.elevation(
                            defaultElevation = 3.dp,
                            pressedElevation = 6.dp,
                        ),
                    modifier = Modifier.requiredSize(40.dp),
                ) {
                    Icon(
                        imageVector =
                            if (isAllSelected) {
                                ImageVector.vectorResource(
                                    CoreUiR.drawable.ic_rounded_deselect,
                                )
                            } else {
                                ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_select_all)
                            },
                        contentDescription = if (isAllSelected) "取消全选" else "全选",
                        modifier = Modifier.size(20.dp),
                    )
                }

                if (enableDownload) {
                    SmallFloatingActionButton(
                        onClick = onBatchDownloadClick,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        contentColor = MaterialTheme.colorScheme.primary,
                        elevation =
                            FloatingActionButtonDefaults.elevation(
                                defaultElevation = 3.dp,
                                pressedElevation = 6.dp,
                            ),
                        modifier = Modifier.requiredSize(40.dp),
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_download),
                            contentDescription = "批量下载",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                if (deleteType != SongListDeleteType.None) {
                    SmallFloatingActionButton(
                        onClick = onBatchDeleteClick,
                        containerColor = MaterialTheme.colorScheme.errorContainer,
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                        elevation =
                            FloatingActionButtonDefaults.elevation(
                                defaultElevation = 3.dp,
                                pressedElevation = 6.dp,
                            ),
                        modifier = Modifier.requiredSize(40.dp),
                    ) {
                        Icon(
                            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_delete),
                            contentDescription = "批量删除",
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }

                // 添加按钮（二级菜单）
                SmallFloatingActionButton(
                    onClick = onBatchAddClick,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation =
                        FloatingActionButtonDefaults.elevation(
                            defaultElevation = 3.dp,
                            pressedElevation = 6.dp,
                        ),
                    modifier = Modifier.requiredSize(40.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_playlist_add),
                        contentDescription = "批量添加",
                        modifier = Modifier.size(20.dp),
                    )
                }

                // 退出多选按钮
                SmallFloatingActionButton(
                    onClick = onExitMultiSelect,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    elevation =
                        FloatingActionButtonDefaults.elevation(
                            defaultElevation = 3.dp,
                            pressedElevation = 6.dp,
                        ),
                    modifier = Modifier.requiredSize(40.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_close),
                        contentDescription = "退出多选",
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                // 非多选模式：快速返回顶部
                SmallFloatingActionButton(
                    onClick = onScrollToTop,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation =
                        FloatingActionButtonDefaults.elevation(
                            defaultElevation = 3.dp,
                            pressedElevation = 6.dp,
                        ),
                    modifier = Modifier.requiredSize(40.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_up),
                        contentDescription = "返回顶部",
                        modifier = Modifier.size(20.dp),
                    )
                }

                // 非多选模式：定位到当前播放音乐
                SmallFloatingActionButton(
                    onClick = onLocateCurrentPlaying,
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.primary,
                    elevation =
                        FloatingActionButtonDefaults.elevation(
                            defaultElevation = 3.dp,
                            pressedElevation = 6.dp,
                        ),
                    modifier = Modifier.requiredSize(40.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_my_location),
                        contentDescription = "定位当前在播",
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}
