package org.melodist.tv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Border
import androidx.tv.material3.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import org.melodist.model.Song
import org.melodist.tv.ui.theme.MelodistColors
import org.melodist.tv.ui.theme.MelodistShapes
import java.util.Locale

/**
 * 电视端媒体详情单曲项组件。
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun TvPlaylistSongItem(
    index: Int,
    song: Song,
    isPlaying: Boolean,
    leftFocusTarget: FocusRequester? = null,
    modifier: Modifier = Modifier,
    onClick: () -> Unit = {},
    onLongClick: () -> Unit = {},
) {
    Card(
        onClick = onClick,
        onLongClick = if (song.canShowArtistAlbumDialog) onLongClick else null,
        modifier =
            modifier
                .fillMaxWidth()
                .height(68.dp)
                .then(
                    if (leftFocusTarget != null) {
                        Modifier.focusProperties {
                            left = leftFocusTarget
                        }
                    } else {
                        Modifier
                    },
                ),
        shape =
            CardDefaults.shape(
                shape = MelodistShapes.ButtonCorner,
                focusedShape = MelodistShapes.ButtonCorner,
            ),
        colors =
            CardDefaults.colors(
                containerColor = Color.Transparent,
                focusedContainerColor = Color.White,
                contentColor = if (isPlaying) MelodistColors.AccentGreen else Color.White,
                focusedContentColor = Color.Black,
            ),
        border =
            CardDefaults.border(
                border =
                    Border(
                        border = BorderStroke(0.dp, Color.Transparent),
                        shape = MelodistShapes.ButtonCorner,
                    ),
                focusedBorder =
                    Border(
                        border = BorderStroke(2.5.dp, MelodistColors.FocusTeal),
                        shape = MelodistShapes.ButtonCorner,
                    ),
            ),
        scale =
            CardDefaults.scale(
                focusedScale = 1.02f,
            ),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val rowTextColor =
                when {
                    isPlaying -> MelodistColors.AccentGreen
                    song.isUnavailable -> LocalContentColor.current.copy(alpha = 0.45f)
                    else -> LocalContentColor.current
                }

            Text(
                text = String.format(Locale.US, "%02d", index),
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = rowTextColor,
                modifier = Modifier.width(44.dp),
            )

            Text(
                text = if (song.isUnavailable) "${song.name} (已下架)" else song.name,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = rowTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(0.45f)
                        .padding(end = 12.dp),
            )

            Text(
                text = song.singer.ifBlank { "群星" },
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = rowTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier =
                    Modifier
                        .weight(0.28f)
                        .padding(end = 12.dp),
            )

            Text(
                text = song.album.ifBlank { "单曲" },
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = rowTextColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(0.27f),
            )
        }
    }
}
