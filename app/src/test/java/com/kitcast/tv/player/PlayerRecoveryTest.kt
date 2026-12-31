package com.kitcast.tv.player

import android.media.MediaPlayer
import com.google.android.exoplayer2.PlaybackException
import com.kitcast.tv.dlna.DlnaController
import com.kitcast.tv.dlna.MediaItem
import com.kitcast.tv.dlna.PlaybackState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerRecoveryTest {

    @Test
    fun detectsPrematureEndOnMidStreamDisconnect() {
        // 45-minute video disconnects at 12:30 -> premature end
        assertTrue(
            PlayerActivity.isPrematureEnd(
                positionMs = 750_000L,
                durationMs = 2_700_000L,
                hasStartedPlayback = true
            )
        )
        // Live stream (unknown duration) that was playing -> premature end
        assertTrue(
            PlayerActivity.isPrematureEnd(
                positionMs = 120_000L,
                durationMs = 0L,
                hasStartedPlayback = true
            )
        )
        // Normal end within last 10 seconds -> NOT premature
        assertFalse(
            PlayerActivity.isPrematureEnd(
                positionMs = 2_695_000L,
                durationMs = 2_700_000L,
                hasStartedPlayback = true
            )
        )
        // Short clip (<30s) -> NOT premature
        assertFalse(
            PlayerActivity.isPrematureEnd(
                positionMs = 10_000L,
                durationMs = 15_000L,
                hasStartedPlayback = true
            )
        )
        // Never started playing -> NOT premature
        assertFalse(
            PlayerActivity.isPrematureEnd(
                positionMs = 0L,
                durationMs = 2_700_000L,
                hasStartedPlayback = false
            )
        )
    }

    @Test
    fun classifiesRecoverableErrors() {
        assertTrue(PlayerActivity.isRecoverableExoErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))
        assertTrue(PlayerActivity.isRecoverableExoErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT))
        assertTrue(PlayerActivity.isRecoverableExoErrorCode(PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW))
        assertFalse(PlayerActivity.isRecoverableExoErrorCode(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))

        assertTrue(PlayerActivity.isRecoverableNativeError(MediaPlayer.MEDIA_ERROR_SERVER_DIED, 0))
        assertTrue(PlayerActivity.isRecoverableNativeError(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_IO))
        assertFalse(PlayerActivity.isRecoverableNativeError(MediaPlayer.MEDIA_ERROR_UNKNOWN, MediaPlayer.MEDIA_ERROR_UNSUPPORTED))
    }

    @Test
    fun detachPlayerMarksStateStoppedWhenNoPlayerRemains() {
        val fakePlayer = object : DlnaController.PlayerCallback {
            override fun onPlayMedia(item: MediaItem) {}
            override fun onResumePlayback() {}
            override fun onPausePlayback() {}
            override fun onStopPlayback() {}
            override fun onSeekTo(positionMs: Long) {}
        }

        DlnaController.attachPlayer(fakePlayer)
        DlnaController.updatePlaybackState(PlaybackState.PLAYING)
        assertEquals(PlaybackState.PLAYING, DlnaController.getSnapshot().state)

        DlnaController.detachPlayer(fakePlayer, markStoppedIfActive = true)
        assertEquals(PlaybackState.STOPPED, DlnaController.getSnapshot().state)
    }

    @Test
    fun getSnapshotReconcilesStalePlayingStateWhenPlayerDetached() {
        val fakePlayer = object : DlnaController.PlayerCallback {
            override fun onPlayMedia(item: MediaItem) {}
            override fun onResumePlayback() {}
            override fun onPausePlayback() {}
            override fun onStopPlayback() {}
            override fun onSeekTo(positionMs: Long) {}
        }

        DlnaController.attachPlayer(fakePlayer)
        DlnaController.updatePlaybackState(PlaybackState.PLAYING)
        // Detach without explicit markStoppedIfActive
        DlnaController.detachPlayer(fakePlayer, markStoppedIfActive = false)
        // getSnapshot() must still reconcile stale PLAYING -> STOPPED when no player is attached
        assertEquals(PlaybackState.STOPPED, DlnaController.getSnapshot().state)
    }

    @Test
    fun decidesTrackFallbackForBlackScreenAndNoAudio() {
        // Black screen with audio: first tries ExoPlayer software decode
        assertEquals(
            PlayerActivity.TrackFallbackAction.SWITCH_EXO_SOFTWARE,
            PlayerActivity.decideTrackFallback(
                hasVideoTrack = true,
                videoSelected = false,
                hasAudioTrack = true,
                audioSelected = true,
                preferSoftwareDecode = false,
                triedSoftwareFallback = false,
                triedNativeFallback = false
            )
        )
        // If already in software decode, falls back to native MediaPlayer
        assertEquals(
            PlayerActivity.TrackFallbackAction.SWITCH_NATIVE,
            PlayerActivity.decideTrackFallback(
                hasVideoTrack = true,
                videoSelected = false,
                hasAudioTrack = true,
                audioSelected = true,
                preferSoftwareDecode = true,
                triedSoftwareFallback = true,
                triedNativeFallback = false
            )
        )
        // Video with no audio (e.g. AC-3 / DTS): falls back directly to native MediaPlayer
        assertEquals(
            PlayerActivity.TrackFallbackAction.SWITCH_NATIVE,
            PlayerActivity.decideTrackFallback(
                hasVideoTrack = true,
                videoSelected = true,
                hasAudioTrack = true,
                audioSelected = false,
                preferSoftwareDecode = false,
                triedSoftwareFallback = false,
                triedNativeFallback = false
            )
        )
        // Both tracks selected -> no fallback
        assertEquals(
            PlayerActivity.TrackFallbackAction.NONE,
            PlayerActivity.decideTrackFallback(
                hasVideoTrack = true,
                videoSelected = true,
                hasAudioTrack = true,
                audioSelected = true,
                preferSoftwareDecode = false,
                triedSoftwareFallback = false,
                triedNativeFallback = false
            )
        )
    }

    @Test
    fun classifiesDecoderAndContainerErrorsAndSoftwareCodecs() {
        assertTrue(PlayerActivity.isDecoderFailureCode(PlaybackException.ERROR_CODE_DECODER_INIT_FAILED))
        assertTrue(PlayerActivity.isDecoderFailureCode(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED))
        assertFalse(PlayerActivity.isDecoderFailureCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED))

        assertTrue(PlayerActivity.isContainerUnsupportedCode(PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED))
        assertFalse(PlayerActivity.isContainerUnsupportedCode(PlaybackException.ERROR_CODE_TIMEOUT))

        assertTrue(PlayerActivity.isSoftwareDecoderName("OMX.google.h264.decoder", softwareOnly = false))
        assertTrue(PlayerActivity.isSoftwareDecoderName("c2.android.hevc.decoder", softwareOnly = false))
        assertTrue(PlayerActivity.isSoftwareDecoderName("custom.sw.decoder", softwareOnly = true))
        assertFalse(PlayerActivity.isSoftwareDecoderName("OMX.amlogic.hevc.decoder", softwareOnly = false))

        assertEquals(PlayerActivity.AspectMode.ZOOM, PlayerActivity.AspectMode.FIT.next())
        assertEquals(PlayerActivity.AspectMode.FILL, PlayerActivity.AspectMode.ZOOM.next())
        assertEquals(PlayerActivity.AspectMode.FIT, PlayerActivity.AspectMode.FILL.next())
    }

    @Test
    fun formatsAudioAndSubtitleTrackLabels() {
        assertEquals(
            "中文 · AC-3 · 5.1",
            PlayerActivity.formatTrackLabel(
                index = 1,
                prefix = "音轨",
                label = null,
                language = "zho",
                mimeType = "audio/ac3",
                channelCount = 6,
                supported = true
            )
        )
        assertEquals(
            "英语 · DTS · 5.1 (不支持)",
            PlayerActivity.formatTrackLabel(
                index = 2,
                prefix = "音轨",
                label = null,
                language = "eng",
                mimeType = "audio/vnd.dts",
                channelCount = 6,
                supported = false
            )
        )
        assertEquals(
            "简体中文 · ASS",
            PlayerActivity.formatTrackLabel(
                index = 1,
                prefix = "字幕",
                label = "简体中文",
                language = "zh-CN",
                mimeType = "text/x-ssa"
            )
        )
        assertEquals("H.265/HEVC", PlayerActivity.friendlyVideoCodecName("video/hevc"))
        assertEquals("AV1", PlayerActivity.friendlyVideoCodecName("video/av01"))
        assertTrue(PlayerActivity.buildUnsupportedTrackMessage(true, "H.265/HEVC").contains("H.265/HEVC"))
        assertTrue(PlayerActivity.buildUnsupportedTrackMessage(false, "DTS").contains("DTS"))
    }
}
