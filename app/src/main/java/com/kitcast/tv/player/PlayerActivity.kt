package com.kitcast.tv.player

import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.exoplayer2.C
import com.google.android.exoplayer2.DefaultRenderersFactory
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.Format
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.Tracks
import com.google.android.exoplayer2.audio.AudioAttributes
import com.google.android.exoplayer2.extractor.DefaultExtractorsFactory
import com.google.android.exoplayer2.extractor.ts.DefaultTsPayloadReaderFactory
import com.google.android.exoplayer2.mediacodec.MediaCodecInfo
import com.google.android.exoplayer2.mediacodec.MediaCodecSelector
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.MergingMediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.source.SingleSampleMediaSource
import com.google.android.exoplayer2.source.dash.DashMediaSource
import com.google.android.exoplayer2.source.hls.HlsMediaSource
import com.google.android.exoplayer2.trackselection.DefaultTrackSelector
import com.google.android.exoplayer2.trackselection.TrackSelectionOverride
import com.google.android.exoplayer2.ui.AspectRatioFrameLayout
import com.google.android.exoplayer2.ui.CaptionStyleCompat
import com.google.android.exoplayer2.ui.PlayerView
import com.google.android.exoplayer2.upstream.DefaultDataSource
import com.google.android.exoplayer2.upstream.DefaultLoadErrorHandlingPolicy
import com.kitcast.tv.R
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.config.PlayerEngine
import com.kitcast.tv.diag.DiagLog
import com.kitcast.tv.dlna.DlnaController
import com.kitcast.tv.dlna.MediaItem
import com.kitcast.tv.dlna.PlaybackState
import com.kitcast.tv.dlna.UpnpXml
import com.kitcast.tv.net.Tls12Compat
import com.google.android.exoplayer2.MediaItem as ExoMediaItem

class PlayerActivity : AppCompatActivity(), DlnaController.PlayerCallback {
    internal enum class AspectMode(val label: String) {
        FIT("画面: 适应"),
        ZOOM("画面: 裁剪"),
        FILL("画面: 拉伸");

        fun next(): AspectMode = when (this) {
            FIT -> ZOOM
            ZOOM -> FILL
            FILL -> FIT
        }
    }

    internal enum class TrackFallbackAction {
        NONE,
        SWITCH_EXO_SOFTWARE,
        SWITCH_NATIVE
    }

    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MIME_TYPE = "extra_mime_type"

        private const val OSD_AUTO_HIDE_MS = 4500L
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val SEEK_STEP_MS = 15_000L
        private const val AUTO_NEXT_WAIT_SEC = 6
        private const val MAX_AUTO_RECONNECT = 3
        private const val SEGMENT_LOAD_RETRY_COUNT = 6
        private const val PREMATURE_END_MIN_DURATION_MS = 30_000L
        private const val PREMATURE_END_REMAINING_THRESHOLD_MS = 10_000L
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 4.4.4; Android TV) AppleWebKit/537.36 KitCast/1.0"

        internal fun isPrematureEnd(
            positionMs: Long,
            durationMs: Long,
            hasStartedPlayback: Boolean
        ): Boolean {
            if (!hasStartedPlayback) return false
            if (durationMs >= PREMATURE_END_MIN_DURATION_MS) {
                return positionMs > 0L && (durationMs - positionMs) > PREMATURE_END_REMAINING_THRESHOLD_MS
            }
            return durationMs <= 0L
        }

        internal fun isRecoverableExoErrorCode(errorCode: Int): Boolean {
            return errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED ||
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE ||
                errorCode == PlaybackException.ERROR_CODE_TIMEOUT ||
                errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
        }

        internal fun decideTrackFallback(
            hasVideoTrack: Boolean,
            videoSelected: Boolean,
            hasAudioTrack: Boolean,
            audioSelected: Boolean,
            preferSoftwareDecode: Boolean,
            triedSoftwareFallback: Boolean,
            triedNativeFallback: Boolean
        ): TrackFallbackAction {
            if (hasVideoTrack && !videoSelected) {
                if (!preferSoftwareDecode && !triedSoftwareFallback) {
                    return TrackFallbackAction.SWITCH_EXO_SOFTWARE
                }
                if (!triedNativeFallback) {
                    return TrackFallbackAction.SWITCH_NATIVE
                }
            }
            if (hasAudioTrack && !audioSelected && !triedNativeFallback) {
                return TrackFallbackAction.SWITCH_NATIVE
            }
            return TrackFallbackAction.NONE
        }

        internal fun isDecoderFailureCode(errorCode: Int): Boolean {
            return errorCode == PlaybackException.ERROR_CODE_DECODER_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
                errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED ||
                errorCode == PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED
        }

        internal fun isContainerUnsupportedCode(errorCode: Int): Boolean {
            return errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        }

        internal fun isSoftwareDecoderName(name: String, softwareOnly: Boolean): Boolean {
            return softwareOnly ||
                name.startsWith("OMX.google.", ignoreCase = true) ||
                name.startsWith("c2.android.", ignoreCase = true)
        }

        internal fun isRecoverableNativeError(what: Int, extra: Int): Boolean {
            return what == MediaPlayer.MEDIA_ERROR_SERVER_DIED ||
                extra == MediaPlayer.MEDIA_ERROR_IO ||
                extra == MediaPlayer.MEDIA_ERROR_TIMED_OUT ||
                extra == -1004 ||
                extra == -110
        }

        internal fun friendlyLanguageName(code: String?): String {
            val clean = code?.trim()?.lowercase() ?: return ""
            if (clean.isEmpty() || clean == "und" || clean == "unknown") return ""
            val primary = clean.substringBefore("-").substringBefore("_")
            return when (primary) {
                "zh", "zho", "chi", "chs", "cht", "cmn", "yue" -> "中文"
                "en", "eng" -> "英语"
                "ja", "jpn" -> "日语"
                "ko", "kor" -> "韩语"
                "fr", "fra", "fre" -> "法语"
                "de", "deu", "ger" -> "德语"
                "es", "spa" -> "西班牙语"
                "ru", "rus" -> "俄语"
                "it", "ita" -> "意大利语"
                "pt", "por" -> "葡萄牙语"
                else -> clean.uppercase()
            }
        }

        internal fun friendlyVideoCodecName(mimeType: String?): String {
            val m = mimeType?.lowercase() ?: return "未知编码"
            return when {
                m.contains("hevc") || m.contains("hvc1") || m.contains("hev1") -> "H.265/HEVC"
                m.contains("av01") || m.contains("av1") -> "AV1"
                m.contains("vp9") -> "VP9"
                m.contains("vp8") -> "VP8"
                m.contains("dolby-vision") -> "杜比视界"
                m.contains("avc") -> "H.264"
                m.contains("mpeg2") -> "MPEG-2"
                m.contains("mp4v") -> "MPEG-4"
                else -> mimeType
            }
        }

        internal fun buildUnsupportedTrackMessage(isVideo: Boolean, codecName: String): String {
            return if (isVideo) {
                "当前电视不支持该视频编码 ($codecName)，无法显示画面。\n请在手机端或 NAS（如飞牛影视）关闭 H.265/HEVC，或切换为 H.264 兼容转码后重试。"
            } else {
                "当前电视不支持该音频编码 ($codecName)，可能无声音；可按菜单键切换其他音轨或原生播放器。"
            }
        }

        internal fun friendlyCodecLabel(mimeType: String?): String {
            val m = mimeType?.lowercase() ?: return ""
            return when {
                m.contains("eac3") -> "E-AC-3"
                m.contains("ac3") -> "AC-3"
                m.contains("dts") -> "DTS"
                m.contains("truehd") -> "TrueHD"
                m.contains("mp4a") || m.contains("aac") -> "AAC"
                m.contains("flac") -> "FLAC"
                m.contains("opus") -> "Opus"
                m.contains("vorbis") -> "Vorbis"
                m.contains("mpeg") -> "MP3"
                m.contains("subrip") || m.contains("srt") -> "SRT"
                m.contains("vtt") -> "WebVTT"
                m.contains("ssa") || m.contains("ass") -> "ASS"
                m.contains("ttml") -> "TTML"
                m.contains("pgs") -> "PGS"
                m.contains("vobsub") -> "VobSub"
                m.contains("cea-608") || m.contains("cea608") -> "CC608"
                m.contains("cea-708") || m.contains("cea708") -> "CC708"
                else -> ""
            }
        }

        internal fun formatTrackLabel(
            index: Int,
            prefix: String,
            label: String?,
            language: String?,
            mimeType: String?,
            channelCount: Int = Format.NO_VALUE,
            supported: Boolean = true
        ): String {
            val parts = ArrayList<String>()
            val langName = friendlyLanguageName(language)
            val cleanLabel = label?.trim().orEmpty()
            when {
                cleanLabel.isNotEmpty() && langName.isNotEmpty() && !cleanLabel.contains(langName, ignoreCase = true) ->
                    parts.add("$cleanLabel ($langName)")
                cleanLabel.isNotEmpty() -> parts.add(cleanLabel)
                langName.isNotEmpty() -> parts.add(langName)
                else -> parts.add("$prefix $index")
            }
            val codec = friendlyCodecLabel(mimeType)
            if (codec.isNotEmpty()) parts.add(codec)
            if (channelCount > 0) {
                val ch = when (channelCount) {
                    1 -> "单声道"
                    2 -> "立体声"
                    6 -> "5.1"
                    8 -> "7.1"
                    else -> "${channelCount}ch"
                }
                parts.add(ch)
            }
            val base = parts.joinToString(" · ")
            return if (supported) base else "$base (不支持)"
        }
    }

    private lateinit var exoPlayerView: PlayerView
    private lateinit var nativeSurfaceView: SurfaceView
    private lateinit var loadingContainer: View
    private lateinit var loadingText: TextView

    private lateinit var osdOverlay: View
    private lateinit var osdTitle: TextView
    private lateinit var osdEngineBadge: TextView
    private lateinit var osdTimeText: TextView
    private lateinit var osdProgressBar: ProgressBar
    private lateinit var btnPlayPause: Button
    private lateinit var btnAudioTrack: Button
    private lateinit var btnSubtitleTrack: Button
    private lateinit var btnSwitchEngine: Button
    private lateinit var btnAspect: Button
    private lateinit var btnLoop: Button
    private lateinit var btnExit: Button

    private lateinit var errorOverlay: View
    private lateinit var errorMessage: TextView
    private lateinit var errorHost: TextView
    private lateinit var btnRetry: Button
    private lateinit var btnRetryNative: Button
    private lateinit var btnErrorBack: Button

    private val handler = Handler(Looper.getMainLooper())
    private var exoPlayer: ExoPlayer? = null
    private var exoTrackSelector: DefaultTrackSelector? = null
    private var mediaPlayer: MediaPlayer? = null
    private var nativeSelectedAudioIndex = -1
    private var nativeSelectedSubtitleIndex = -1
    private var surfaceReady = false
    private var pendingNativeStart = false

    private var currentItem: MediaItem? = null
    private var activeEngine: PlayerEngine = PlayerEngine.EXOPLAYER
    private var preferSoftwareDecode = false
    private var forceHlsForCurrentItem = false
    private var triedSoftwareFallback = false
    private var triedNativeFallback = false
    private var triedHlsFallback = false
    private var lastSourceWasProgressive = false
    private var shownUnsupportedTrackHint = false
    private var aspectMode = AspectMode.FIT
    private var nativePrepared = false
    private var nativeVideoW = 0
    private var nativeVideoH = 0
    private var resumePositionMs = 0L
    private var lastKnownPositionMs = 0L
    private var lastKnownDurationMs = 0L
    private var hasStartedPlayback = false
    private var autoReconnectAttempts = 0
    private var reconnectRunnable: Runnable? = null
    private var trackEnded = false
    private var autoExitRemainingSec = 0
    private var autoNextCountdownRunnable: Runnable? = null

    private val hideOsdRunnable = Runnable {
        if (errorOverlay.visibility != View.VISIBLE) {
            osdOverlay.visibility = View.GONE
        }
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            updateProgressUiAndDlna()
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_player)

        activeEngine = AppPrefs.playerEngine
        bindViews()
        setupNativeSurface()
        setupButtons()

        val pending = DlnaController.attachPlayer(this)
        val initialItem = pending ?: itemFromIntent(intent)
        if (initialItem != null) {
            startPlayback(initialItem, activeEngine)
        } else {
            showError("未收到有效的播放地址", "")
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent == null) return
        setIntent(intent)
        val item = itemFromIntent(intent) ?: return
        cancelAutoNextCountdown()
        startPlayback(item, AppPrefs.playerEngine)
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing) {
            val pending = DlnaController.attachPlayer(this)
            if (pending != null && pending.url != currentItem?.url) {
                startPlayback(pending, activeEngine)
            }
        }
        updateLoopButtonLabel()
        handler.post(progressRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(progressRunnable)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing) {
            cancelAutoNextCountdown()
            cancelPendingReconnect()
            DlnaController.detachPlayer(this, markStoppedIfActive = true)
            releaseAllPlayers()
        } else if (isCurrentlyPlaying()) {
            onPausePlayback()
        }
    }

    override fun onDestroy() {
        cancelAutoNextCountdown()
        cancelPendingReconnect()
        handler.removeCallbacks(hideOsdRunnable)
        handler.removeCallbacks(progressRunnable)
        DlnaController.detachPlayer(this, markStoppedIfActive = true)
        releaseAllPlayers()
        super.onDestroy()
    }

    private fun bindViews() {
        exoPlayerView = findViewById(R.id.exoPlayerView)
        nativeSurfaceView = findViewById(R.id.nativeSurfaceView)
        loadingContainer = findViewById(R.id.loadingContainer)
        loadingText = findViewById(R.id.loadingText)

        osdOverlay = findViewById(R.id.osdOverlay)
        osdTitle = findViewById(R.id.osdTitle)
        osdEngineBadge = findViewById(R.id.osdEngineBadge)
        osdTimeText = findViewById(R.id.osdTimeText)
        osdProgressBar = findViewById(R.id.osdProgressBar)
        btnPlayPause = findViewById(R.id.btnPlayPause)
        btnAudioTrack = findViewById(R.id.btnAudioTrack)
        btnSubtitleTrack = findViewById(R.id.btnSubtitleTrack)
        btnSwitchEngine = findViewById(R.id.btnSwitchEngine)
        btnAspect = findViewById(R.id.btnAspect)
        btnLoop = findViewById(R.id.btnLoop)
        btnExit = findViewById(R.id.btnExit)
        updateLoopButtonLabel()

        errorOverlay = findViewById(R.id.errorOverlay)
        errorMessage = findViewById(R.id.errorMessage)
        errorHost = findViewById(R.id.errorHost)
        btnRetry = findViewById(R.id.btnRetry)
        btnRetryNative = findViewById(R.id.btnRetryNative)
        btnErrorBack = findViewById(R.id.btnErrorBack)
    }

    private fun setupNativeSurface() {
        nativeSurfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                if (activeEngine == PlayerEngine.MEDIAPLAYER) {
                    if (pendingNativeStart) {
                        pendingNativeStart = false
                        currentItem?.let { startMediaPlayer(it, holder) }
                    } else {
                        try {
                            mediaPlayer?.setDisplay(holder)
                        } catch (t: Throwable) {
                            DiagLog.w("Player", "原生播放器绑定 Surface 失败", t)
                        }
                    }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                applyNativeAspectRatio()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                try {
                    mediaPlayer?.setDisplay(null)
                } catch (t: Throwable) {
                    DiagLog.w("Player", "原生播放器解绑 Surface 失败", t)
                }
            }
        })
    }

    private fun setupButtons() {
        btnPlayPause.setOnClickListener {
            togglePlayPause()
            showOsd(focusControls = false)
        }
        btnAudioTrack.setOnClickListener {
            showAudioTrackDialog()
        }
        btnSubtitleTrack.setOnClickListener {
            showSubtitleTrackDialog()
        }
        btnSwitchEngine.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            resumePositionMs = maxOf(getCurrentPositionMs(), lastKnownPositionMs)
            when {
                activeEngine == PlayerEngine.EXOPLAYER && !preferSoftwareDecode -> {
                    preferSoftwareDecode = true
                    Toast.makeText(this, "已切换为 ExoPlayer 软解兼容（修复黑屏/花屏）", Toast.LENGTH_SHORT).show()
                    startPlayback(item, PlayerEngine.EXOPLAYER, preserveFallbackState = true)
                }
                activeEngine == PlayerEngine.EXOPLAYER && preferSoftwareDecode -> {
                    preferSoftwareDecode = false
                    Toast.makeText(this, "已切换为 原生 MediaPlayer（兼容杜比/DTS音频）", Toast.LENGTH_SHORT).show()
                    startPlayback(item, PlayerEngine.MEDIAPLAYER, preserveFallbackState = true)
                }
                else -> {
                    preferSoftwareDecode = false
                    Toast.makeText(this, "已切换为 ExoPlayer 硬解优先", Toast.LENGTH_SHORT).show()
                    startPlayback(item, PlayerEngine.EXOPLAYER, preserveFallbackState = true)
                }
            }
        }
        btnAspect.setOnClickListener {
            aspectMode = aspectMode.next()
            applyAspectRatio()
            btnAspect.text = aspectMode.label
            showOsd(focusControls = false)
        }
        btnLoop.setOnClickListener {
            AppPrefs.loopSingle = !AppPrefs.loopSingle
            updateLoopButtonLabel()
            val msg = if (AppPrefs.loopSingle) "已开启单集循环" else "已关闭循环（支持自动连播下一集）"
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            showOsd(focusControls = false)
        }
        btnExit.setOnClickListener {
            stopAndFinish()
        }

        btnRetry.setOnClickListener {
            if (lastKnownDurationMs > 0L && lastKnownPositionMs > 0L) {
                resumePositionMs = lastKnownPositionMs
            }
            currentItem?.let { startPlayback(it, activeEngine) }
        }
        btnRetryNative.setOnClickListener {
            if (lastKnownDurationMs > 0L && lastKnownPositionMs > 0L) {
                resumePositionMs = lastKnownPositionMs
            }
            val next = if (activeEngine == PlayerEngine.EXOPLAYER) PlayerEngine.MEDIAPLAYER else PlayerEngine.EXOPLAYER
            currentItem?.let { startPlayback(it, next) }
        }
        btnErrorBack.setOnClickListener {
            stopAndFinish()
        }
    }

    private fun itemFromIntent(intent: Intent?): MediaItem? {
        val url = intent?.getStringExtra(EXTRA_URL)?.trim() ?: return null
        if (url.isEmpty()) return null
        val title = intent.getStringExtra(EXTRA_TITLE)?.takeIf { it.isNotBlank() } ?: "投屏视频"
        val mime = intent.getStringExtra(EXTRA_MIME_TYPE) ?: ""
        return MediaItem(url = url, title = title, mimeType = mime)
    }

    private fun startPlayback(
        item: MediaItem,
        engine: PlayerEngine,
        preserveReconnectCount: Boolean = false,
        preserveFallbackState: Boolean = false
    ) {
        cancelAutoNextCountdown()
        cancelPendingReconnect()
        val isNewUrl = currentItem?.url != item.url
        if (!preserveReconnectCount) {
            autoReconnectAttempts = 0
            if (isNewUrl) {
                lastKnownPositionMs = 0L
                lastKnownDurationMs = 0L
                hasStartedPlayback = false
            }
        }
        if (!preserveFallbackState && isNewUrl) {
            preferSoftwareDecode = false
            forceHlsForCurrentItem = false
            triedSoftwareFallback = false
            triedNativeFallback = false
            triedHlsFallback = false
            lastSourceWasProgressive = false
            shownUnsupportedTrackHint = false
        }
        currentItem = item
        activeEngine = engine
        errorOverlay.visibility = View.GONE
        loadingContainer.visibility = View.VISIBLE
        val engineLabel = when {
            engine == PlayerEngine.MEDIAPLAYER -> "原生播放器"
            preferSoftwareDecode -> "ExoPlayer 软解"
            else -> "ExoPlayer 硬解"
        }
        loadingText.text = "正在加载 ($engineLabel)..."

        osdTitle.text = item.title.ifBlank { "投屏视频" }
        osdEngineBadge.text = engineLabel
        btnSwitchEngine.text = when {
            engine == PlayerEngine.EXOPLAYER && !preferSoftwareDecode -> "切换软解模式"
            engine == PlayerEngine.EXOPLAYER && preferSoftwareDecode -> "切换原生播放器"
            else -> "切换 ExoPlayer"
        }
        btnRetryNative.text = if (engine == PlayerEngine.EXOPLAYER) "切换原生播放器重试" else "切换 ExoPlayer 重试"
        showOsd(focusControls = false)

        releaseAllPlayers()
        DlnaController.updatePlaybackState(PlaybackState.TRANSITIONING)
        DiagLog.i("Player", "开始播放 [$engineLabel]: ${item.title} -> ${item.url.take(140)}")

        if (engine == PlayerEngine.EXOPLAYER) {
            nativeSurfaceView.visibility = View.GONE
            exoPlayerView.visibility = View.VISIBLE
            startExoPlayer(item)
        } else {
            exoPlayerView.visibility = View.GONE
            nativeSurfaceView.visibility = View.VISIBLE
            if (surfaceReady) {
                startMediaPlayer(item, nativeSurfaceView.holder)
            } else {
                pendingNativeStart = true
            }
        }
    }

    private fun startExoPlayer(item: MediaItem) {
        val okHttp = Tls12Compat.buildOkHttpClient(AppPrefs.httpsCompatMode)
        val httpFactory = OkHttp3DataSource.Factory(okHttp, USER_AGENT)
        if (item.headers.isNotEmpty()) {
            httpFactory.setDefaultRequestProperties(item.headers)
        }
        val dataSourceFactory = DefaultDataSource.Factory(this, httpFactory)

        val renderersFactory = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
        if (preferSoftwareDecode) {
            renderersFactory.setMediaCodecSelector(buildSoftwareFirstCodecSelector())
        }
        val trackSelector = DefaultTrackSelector(this).apply {
            setParameters(
                buildUponParameters()
                    .setExceedVideoConstraintsIfNecessary(true)
                    .setExceedAudioConstraintsIfNecessary(true)
                    .setExceedRendererCapabilitiesIfNecessary(true)
            )
        }
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val player = ExoPlayer.Builder(this, renderersFactory)
            .setTrackSelector(trackSelector)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .build()
        exoPlayer = player
        exoTrackSelector = trackSelector
        exoPlayerView.setShutterBackgroundColor(Color.BLACK)
        exoPlayerView.setKeepContentOnPlayerReset(false)
        exoPlayerView.subtitleView?.apply {
            setStyle(
                CaptionStyleCompat(
                    Color.WHITE,
                    Color.argb(170, 0, 0, 0),
                    Color.TRANSPARENT,
                    CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                    Color.BLACK,
                    Typeface.SANS_SERIF
                )
            )
            setApplyEmbeddedStyles(true)
            setApplyEmbeddedFontSizes(false)
        }
        exoPlayerView.player = player
        applyAspectRatio()

        player.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                if (tracks.isEmpty) return
                val hasVideo = tracks.containsType(C.TRACK_TYPE_VIDEO)
                val videoSelected = tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)
                val hasAudio = tracks.containsType(C.TRACK_TYPE_AUDIO)
                val audioSelected = tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)
                val action = decideTrackFallback(
                    hasVideoTrack = hasVideo,
                    videoSelected = videoSelected,
                    hasAudioTrack = hasAudio,
                    audioSelected = audioSelected,
                    preferSoftwareDecode = preferSoftwareDecode,
                    triedSoftwareFallback = triedSoftwareFallback,
                    triedNativeFallback = triedNativeFallback
                )
                val videoUnsupported = hasVideo && !videoSelected
                val audioUnsupported = hasAudio && !audioSelected
                if (!videoUnsupported && !audioUnsupported) return

                val firstUnsupportedMime = findFirstTrackMime(
                    tracks,
                    if (videoUnsupported) C.TRACK_TYPE_VIDEO else C.TRACK_TYPE_AUDIO
                )
                val cannotUseNative = action == TrackFallbackAction.SWITCH_NATIVE &&
                    Build.VERSION.SDK_INT < 21 &&
                    item.url.startsWith("https://", ignoreCase = true)

                if (action == TrackFallbackAction.NONE || cannotUseNative) {
                    if (shownUnsupportedTrackHint) return
                    shownUnsupportedTrackHint = true
                    val codecName = if (videoUnsupported) {
                        friendlyVideoCodecName(firstUnsupportedMime)
                    } else {
                        friendlyCodecLabel(firstUnsupportedMime).ifBlank { firstUnsupportedMime ?: "未知音频" }
                    }
                    val tip = buildUnsupportedTrackMessage(isVideo = videoUnsupported, codecName = codecName)
                    DiagLog.w("Player", "设备不支持轨道编码: $codecName (video=$videoUnsupported)")
                    handler.post {
                        if (isFinishing || currentItem?.url != item.url || exoPlayer !== player) return@post
                        if (videoUnsupported) {
                            showError(tip, extractHost(item.url))
                        } else {
                            Toast.makeText(this@PlayerActivity, tip, Toast.LENGTH_LONG).show()
                        }
                    }
                    return
                }

                val reason = if (videoUnsupported) "视频编码不支持(黑屏风险)" else "音频编码不支持(无声风险)"
                DiagLog.w("Player", "轨道检测: $reason -> $action")
                handler.post {
                    if (isFinishing || currentItem?.url != item.url || exoPlayer !== player) return@post
                    resumePositionMs = maxOf(getCurrentPositionMs(), lastKnownPositionMs)
                    when (action) {
                        TrackFallbackAction.SWITCH_EXO_SOFTWARE -> {
                            triedSoftwareFallback = true
                            preferSoftwareDecode = true
                            Toast.makeText(this@PlayerActivity, "$reason，自动切换软解", Toast.LENGTH_SHORT).show()
                            startPlayback(item, PlayerEngine.EXOPLAYER, preserveFallbackState = true)
                        }
                        TrackFallbackAction.SWITCH_NATIVE -> {
                            triedNativeFallback = true
                            preferSoftwareDecode = false
                            Toast.makeText(this@PlayerActivity, "$reason，自动切换原生播放器", Toast.LENGTH_SHORT).show()
                            startPlayback(item, PlayerEngine.MEDIAPLAYER, preserveFallbackState = true)
                        }
                        TrackFallbackAction.NONE -> Unit
                    }
                }
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        loadingContainer.visibility = View.VISIBLE
                        loadingText.text = "正在缓冲..."
                        DlnaController.updatePlaybackState(PlaybackState.TRANSITIONING)
                    }
                    Player.STATE_READY -> {
                        loadingContainer.visibility = View.GONE
                        hasStartedPlayback = true
                        autoReconnectAttempts = 0
                        val st = if (player.playWhenReady) PlaybackState.PLAYING else PlaybackState.PAUSED_PLAYBACK
                        btnPlayPause.text = if (player.playWhenReady) "暂停" else "播放"
                        DlnaController.updatePlaybackState(st)
                    }
                    Player.STATE_ENDED -> {
                        val pos = maxOf(getCurrentPositionMs(), lastKnownPositionMs)
                        val dur = maxOf(getDurationMs(), lastKnownDurationMs)
                        if (isPrematureEnd(pos, dur, hasStartedPlayback) && tryAutoReconnect("视频流意外中断 (EOF)")) {
                            return
                        }
                        if (isPrematureEnd(pos, dur, hasStartedPlayback)) {
                            val msg = "视频流中途断开，自动重连失败，请检查网络或重新投屏。"
                            DiagLog.e("Player", msg)
                            DlnaController.updatePlaybackState(PlaybackState.STOPPED, msg)
                            showError(msg, extractHost(item.url))
                            return
                        }
                        onTrackEnded()
                    }
                    Player.STATE_IDLE -> Unit
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                btnPlayPause.text = if (isPlaying) "暂停" else "播放"
                if (player.playbackState == Player.STATE_READY) {
                    DlnaController.updatePlaybackState(
                        if (isPlaying) PlaybackState.PLAYING else PlaybackState.PAUSED_PLAYBACK
                    )
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    DiagLog.w("Player", "直播窗口落后，自动回到最新直播位置")
                    player.seekToDefaultPosition()
                    player.prepare()
                    return
                }
                if (isContainerUnsupportedCode(error.errorCode)) {
                    if (lastSourceWasProgressive && !triedHlsFallback) {
                        triedHlsFallback = true
                        forceHlsForCurrentItem = true
                        DiagLog.w("Player", "容器探测失败 (${error.errorCodeName})，尝试按 HLS (m3u8) 解析")
                        handler.post {
                            if (!isFinishing && currentItem?.url == item.url) {
                                startPlayback(item, PlayerEngine.EXOPLAYER, preserveFallbackState = true)
                            }
                        }
                        return
                    }
                    if (!triedNativeFallback && !(Build.VERSION.SDK_INT < 21 && item.url.startsWith("https://", ignoreCase = true))) {
                        triedNativeFallback = true
                        DiagLog.w("Player", "ExoPlayer 不支持该封装格式 (${error.errorCodeName})，自动切换原生播放器")
                        handler.post {
                            if (!isFinishing && currentItem?.url == item.url) {
                                Toast.makeText(this@PlayerActivity, "格式不兼容，自动切换原生播放器", Toast.LENGTH_SHORT).show()
                                startPlayback(item, PlayerEngine.MEDIAPLAYER, preserveFallbackState = true)
                            }
                        }
                        return
                    }
                }
                if (isDecoderFailureCode(error.errorCode)) {
                    if (!preferSoftwareDecode && !triedSoftwareFallback) {
                        triedSoftwareFallback = true
                        preferSoftwareDecode = true
                        DiagLog.w("Player", "硬解失败 (${error.errorCodeName})，自动切换 ExoPlayer 软解")
                        handler.post {
                            if (!isFinishing && currentItem?.url == item.url) {
                                resumePositionMs = maxOf(getCurrentPositionMs(), lastKnownPositionMs)
                                Toast.makeText(this@PlayerActivity, "硬解失败，自动切换软解兼容模式", Toast.LENGTH_SHORT).show()
                                startPlayback(item, PlayerEngine.EXOPLAYER, preserveFallbackState = true)
                            }
                        }
                        return
                    }
                    if (!triedNativeFallback && !(Build.VERSION.SDK_INT < 21 && item.url.startsWith("https://", ignoreCase = true))) {
                        triedNativeFallback = true
                        preferSoftwareDecode = false
                        DiagLog.w("Player", "ExoPlayer 解码失败 (${error.errorCodeName})，自动切换原生播放器")
                        handler.post {
                            if (!isFinishing && currentItem?.url == item.url) {
                                resumePositionMs = maxOf(getCurrentPositionMs(), lastKnownPositionMs)
                                Toast.makeText(this@PlayerActivity, "解码失败，自动切换原生播放器", Toast.LENGTH_SHORT).show()
                                startPlayback(item, PlayerEngine.MEDIAPLAYER, preserveFallbackState = true)
                            }
                        }
                        return
                    }
                }
                if (!isSslError(error) && isRecoverableExoErrorCode(error.errorCode) && tryAutoReconnect(error.errorCodeName)) {
                    return
                }
                val msg = buildFriendlyError(error)
                DiagLog.e("Player", "ExoPlayer 播放失败: $msg", error)
                DlnaController.updatePlaybackState(PlaybackState.STOPPED, msg)
                showError(msg, extractHost(item.url))
            }
        })

        val mediaSource = buildMediaSource(item, dataSourceFactory)
        player.setMediaSource(mediaSource)
        if (resumePositionMs > 0L) {
            player.seekTo(resumePositionMs)
            resumePositionMs = 0L
        }
        player.playWhenReady = true
        player.prepare()
    }

    private fun findFirstTrackMime(tracks: Tracks, trackType: Int): String? {
        for (group in tracks.groups) {
            if (group.type == trackType && group.length > 0) {
                return group.getTrackFormat(0).sampleMimeType
            }
        }
        return null
    }

    private fun buildSoftwareFirstCodecSelector(): MediaCodecSelector {
        return MediaCodecSelector { mimeType, requiresSecureDecoder, requiresTunnelingDecoder ->
            val all = MediaCodecSelector.DEFAULT.getDecoderInfos(
                mimeType,
                requiresSecureDecoder,
                requiresTunnelingDecoder
            )
            if (all.size <= 1) {
                all
            } else {
                val sorted = ArrayList<MediaCodecInfo>(all.size)
                val hardware = ArrayList<MediaCodecInfo>(all.size)
                for (info in all) {
                    if (isSoftwareDecoderName(info.name, info.softwareOnly)) {
                        sorted.add(info)
                    } else {
                        hardware.add(info)
                    }
                }
                sorted.addAll(hardware)
                sorted
            }
        }
    }

    private fun buildMediaSource(item: MediaItem, factory: DefaultDataSource.Factory): MediaSource {
        val urlLower = item.url.lowercase()
        val mimeLower = item.mimeType.lowercase()
        val uri = Uri.parse(item.url)
        val exoItem = ExoMediaItem.fromUri(uri)
        val loadErrorPolicy = DefaultLoadErrorHandlingPolicy(SEGMENT_LOAD_RETRY_COUNT)
        val isHls = forceHlsForCurrentItem ||
            urlLower.contains("m3u8") ||
            mimeLower.contains("mpegurl") ||
            mimeLower.contains("hls")
        val isDash = !isHls && (urlLower.contains(".mpd") || mimeLower.contains("dash"))
        lastSourceWasProgressive = !isHls && !isDash
        val mainSource = when {
            isHls -> {
                HlsMediaSource.Factory(factory)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(exoItem)
            }
            isDash -> {
                DashMediaSource.Factory(factory)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .createMediaSource(exoItem)
            }
            else -> {
                val extractors = DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(true)
                    .setTsExtractorFlags(DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES)
                ProgressiveMediaSource.Factory(factory, extractors)
                    .setLoadErrorHandlingPolicy(loadErrorPolicy)
                    .createMediaSource(exoItem)
            }
        }
        if (item.subtitles.isEmpty()) return mainSource

        val sources = ArrayList<MediaSource>(1 + item.subtitles.size)
        sources.add(mainSource)
        val subFactory = SingleSampleMediaSource.Factory(factory)
            .setLoadErrorHandlingPolicy(loadErrorPolicy)
        for (sub in item.subtitles) {
            try {
                val cfg = ExoMediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
                    .setMimeType(sub.mimeType.ifBlank { "application/x-subrip" })
                    .setLanguage(sub.language.ifBlank { null })
                    .setLabel(sub.label.ifBlank { null })
                    .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                    .build()
                sources.add(subFactory.createMediaSource(cfg, C.TIME_UNSET))
            } catch (t: Throwable) {
                DiagLog.w("Player", "挂载外挂字幕失败 (${sub.url.take(80)})", t)
            }
        }
        return if (sources.size > 1) MergingMediaSource(*sources.toTypedArray()) else mainSource
    }

    private fun startMediaPlayer(item: MediaItem, holder: SurfaceHolder) {
        nativePrepared = false
        nativeVideoW = 0
        nativeVideoH = 0
        applyNativeAspectRatio()
        try {
            val mp = MediaPlayer()
            mediaPlayer = mp
            @Suppress("DEPRECATION")
            mp.setAudioStreamType(AudioManager.STREAM_MUSIC)
            mp.setDisplay(holder)
            mp.setScreenOnWhilePlaying(true)

            val headers = LinkedHashMap<String, String>()
            headers["User-Agent"] = USER_AGENT
            headers.putAll(item.headers)
            mp.setDataSource(this, Uri.parse(item.url), headers)

            mp.setOnPreparedListener { preparedMp ->
                nativePrepared = true
                hasStartedPlayback = true
                autoReconnectAttempts = 0
                loadingContainer.visibility = View.GONE
                if (resumePositionMs > 0L) {
                    try {
                        preparedMp.seekTo(resumePositionMs.toInt())
                    } catch (t: Throwable) {
                        DiagLog.w("Player", "原生播放器续播 Seek 失败 (pos=$resumePositionMs)", t)
                    }
                    resumePositionMs = 0L
                }
                preparedMp.start()
                btnPlayPause.text = "暂停"
                DlnaController.updatePlaybackState(PlaybackState.PLAYING)
                applyNativeAspectRatio()
            }
            mp.setOnVideoSizeChangedListener { _, width, height ->
                nativeVideoW = width
                nativeVideoH = height
                applyNativeAspectRatio()
            }
            mp.setOnInfoListener { _, what, _ ->
                when (what) {
                    MediaPlayer.MEDIA_INFO_BUFFERING_START -> {
                        loadingContainer.visibility = View.VISIBLE
                        loadingText.text = "正在缓冲..."
                    }
                    MediaPlayer.MEDIA_INFO_BUFFERING_END,
                    MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START -> {
                        loadingContainer.visibility = View.GONE
                    }
                }
                false
            }
            mp.setOnCompletionListener {
                val pos = maxOf(getCurrentPositionMs(), lastKnownPositionMs)
                val dur = maxOf(getDurationMs(), lastKnownDurationMs)
                if (isPrematureEnd(pos, dur, hasStartedPlayback) && tryAutoReconnect("原生播放器流中断")) {
                    return@setOnCompletionListener
                }
                if (isPrematureEnd(pos, dur, hasStartedPlayback)) {
                    val msg = "视频流中途断开，自动重连失败，请检查网络或重新投屏。"
                    DiagLog.e("Player", msg)
                    DlnaController.updatePlaybackState(PlaybackState.STOPPED, msg)
                    showError(msg, extractHost(item.url))
                    return@setOnCompletionListener
                }
                onTrackEnded()
            }
            mp.setOnErrorListener { _, what, extra ->
                if (isRecoverableNativeError(what, extra) && tryAutoReconnect("what=$what, extra=$extra")) {
                    return@setOnErrorListener true
                }
                val msg = "系统原生播放器错误 (what=$what, extra=$extra)。老电视硬解可能不支持此编码或 HTTPS 证书。"
                DiagLog.e("Player", msg)
                releaseAllPlayers()
                DlnaController.updatePlaybackState(PlaybackState.STOPPED, msg)
                showError(msg, extractHost(item.url))
                true
            }
            mp.prepareAsync()
        } catch (t: Throwable) {
            val msg = "启动原生播放器失败: ${t.message}"
            DiagLog.e("Player", msg, t)
            showError(msg, extractHost(item.url))
        }
    }

    private fun applyAspectRatio() {
        if (activeEngine == PlayerEngine.EXOPLAYER) {
            exoPlayerView.resizeMode = when (aspectMode) {
                AspectMode.FIT -> AspectRatioFrameLayout.RESIZE_MODE_FIT
                AspectMode.ZOOM -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                AspectMode.FILL -> AspectRatioFrameLayout.RESIZE_MODE_FILL
            }
        } else {
            applyNativeAspectRatio()
        }
    }

    private fun applyNativeAspectRatio() {
        val parent = nativeSurfaceView.parent as? View ?: return
        val pw = parent.width
        val ph = parent.height
        if (pw <= 0 || ph <= 0) return

        val lp = FrameLayout.LayoutParams(pw, ph, Gravity.CENTER)
        if (aspectMode != AspectMode.FILL && nativeVideoW > 0 && nativeVideoH > 0) {
            val videoAspect = nativeVideoW.toFloat() / nativeVideoH.toFloat()
            val screenAspect = pw.toFloat() / ph.toFloat()
            if (aspectMode == AspectMode.FIT) {
                if (videoAspect > screenAspect) {
                    lp.width = pw
                    lp.height = (pw / videoAspect).toInt()
                } else {
                    lp.height = ph
                    lp.width = (ph * videoAspect).toInt()
                }
            } else {
                // ZOOM: preserve aspect ratio while filling the screen without distortion
                if (videoAspect > screenAspect) {
                    lp.height = ph
                    lp.width = (ph * videoAspect).toInt()
                } else {
                    lp.width = pw
                    lp.height = (pw / videoAspect).toInt()
                }
            }
        }
        nativeSurfaceView.layoutParams = lp
    }

    private fun releaseAllPlayers() {
        pendingNativeStart = false
        nativePrepared = false
        nativeSelectedAudioIndex = -1
        nativeSelectedSubtitleIndex = -1
        try {
            exoPlayerView.player = null
            exoPlayer?.release()
        } catch (t: Throwable) {
            DiagLog.w("Player", "释放 ExoPlayer 异常", t)
        }
        exoPlayer = null
        exoTrackSelector = null

        try {
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (t: Throwable) {
            DiagLog.w("Player", "释放原生 MediaPlayer 异常", t)
        }
        mediaPlayer = null
    }

    private fun showAudioTrackDialog() {
        handler.removeCallbacks(hideOsdRunnable)
        if (activeEngine == PlayerEngine.EXOPLAYER) {
            val player = exoPlayer
            val selector = exoTrackSelector
            if (player == null || selector == null) {
                Toast.makeText(this, "播放器尚未就绪", Toast.LENGTH_SHORT).show()
                return
            }
            data class ExoTrackChoice(
                val group: Tracks.Group,
                val trackIndex: Int,
                val label: String,
                val selected: Boolean,
                val supported: Boolean
            )
            val choices = ArrayList<ExoTrackChoice>()
            for (group in player.currentTracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val supported = group.isTrackSupported(i)
                    val label = formatTrackLabel(
                        index = choices.size + 1,
                        prefix = "音轨",
                        label = fmt.label,
                        language = fmt.language,
                        mimeType = fmt.sampleMimeType,
                        channelCount = fmt.channelCount,
                        supported = supported
                    )
                    choices.add(ExoTrackChoice(group, i, label, group.isTrackSelected(i), supported))
                }
            }
            if (choices.isEmpty()) {
                Toast.makeText(this, "当前片源未检测到可切换音轨", Toast.LENGTH_SHORT).show()
                showOsd(focusControls = false)
                return
            }
            val labels = choices.map { it.label }.toTypedArray()
            val checked = choices.indexOfFirst { it.selected }
            AlertDialog.Builder(this)
                .setTitle("选择音轨 (${choices.size})")
                .setSingleChoiceItems(labels, checked) { dialog, which ->
                    val picked = choices[which]
                    val builder = selector.buildUponParameters()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, false)
                        .addOverride(TrackSelectionOverride(picked.group.mediaTrackGroup, picked.trackIndex))
                    selector.setParameters(builder)
                    val tip = if (picked.supported) "已切换音轨: ${picked.label}" else "已选择 ${picked.label}（若无声请切换原生播放器）"
                    Toast.makeText(this, tip, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .setOnDismissListener { showOsd(focusControls = false) }
                .show()
        } else {
            val mp = mediaPlayer
            if (mp == null || !nativePrepared) {
                Toast.makeText(this, "原生播放器尚未就绪", Toast.LENGTH_SHORT).show()
                return
            }
            val tracks = try {
                mp.trackInfo
            } catch (t: Throwable) {
                DiagLog.w("Player", "读取原生播放器音轨列表失败", t)
                emptyArray()
            }
            val indices = ArrayList<Int>()
            val labels = ArrayList<String>()
            for (i in tracks.indices) {
                val info = tracks[i]
                if (info.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO) {
                    indices.add(i)
                    labels.add(
                        formatTrackLabel(
                            index = indices.size,
                            prefix = "音轨",
                            label = null,
                            language = info.language,
                            mimeType = null
                        )
                    )
                }
            }
            if (indices.isEmpty()) {
                Toast.makeText(this, "当前片源未检测到可切换音轨", Toast.LENGTH_SHORT).show()
                showOsd(focusControls = false)
                return
            }
            val checked = indices.indexOf(nativeSelectedAudioIndex)
            AlertDialog.Builder(this)
                .setTitle("选择音轨 (${indices.size})")
                .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                    val trackIdx = indices[which]
                    try {
                        mp.selectTrack(trackIdx)
                        nativeSelectedAudioIndex = trackIdx
                        Toast.makeText(this, "已切换音轨: ${labels[which]}", Toast.LENGTH_SHORT).show()
                    } catch (t: Throwable) {
                        DiagLog.e("Player", "原生播放器切换音轨失败 (idx=$trackIdx)", t)
                        Toast.makeText(this, "切换音轨失败: ${t.message}", Toast.LENGTH_SHORT).show()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .setOnDismissListener { showOsd(focusControls = false) }
                .show()
        }
    }

    private fun showSubtitleTrackDialog() {
        handler.removeCallbacks(hideOsdRunnable)
        if (activeEngine == PlayerEngine.EXOPLAYER) {
            val player = exoPlayer
            val selector = exoTrackSelector
            if (player == null || selector == null) {
                Toast.makeText(this, "播放器尚未就绪", Toast.LENGTH_SHORT).show()
                return
            }
            data class ExoSubChoice(
                val group: Tracks.Group?,
                val trackIndex: Int,
                val label: String,
                val selected: Boolean
            )
            val choices = ArrayList<ExoSubChoice>()
            var anySelected = false
            for (group in player.currentTracks.groups) {
                if (group.type != C.TRACK_TYPE_TEXT) continue
                for (i in 0 until group.length) {
                    val fmt = group.getTrackFormat(i)
                    val isSel = group.isTrackSelected(i)
                    if (isSel) anySelected = true
                    val label = formatTrackLabel(
                        index = choices.size + 1,
                        prefix = "字幕",
                        label = fmt.label,
                        language = fmt.language,
                        mimeType = fmt.sampleMimeType,
                        supported = group.isTrackSupported(i)
                    )
                    choices.add(ExoSubChoice(group, i, label, isSel))
                }
            }
            if (choices.isEmpty()) {
                Toast.makeText(this, "当前片源未检测到内嵌或外挂字幕", Toast.LENGTH_SHORT).show()
                showOsd(focusControls = false)
                return
            }
            val disabled = selector.parameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT) || !anySelected
            val allChoices = ArrayList<ExoSubChoice>(choices.size + 1)
            allChoices.add(ExoSubChoice(null, -1, "关闭字幕", disabled))
            allChoices.addAll(choices)

            val labels = allChoices.map { it.label }.toTypedArray()
            val checked = allChoices.indexOfFirst { it.selected }.coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("选择字幕 (${choices.size})")
                .setSingleChoiceItems(labels, checked) { dialog, which ->
                    val picked = allChoices[which]
                    val builder = selector.buildUponParameters()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    if (picked.group == null) {
                        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                        Toast.makeText(this, "已关闭字幕", Toast.LENGTH_SHORT).show()
                    } else {
                        builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                            .addOverride(TrackSelectionOverride(picked.group.mediaTrackGroup, picked.trackIndex))
                        Toast.makeText(this, "已切换字幕: ${picked.label}", Toast.LENGTH_SHORT).show()
                    }
                    selector.setParameters(builder)
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .setOnDismissListener { showOsd(focusControls = false) }
                .show()
        } else {
            val mp = mediaPlayer
            if (mp == null || !nativePrepared) {
                Toast.makeText(this, "原生播放器尚未就绪", Toast.LENGTH_SHORT).show()
                return
            }
            val tracks = try {
                mp.trackInfo
            } catch (t: Throwable) {
                DiagLog.w("Player", "读取原生播放器字幕列表失败", t)
                emptyArray()
            }
            val indices = ArrayList<Int>()
            val labels = ArrayList<String>()
            indices.add(-1)
            labels.add("关闭字幕")
            for (i in tracks.indices) {
                val info = tracks[i]
                if (info.trackType == MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT || info.trackType == 4) {
                    indices.add(i)
                    labels.add(
                        formatTrackLabel(
                            index = indices.size - 1,
                            prefix = "字幕",
                            label = null,
                            language = info.language,
                            mimeType = null
                        )
                    )
                }
            }
            if (indices.size <= 1) {
                Toast.makeText(this, "当前原生内核未检测到字幕（建议切换 ExoPlayer 查看字幕）", Toast.LENGTH_SHORT).show()
                showOsd(focusControls = false)
                return
            }
            val checked = indices.indexOf(nativeSelectedSubtitleIndex).coerceAtLeast(0)
            AlertDialog.Builder(this)
                .setTitle("选择字幕 (${indices.size - 1})")
                .setSingleChoiceItems(labels.toTypedArray(), checked) { dialog, which ->
                    val trackIdx = indices[which]
                    try {
                        if (trackIdx < 0) {
                            if (nativeSelectedSubtitleIndex >= 0) {
                                mp.deselectTrack(nativeSelectedSubtitleIndex)
                            }
                            nativeSelectedSubtitleIndex = -1
                            Toast.makeText(this, "已关闭字幕", Toast.LENGTH_SHORT).show()
                        } else {
                            mp.selectTrack(trackIdx)
                            nativeSelectedSubtitleIndex = trackIdx
                            Toast.makeText(this, "已切换字幕: ${labels[which]}", Toast.LENGTH_SHORT).show()
                        }
                    } catch (t: Throwable) {
                        DiagLog.e("Player", "原生播放器切换字幕失败 (idx=$trackIdx)", t)
                        Toast.makeText(this, "切换字幕失败: ${t.message}", Toast.LENGTH_SHORT).show()
                    }
                    dialog.dismiss()
                }
                .setNegativeButton("取消", null)
                .setOnDismissListener { showOsd(focusControls = false) }
                .show()
        }
    }

    private fun showOsd(focusControls: Boolean) {
        osdOverlay.visibility = View.VISIBLE
        if (focusControls) {
            btnPlayPause.requestFocus()
        }
        handler.removeCallbacks(hideOsdRunnable)
        handler.postDelayed(hideOsdRunnable, OSD_AUTO_HIDE_MS)
    }

    private fun showError(message: String, host: String) {
        loadingContainer.visibility = View.GONE
        osdOverlay.visibility = View.GONE
        errorMessage.text = message
        errorHost.text = if (host.isNotBlank()) "来源: $host" else ""
        errorOverlay.visibility = View.VISIBLE
        btnRetryNative.requestFocus()
    }

    private fun getCurrentPositionMs(): Long {
        return try {
            if (activeEngine == PlayerEngine.EXOPLAYER) {
                exoPlayer?.currentPosition ?: 0L
            } else {
                if (nativePrepared) (mediaPlayer?.currentPosition ?: 0).toLong() else 0L
            }
        } catch (t: Throwable) {
            DiagLog.w("Player", "读取当前播放进度异常", t)
            0L
        }
    }

    private fun getDurationMs(): Long {
        return try {
            if (activeEngine == PlayerEngine.EXOPLAYER) {
                val d = exoPlayer?.duration ?: 0L
                if (d > 0L) d else 0L
            } else {
                if (nativePrepared) (mediaPlayer?.duration ?: 0).toLong().coerceAtLeast(0L) else 0L
            }
        } catch (t: Throwable) {
            DiagLog.w("Player", "读取视频总时长异常", t)
            0L
        }
    }

    private fun isCurrentlyPlaying(): Boolean {
        return try {
            if (activeEngine == PlayerEngine.EXOPLAYER) {
                exoPlayer?.isPlaying == true
            } else {
                nativePrepared && mediaPlayer?.isPlaying == true
            }
        } catch (t: Throwable) {
            DiagLog.w("Player", "读取播放状态异常", t)
            false
        }
    }

    private fun updateProgressUiAndDlna() {
        val pos = getCurrentPositionMs()
        val dur = getDurationMs()
        val playing = isCurrentlyPlaying()

        val timeText = if (dur > 0L) {
            "${UpnpXml.formatTime(pos)} / ${UpnpXml.formatTime(dur)}"
        } else {
            "${UpnpXml.formatTime(pos)} / 直播或未知"
        }
        osdTimeText.text = timeText
        if (dur > 0L) {
            osdProgressBar.isIndeterminate = false
            osdProgressBar.max = 1000
            osdProgressBar.progress = ((pos * 1000L) / dur).toInt().coerceIn(0, 1000)
        } else {
            osdProgressBar.progress = 0
        }

        if (!trackEnded && currentItem != null && errorOverlay.visibility != View.VISIBLE) {
            if (reconnectRunnable != null) {
                DlnaController.updatePlaybackProgress(lastKnownPositionMs, lastKnownDurationMs, PlaybackState.TRANSITIONING)
                return
            }
            if (playing || pos > 0L) {
                lastKnownPositionMs = pos
            }
            if (dur > 0L) {
                lastKnownDurationMs = dur
            }
            if (playing) {
                hasStartedPlayback = true
            }
            val st = when {
                playing -> PlaybackState.PLAYING
                loadingContainer.visibility == View.VISIBLE -> PlaybackState.TRANSITIONING
                else -> PlaybackState.PAUSED_PLAYBACK
            }
            DlnaController.updatePlaybackProgress(pos, dur, st)
        }
    }

    private fun updateLoopButtonLabel() {
        btnLoop.text = if (AppPrefs.loopSingle) "循环: 开" else "循环: 关"
    }

    private fun cancelAutoNextCountdown() {
        autoNextCountdownRunnable?.let { handler.removeCallbacks(it) }
        autoNextCountdownRunnable = null
        autoExitRemainingSec = 0
        trackEnded = false
    }

    private fun cancelPendingReconnect() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        reconnectRunnable = null
    }

    private fun tryAutoReconnect(reason: String): Boolean {
        if (isFinishing) return false
        val item = currentItem ?: return false
        if (autoReconnectAttempts >= MAX_AUTO_RECONNECT) return false

        autoReconnectAttempts += 1
        val attempt = autoReconnectAttempts
        val delayMs = (attempt * 1500L).coerceAtMost(5000L)
        if (lastKnownDurationMs > 0L && lastKnownPositionMs > 0L) {
            resumePositionMs = lastKnownPositionMs
        }

        DiagLog.w("Player", "检测到断流 ($reason)，${delayMs}ms 后自动重连 ($attempt/$MAX_AUTO_RECONNECT), pos=${UpnpXml.formatTime(resumePositionMs)}")
        errorOverlay.visibility = View.GONE
        loadingContainer.visibility = View.VISIBLE
        loadingText.text = "视频流中断，正在自动重连 ($attempt/$MAX_AUTO_RECONNECT)..."
        DlnaController.updatePlaybackState(PlaybackState.TRANSITIONING)
        releaseAllPlayers()

        cancelPendingReconnect()
        val task = Runnable {
            reconnectRunnable = null
            if (!isFinishing && currentItem?.url == item.url) {
                startPlayback(item, activeEngine, preserveReconnectCount = true)
            }
        }
        reconnectRunnable = task
        handler.postDelayed(task, delayMs)
        return true
    }

    private fun onTrackEnded() {
        if (AppPrefs.loopSingle) {
            DiagLog.i("Player", "单集循环：重新从头播放")
            try {
                if (activeEngine == PlayerEngine.EXOPLAYER) {
                    exoPlayer?.seekTo(0L)
                    exoPlayer?.playWhenReady = true
                } else if (nativePrepared) {
                    mediaPlayer?.seekTo(0)
                    mediaPlayer?.start()
                }
                loadingContainer.visibility = View.GONE
                btnPlayPause.text = "暂停"
                DlnaController.updatePlaybackState(PlaybackState.PLAYING)
            } catch (t: Throwable) {
                DiagLog.w("Player", "单集循环 Seek 重播失败，改为重新加载", t)
                currentItem?.let { startPlayback(it, activeEngine) }
            }
            return
        }

        if (DlnaController.handleTrackCompleted()) {
            // SetNextAVTransportURI is queued; seamless advance triggered
            return
        }

        // Lock state to STOPPED so the 500ms progress timer cannot overwrite it with PAUSED_PLAYBACK
        trackEnded = true
        osdOverlay.visibility = View.GONE
        errorOverlay.visibility = View.GONE
        autoExitRemainingSec = AUTO_NEXT_WAIT_SEC
        loadingContainer.visibility = View.VISIBLE
        loadingText.text = "播放完成 · 等待下一集连播 (${autoExitRemainingSec}s)..."

        autoNextCountdownRunnable?.let { handler.removeCallbacks(it) }
        val tick = object : Runnable {
            override fun run() {
                if (!trackEnded) return
                autoExitRemainingSec -= 1
                if (autoExitRemainingSec <= 0) {
                    cancelAutoNextCountdown()
                    finish()
                } else {
                    loadingText.text = "播放完成 · 等待下一集连播 (${autoExitRemainingSec}s)..."
                    handler.postDelayed(this, 1000L)
                }
            }
        }
        autoNextCountdownRunnable = tick
        handler.postDelayed(tick, 1000L)
    }

    private fun togglePlayPause() {
        if (isCurrentlyPlaying()) {
            onPausePlayback()
        } else {
            onResumePlayback()
        }
    }

    private fun seekRelative(deltaMs: Long) {
        val dur = getDurationMs()
        val target = (getCurrentPositionMs() + deltaMs).let {
            if (dur > 0L) it.coerceIn(0L, dur) else it.coerceAtLeast(0L)
        }
        onSeekTo(target)
        showOsd(focusControls = false)
    }

    private fun stopAndFinish() {
        cancelAutoNextCountdown()
        cancelPendingReconnect()
        DlnaController.detachPlayer(this, markStoppedIfActive = true)
        releaseAllPlayers()
        DlnaController.updatePlaybackState(PlaybackState.STOPPED)
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (errorOverlay.visibility == View.VISIBLE) {
            return super.onKeyDown(keyCode, event)
        }
        val osdVisible = osdOverlay.visibility == View.VISIBLE
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                if (!osdVisible) {
                    togglePlayPause()
                    showOsd(focusControls = false)
                    true
                } else {
                    showOsd(focusControls = false)
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                togglePlayPause()
                showOsd(focusControls = false)
                true
            }
            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                onResumePlayback()
                showOsd(focusControls = false)
                true
            }
            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                onPausePlayback()
                showOsd(focusControls = false)
                true
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> {
                stopAndFinish()
                true
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (!osdVisible) {
                    seekRelative(-SEEK_STEP_MS)
                    true
                } else {
                    showOsd(focusControls = false)
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (!osdVisible) {
                    seekRelative(SEEK_STEP_MS)
                    true
                } else {
                    showOsd(focusControls = false)
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                if (!osdVisible) {
                    showOsd(focusControls = true)
                    true
                } else {
                    showOsd(focusControls = false)
                    super.onKeyDown(keyCode, event)
                }
            }
            KeyEvent.KEYCODE_BACK -> {
                if (trackEnded) {
                    cancelAutoNextCountdown()
                    finish()
                } else if (osdVisible) {
                    osdOverlay.visibility = View.GONE
                } else {
                    stopAndFinish()
                }
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    // DlnaController.PlayerCallback
    override fun onPlayMedia(item: MediaItem) {
        cancelAutoNextCountdown()
        resumePositionMs = 0L
        startPlayback(item, AppPrefs.playerEngine)
    }

    override fun onResumePlayback() {
        if (trackEnded) {
            cancelAutoNextCountdown()
            currentItem?.let { startPlayback(it, activeEngine) }
            return
        }
        try {
            if (activeEngine == PlayerEngine.EXOPLAYER) {
                exoPlayer?.playWhenReady = true
            } else if (nativePrepared) {
                mediaPlayer?.start()
            }
            btnPlayPause.text = "暂停"
            DlnaController.updatePlaybackState(PlaybackState.PLAYING)
        } catch (t: Throwable) {
            DiagLog.e("Player", "恢复播放失败", t)
        }
    }

    override fun onPausePlayback() {
        try {
            if (activeEngine == PlayerEngine.EXOPLAYER) {
                exoPlayer?.playWhenReady = false
            } else if (nativePrepared) {
                mediaPlayer?.pause()
            }
            btnPlayPause.text = "播放"
            DlnaController.updatePlaybackState(PlaybackState.PAUSED_PLAYBACK)
        } catch (t: Throwable) {
            DiagLog.e("Player", "暂停播放失败", t)
        }
    }

    override fun onStopPlayback() {
        cancelAutoNextCountdown()
        cancelPendingReconnect()
        DlnaController.detachPlayer(this, markStoppedIfActive = true)
        releaseAllPlayers()
        finish()
    }

    override fun onSeekTo(positionMs: Long) {
        try {
            if (activeEngine == PlayerEngine.EXOPLAYER) {
                exoPlayer?.seekTo(positionMs)
            } else if (nativePrepared) {
                mediaPlayer?.seekTo(positionMs.toInt())
            }
        } catch (t: Throwable) {
            DiagLog.e("Player", "Seek 失败 (pos=$positionMs)", t)
        }
    }

    private fun isSslError(error: Throwable): Boolean {
        var cur: Throwable? = error
        var depth = 0
        while (cur != null && depth < 8) {
            val name = cur.javaClass.name
            if (name.contains("SSL", ignoreCase = true) || name.contains("CertPath", ignoreCase = true)) {
                return true
            }
            cur = cur.cause
            depth++
        }
        return false
    }

    private fun buildFriendlyError(error: PlaybackException): String {
        val codeName = error.errorCodeName
        val causeMsg = error.cause?.message ?: error.message ?: "未知错误"
        return when {
            causeMsg.contains("SSL", ignoreCase = true) || causeMsg.contains("TLS", ignoreCase = true) ->
                "HTTPS/TLS 握手失败 ($codeName)。可在设置中开启「Android 4.4 HTTPS 兼容模式」。"
            causeMsg.contains("403") || causeMsg.contains("404") ->
                "视频源拒绝访问或链接已失效 ($causeMsg)"
            codeName.contains("DECODER") || codeName.contains("DECODING") ->
                "解码器不支持该视频格式 ($codeName)，建议点击下方「切换原生播放器重试」。"
            else -> "播放失败 ($codeName): $causeMsg"
        }
    }

    private fun extractHost(url: String): String {
        return try {
            Uri.parse(url).host ?: ""
        } catch (t: Throwable) {
            DiagLog.w("Player", "解析视频 URL 主机名失败: ${url.take(100)}", t)
            ""
        }
    }
}
