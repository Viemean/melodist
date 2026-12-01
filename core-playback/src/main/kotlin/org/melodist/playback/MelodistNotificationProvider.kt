package org.melodist.playback

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import com.google.common.collect.ImmutableList
import org.melodist.core.playback.R

@OptIn(UnstableApi::class)
class MelodistNotificationProvider(
    context: Context,
) : DefaultMediaNotificationProvider(
        context,
        NotificationIdProvider { PlaybackService.NOTIFICATION_ID },
        PlaybackService.CHANNEL_ID,
        androidx.media3.session.R.string.default_notification_channel_name,
    ) {
    init {
        setSmallIcon(R.drawable.ic_notification)
    }

    override fun getMediaButtons(
        session: MediaSession,
        playerCommands: Player.Commands,
        customLayout: ImmutableList<CommandButton>,
        showPauseButton: Boolean,
    ): ImmutableList<CommandButton> {
        val effectiveCommands =
            playerCommands
                .buildUpon()
                .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                .add(Player.COMMAND_SEEK_TO_NEXT)
                .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                .build()
        val defaultButtons = super.getMediaButtons(session, effectiveCommands, customLayout, showPauseButton)

        val prevMatch =
            defaultButtons.firstOrNull {
                it.playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS || it.playerCommand == Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM
            }
        val prevButton =
            CommandButton
                .Builder(CommandButton.ICON_PREVIOUS)
                .setCustomIconResId(R.drawable.ic_media_previous)
                .setPlayerCommand(prevMatch?.playerCommand ?: Player.COMMAND_SEEK_TO_PREVIOUS)
                .setDisplayName(prevMatch?.displayName ?: "上一首")
                .setEnabled(prevMatch?.isEnabled ?: true)
                .build()

        val playPauseMatch =
            defaultButtons.firstOrNull {
                it.playerCommand == Player.COMMAND_PLAY_PAUSE
            }
        val playPauseButton =
            CommandButton
                .Builder(if (showPauseButton) CommandButton.ICON_PAUSE else CommandButton.ICON_PLAY)
                .setCustomIconResId(if (showPauseButton) R.drawable.ic_media_pause else R.drawable.ic_media_play)
                .setPlayerCommand(Player.COMMAND_PLAY_PAUSE)
                .setDisplayName(playPauseMatch?.displayName ?: if (showPauseButton) "暂停" else "播放")
                .setEnabled(playPauseMatch?.isEnabled ?: true)
                .build()

        val nextMatch =
            defaultButtons.firstOrNull {
                it.playerCommand == Player.COMMAND_SEEK_TO_NEXT || it.playerCommand == Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM
            }
        val nextButton =
            CommandButton
                .Builder(CommandButton.ICON_NEXT)
                .setCustomIconResId(R.drawable.ic_media_next)
                .setPlayerCommand(nextMatch?.playerCommand ?: Player.COMMAND_SEEK_TO_NEXT)
                .setDisplayName(nextMatch?.displayName ?: "下一首")
                .setEnabled(nextMatch?.isEnabled ?: true)
                .build()

        val favoriteButton =
            defaultButtons.firstOrNull {
                it.sessionCommand?.customAction == PlaybackService.ACTION_TOGGLE_FAVORITE
            }

        val result = ImmutableList.builder<CommandButton>()
        result.add(prevButton)
        result.add(playPauseButton)
        result.add(nextButton)
        if (favoriteButton != null) {
            result.add(favoriteButton)
        }

        for (button in defaultButtons) {
            if (button !== prevMatch && button !== playPauseMatch && button !== nextMatch && button !== favoriteButton) {
                result.add(button)
            }
        }
        return result.build()
    }
}
