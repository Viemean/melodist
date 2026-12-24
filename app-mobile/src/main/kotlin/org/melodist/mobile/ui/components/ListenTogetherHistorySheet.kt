package org.melodist.mobile.ui.components

import android.widget.Toast
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import org.melodist.model.ListenTogetherHistoryRecord
import org.melodist.playback.ListenTogetherManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import org.melodist.core.ui.R as CoreUiR

private val HOURS_REGEX = Regex("""(\d+)\s*小时""")
private val MINUTES_REGEX = Regex("""(\d+)\s*分钟""")

private data class ListenTogetherHistoryGroup(
    val key: String,
    val latestRecord: ListenTogetherHistoryRecord,
    val lastStartTime: Long,
    val totalMinutes: Long,
    val recordCount: Int,
    val dataIds: List<String>,
)

/**
 * 一起听历史记录底部弹窗，按好友聚合展示最后一起听时间与累计时长，支持直接发起邀请与长按删除。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ListenTogetherHistorySheet(
    onDismiss: () -> Unit,
    onInviteFriend: (ListenTogetherHistoryRecord) -> Unit,
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val sheetState =
        rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
        )

    val records by ListenTogetherManager.historyRecords.collectAsState()
    var isLoading by remember { mutableStateOf(!ListenTogetherManager.hasHistoryCache()) }
    var pendingDeleteGroup by remember { mutableStateOf<ListenTogetherHistoryGroup?>(null) }
    var isDeleting by remember { mutableStateOf(false) }

    val groupedHistory = remember(records) { aggregateListenTogetherHistory(records) }

    LaunchedEffect(Unit) {
        if (!ListenTogetherManager.hasHistoryCache()) {
            isLoading = true
        }
        ListenTogetherManager.getHistory(reqNum = 50)
        isLoading = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight(0.68f)
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_history),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = "一起听历史",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Text(
                    text = "长按记录可删除",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            when {
                isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(28.dp), strokeWidth = 2.5.dp)
                    }
                }

                groupedHistory.isEmpty() -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "暂无一起听历史记录",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        contentPadding = PaddingValues(bottom = 24.dp),
                    ) {
                        items(
                            items = groupedHistory,
                            key = { it.key },
                        ) { group ->
                            ListenTogetherHistoryRow(
                                group = group,
                                onInvite = { onInviteFriend(group.latestRecord) },
                                onLongClick = {
                                    if (group.dataIds.isNotEmpty()) {
                                        pendingDeleteGroup = group
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDeleteGroup?.let { target ->
        val nick = target.latestRecord.friendNick.ifBlank { "该好友" }
        val count = target.dataIds.size
        AlertDialog(
            onDismissRequest = {
                if (!isDeleting) pendingDeleteGroup = null
            },
            title = { Text("删除历史记录") },
            text = {
                Text(
                    if (count > 1) {
                        "确认删除与「$nick」的全部 $count 条一起听记录吗？"
                    } else {
                        "确认删除与「$nick」的这条一起听记录吗？"
                    },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = {
                        coroutineScope.launch {
                            isDeleting = true
                            try {
                                val deletedCount = ListenTogetherManager.deleteHistoryItems(target.dataIds)
                                when {
                                    deletedCount == target.dataIds.size -> {
                                        Toast.makeText(context, "已删除记录", Toast.LENGTH_SHORT).show()
                                        pendingDeleteGroup = null
                                    }

                                    deletedCount > 0 -> {
                                        Toast.makeText(context, "已删除部分记录，其余请稍后重试", Toast.LENGTH_SHORT).show()
                                        pendingDeleteGroup = null
                                    }

                                    else -> {
                                        Toast.makeText(context, "删除失败，请稍后重试", Toast.LENGTH_SHORT).show()
                                    }
                                }
                            } finally {
                                isDeleting = false
                            }
                        }
                    },
                ) {
                    Text(
                        text = if (isDeleting) "删除中..." else "确认删除",
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    enabled = !isDeleting,
                    onClick = { pendingDeleteGroup = null },
                ) {
                    Text("取消")
                }
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ListenTogetherHistoryRow(
    group: ListenTogetherHistoryGroup,
    onInvite: () -> Unit,
    onLongClick: () -> Unit,
) {
    val record = group.latestRecord
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        shape = RoundedCornerShape(14.dp),
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .combinedClickable(
                    onClick = {},
                    onLongClick = onLongClick,
                ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                    Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                contentAlignment = Alignment.Center,
            ) {
                if (record.friendAvatar.isNotBlank()) {
                    AsyncImage(
                        model = record.friendAvatar,
                        contentDescription = record.friendNick,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_person),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }

            Spacer(modifier = Modifier.width(12.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = record.friendNick.ifBlank { "一起听好友" },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(modifier = Modifier.height(2.dp))
                val summary = formatAggregatedSummary(group)
                if (summary.isNotBlank()) {
                    Text(
                        text = summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (record.friendEncUin.isNotBlank()) {
                Spacer(modifier = Modifier.width(10.dp))
                FilledTonalButton(
                    onClick = onInvite,
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                    shape = RoundedCornerShape(10.dp),
                ) {
                    Text(
                        text = record.inviteText.ifBlank { "邀请" },
                        style = MaterialTheme.typography.labelMedium,
                    )
                }
            }
        }
    }
}

private fun aggregateListenTogetherHistory(records: List<ListenTogetherHistoryRecord>): List<ListenTogetherHistoryGroup> {
    if (records.isEmpty()) return emptyList()
    return records
        .groupBy { rec ->
            rec.friendEncUin.ifBlank {
                rec.friendNick.ifBlank { rec.dataId.ifBlank { rec.showId } }
            }
        }.map { (key, items) ->
            val sorted = items.sortedByDescending { it.startTime }
            val latest = sorted.first()
            val totalMinutes = items.sumOf { parseListenDurationMinutes(it.subText) }
            val dataIds = items.map { it.dataId }.filter { it.isNotBlank() }.distinct()
            ListenTogetherHistoryGroup(
                key = key,
                latestRecord = latest,
                lastStartTime = latest.startTime,
                totalMinutes = totalMinutes,
                recordCount = items.size,
                dataIds = dataIds,
            )
        }.sortedByDescending { it.lastStartTime }
}

private fun parseListenDurationMinutes(subText: String): Long {
    if (subText.isBlank()) return 0L
    val hours =
        HOURS_REGEX
            .find(subText)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull() ?: 0L
    val minutes =
        MINUTES_REGEX
            .find(subText)
            ?.groupValues
            ?.getOrNull(1)
            ?.toLongOrNull() ?: 0L
    return hours * 60L + minutes
}

private fun formatAggregatedSummary(group: ListenTogetherHistoryGroup): String {
    val parts = mutableListOf<String>()
    if (group.lastStartTime > 0L) {
        parts.add(formatHistoryDateTime(group.lastStartTime))
    }
    if (group.totalMinutes > 0L) {
        parts.add("共听${formatDurationMinutes(group.totalMinutes)}")
    } else if (group.latestRecord.subText.isNotBlank()) {
        parts.add(group.latestRecord.subText)
    }
    if (group.recordCount > 1) {
        parts.add("${group.recordCount}次")
    }
    return parts.joinToString(" · ")
}

private fun formatDurationMinutes(totalMinutes: Long): String {
    val hours = totalMinutes / 60L
    val minutes = totalMinutes % 60L
    return when {
        hours > 0L && minutes > 0L -> "${hours}小时${minutes}分钟"
        hours > 0L -> "${hours}小时"
        else -> "${minutes}分钟"
    }
}

private fun formatHistoryDateTime(epochSeconds: Long): String {
    val formatter = SimpleDateFormat("MM-dd HH:mm", Locale.getDefault())
    return formatter.format(Date(epochSeconds * 1000L))
}
