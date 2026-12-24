package org.melodist.mobile.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.melodist.mobile.ui.components.AlbumArtImage
import org.melodist.model.SmartBoxDirectItem
import org.melodist.model.SmartBoxDirectType
import org.melodist.model.SmartBoxHintItem
import org.melodist.model.SmartBoxResult
import org.melodist.core.ui.R as CoreUiR

@Composable
internal fun SearchSuggestionsList(
    smartBoxResult: SmartBoxResult,
    query: String,
    bottomPadding: Dp,
    onSelectDirectItem: (SmartBoxDirectItem) -> Unit,
    onSelectSuggestion: (String) -> Unit,
) {
    val highlightColor = MaterialTheme.colorScheme.primary
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding =
            PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 4.dp,
                bottom = bottomPadding + 16.dp,
            ),
    ) {
        if (smartBoxResult.directItems.isNotEmpty()) {
            itemsIndexed(
                items = smartBoxResult.directItems,
                key = { index, item -> "direct_${index}_${item.type}_${item.mid}_${item.id}" },
            ) { _, item ->
                SmartBoxDirectRow(
                    item = item,
                    onClick = { onSelectDirectItem(item) },
                )
            }
        }

        itemsIndexed(
            items = smartBoxResult.hints,
            key = { index, item -> "hint_${index}_${item.hint}" },
        ) { _, item ->
            val annotated =
                remember(item.hint, item.highlightedHint, query, highlightColor) {
                    buildHighlightedSuggestionText(
                        hint = item.hint,
                        highlightedHint = item.highlightedHint,
                        query = query,
                        highlightColor = highlightColor,
                    )
                }
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSelectSuggestion(item.hint) }
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_search),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = annotated,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SmartBoxDirectRow(
    item: SmartBoxDirectItem,
    onClick: () -> Unit,
) {
    val badgeText =
        when (item.type) {
            SmartBoxDirectType.SINGER -> "歌手"
            SmartBoxDirectType.ALBUM -> "专辑"
            SmartBoxDirectType.SONG -> "单曲"
            SmartBoxDirectType.OTHER -> ""
        }
    val shape = if (item.type == SmartBoxDirectType.SINGER) CircleShape else RoundedCornerShape(8.dp)

    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AlbumArtImage(
            coverUrl = item.coverUrl,
            contentDescription = item.title,
            shape = shape,
            elevation = 2.dp,
            placeholderIconSize = 20.dp,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (badgeText.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(4.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                    ) {
                        Text(
                            text = badgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
                        )
                    }
                }
            }
            if (item.subtitle.isNotBlank()) {
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = item.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(
            imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_keyboard_arrow_right),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(18.dp),
        )
    }
}

private val EM_TAG_REGEX = Regex("""<em>(.*?)</em>""", RegexOption.IGNORE_CASE)

private fun buildHighlightedSuggestionText(
    hint: String,
    highlightedHint: String,
    query: String,
    highlightColor: Color,
): AnnotatedString =
    buildAnnotatedString {
        if (highlightedHint.contains("<em>", ignoreCase = true)) {
            var cursor = 0
            for (match in EM_TAG_REGEX.findAll(highlightedHint)) {
                if (match.range.first > cursor) {
                    append(highlightedHint.substring(cursor, match.range.first))
                }
                withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.SemiBold)) {
                    append(match.groupValues[1])
                }
                cursor = match.range.last + 1
            }
            if (cursor < highlightedHint.length) {
                append(highlightedHint.substring(cursor))
            }
            return@buildAnnotatedString
        }

        val needle = query.trim()
        if (needle.isNotEmpty()) {
            val matchIndex = hint.indexOf(needle, ignoreCase = true)
            if (matchIndex >= 0) {
                append(hint.substring(0, matchIndex))
                withStyle(SpanStyle(color = highlightColor, fontWeight = FontWeight.SemiBold)) {
                    append(hint.substring(matchIndex, matchIndex + needle.length))
                }
                append(hint.substring(matchIndex + needle.length))
                return@buildAnnotatedString
            }
        }

        append(hint)
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SearchHistoryPanel(
    historyKeywords: List<String>,
    onClearHistory: () -> Unit,
    onSelectKeyword: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (historyKeywords.isNotEmpty()) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "搜索历史",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                IconButton(
                    onClick = onClearHistory,
                    modifier = Modifier.size(36.dp),
                ) {
                    Icon(
                        imageVector = ImageVector.vectorResource(CoreUiR.drawable.ic_rounded_delete_outline),
                        contentDescription = "清除搜索记录",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            Spacer(modifier = Modifier.height(10.dp))
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                historyKeywords.forEach { keyword ->
                    Surface(
                        modifier =
                            Modifier
                                .clip(RoundedCornerShape(16.dp))
                                .clickable { onSelectKeyword(keyword) },
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        shape = RoundedCornerShape(16.dp),
                    ) {
                        Text(
                            text = keyword,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    } else {
        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "输入歌曲名、歌手、歌单或专辑开始搜索",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            )
        }
    }
}
