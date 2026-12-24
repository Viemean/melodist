package org.melodist.mobile.ui.artist

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.melodist.model.ArtistTrackVersion
import org.melodist.core.ui.R as CoreUiR

private fun formatTrackVersionLabel(rawName: String): String =
    when (rawName.trim()) {
        "脏版Explicit" -> "脏标版"
        "混音版Remix" -> "混音版"
        "现场版Live" -> "现场版"
        "翻唱Cover" -> "翻唱版"
        else -> rawName.trim()
    }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ArtistVersionFilterSheet(
    versions: List<ArtistTrackVersion>,
    excludedVersionIds: Set<Int>,
    onApply: (Set<Int>) -> Unit,
    onDismissRequest: () -> Unit,
) {
    var pendingIds by remember(versions, excludedVersionIds) { mutableStateOf(excludedVersionIds) }

    ModalBottomSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Text(
                text = "屏蔽歌曲版本",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text =
                    if (pendingIds.isEmpty()) {
                        "勾选不想在歌曲列表中显示的版本"
                    } else {
                        "已选择屏蔽 ${pendingIds.size} 个版本"
                    },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(14.dp))

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                versions.forEach { item ->
                    val isExcluded = item.version in pendingIds
                    FilterChip(
                        selected = isExcluded,
                        onClick = {
                            pendingIds =
                                if (isExcluded) {
                                    pendingIds - item.version
                                } else {
                                    pendingIds + item.version
                                }
                        },
                        label = { Text(formatTrackVersionLabel(item.name)) },
                        leadingIcon =
                            if (isExcluded) {
                                {
                                    Icon(
                                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_visibility_off),
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            } else {
                                null
                            },
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxWidth(),
            ) {
                OutlinedButton(
                    onClick = { pendingIds = emptySet() },
                    enabled = pendingIds.isNotEmpty(),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("重置")
                }
                Button(
                    onClick = {
                        onApply(pendingIds)
                        onDismissRequest()
                    },
                    modifier = Modifier.weight(1f),
                ) {
                    Text("应用")
                }
            }
            Spacer(modifier = Modifier.height(12.dp))
        }
    }
}
