package org.melodist.playback

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PlaybackExoPlayerPipelineTest {
    @Test
    fun `skips attach reload before USB device is opened`() {
        val state = UsbPipelineState(hasUsbAudioSink = true, activeUsbDeviceId = null)
        assertEquals(
            PipelineReloadAction.SKIP,
            PlaybackExoPlayerPipeline.decideReloadAction(state, desiredUsbDeviceId = null),
        )
    }

    @Test
    fun `reloads immediately once USB device opens and skips duplicate attach`() {
        val beforeOpen = UsbPipelineState(hasUsbAudioSink = true, activeUsbDeviceId = null)
        assertEquals(
            PipelineReloadAction.RELOAD_MEDIA_ITEM,
            PlaybackExoPlayerPipeline.decideReloadAction(beforeOpen, desiredUsbDeviceId = 1002),
        )

        val afterOpen = beforeOpen.copy(activeUsbDeviceId = 1002)
        assertEquals(
            PipelineReloadAction.SKIP,
            PlaybackExoPlayerPipeline.decideReloadAction(afterOpen, desiredUsbDeviceId = 1002),
        )
    }

    @Test
    fun `reloads once on detach and skips delayed second detach callback`() {
        val activeUsb = UsbPipelineState(hasUsbAudioSink = true, activeUsbDeviceId = 1002)
        assertEquals(
            PipelineReloadAction.RELOAD_MEDIA_ITEM,
            PlaybackExoPlayerPipeline.decideReloadAction(activeUsb, desiredUsbDeviceId = null),
        )

        val backOnSystem = activeUsb.copy(activeUsbDeviceId = null)
        assertEquals(
            PipelineReloadAction.SKIP,
            PlaybackExoPlayerPipeline.decideReloadAction(backOnSystem, desiredUsbDeviceId = null),
        )
    }

    @Test
    fun `resets player pipeline when USB DAC opens while player has no UsbAudioSink`() {
        val systemOnly = UsbPipelineState(hasUsbAudioSink = false, activeUsbDeviceId = null)
        assertEquals(
            PipelineReloadAction.RESET_PLAYER_PIPELINE,
            PlaybackExoPlayerPipeline.decideReloadAction(systemOnly, desiredUsbDeviceId = 1002),
        )
    }

    @Test
    fun `skips detach reload when USB exclusive sink was not active`() {
        val systemOnly = UsbPipelineState(hasUsbAudioSink = false, activeUsbDeviceId = null)
        assertEquals(
            PipelineReloadAction.SKIP,
            PlaybackExoPlayerPipeline.decideReloadAction(systemOnly, desiredUsbDeviceId = null),
        )
    }

    @Test
    fun `reloads when hot-swapping to a different USB device id`() {
        val firstDac = UsbPipelineState(hasUsbAudioSink = true, activeUsbDeviceId = 1002)
        assertEquals(
            PipelineReloadAction.RELOAD_MEDIA_ITEM,
            PlaybackExoPlayerPipeline.decideReloadAction(firstDac, desiredUsbDeviceId = 1003),
        )
    }
}
