package com.kitcast.tv.player

import android.content.Intent
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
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
import com.google.android.exoplayer2.ExoPlayer
import com.google.android.exoplayer2.PlaybackException
import com.google.android.exoplayer2.Player
import com.google.android.exoplayer2.extractor.DefaultExtractorsFactory
import com.google.android.exoplayer2.source.MediaSource
import com.google.android.exoplayer2.source.ProgressiveMediaSource
import com.google.android.exoplayer2.source.dash.DashMediaSource
import com.google.android.exoplayer2.source.hls.HlsMediaSource
import com.google.android.exoplayer2.ui.AspectRatioFrameLayout
import com.google.android.exoplayer2.ui.PlayerView
import com.google.android.exoplayer2.upstream.DefaultDataSource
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
    companion object {
        const val EXTRA_URL = "extra_url"
        const val EXTRA_TITLE = "extra_title"
        const val EXTRA_MIME_TYPE = "extra_mime_type"

        private const val OSD_AUTO_HIDE_MS = 4500L
        private const val PROGRESS_INTERVAL_MS = 500L
        private const val SEEK_STEP_MS = 15_000L
        private const val AUTO_NEXT_WAIT_SEC = 6
        private const val USER_AGENT = "Mozilla/5.0 (Linux; Android 4.4.4; Android TV) AppleWebKit/537.36 KitCast/1.0"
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
    private var mediaPlayer: MediaPlayer? = null
    private var surfaceReady = false
    private var pendingNativeStart = false

    private var currentItem: MediaItem? = null
    private var activeEngine: PlayerEngine = PlayerEngine.EXOPLAYER
    private var fillMode = false
    private var nativePrepared = false
    private var nativeVideoW = 0
    private var nativeVideoH = 0
    private var resumePositionMs = 0L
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
        startPlayback(item, activeEngine)
    }

    override fun onResume() {
        super.onResume()
        DlnaController.attachPlayer(this)
        updateLoopButtonLabel()
        handler.post(progressRunnable)
    }

    override fun onPause() {
        handler.removeCallbacks(progressRunnable)
        super.onPause()
    }

    override fun onDestroy() {
        cancelAutoNextCountdown()
        handler.removeCallbacks(hideOsdRunnable)
        handler.removeCallbacks(progressRunnable)
        DlnaController.detachPlayer(this)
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
                        try { mediaPlayer?.setDisplay(holder) } catch (_: Throwable) {}
                    }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                applyNativeAspectRatio()
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                try { mediaPlayer?.setDisplay(null) } catch (_: Throwable) {}
            }
        })
    }

    private fun setupButtons() {
        btnPlayPause.setOnClickListener {
            togglePlayPause()
            showOsd(focusControls = false)
        }
        btnSwitchEngine.setOnClickListener {
            val item = currentItem ?: return@setOnClickListener
            resumePositionMs = getCurrentPositionMs()
            val next = if (activeEngine == PlayerEngine.EXOPLAYER) PlayerEngine.MEDIAPLAYER else PlayerEngine.EXOPLAYER
            Toast.makeText(this, "已切换为 ${next.displayName}", Toast.LENGTH_SHORT).show()
            startPlayback(item, next)
        }
        btnAspect.setOnClickListener {
            fillMode = !fillMode
            applyAspectRatio()
            btnAspect.text = if (fillMode) "画面: 铺满" else "画面: 适应"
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
            currentItem?.let { startPlayback(it, activeEngine) }
        }
        btnRetryNative.setOnClickListener {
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

    private fun startPlayback(item: MediaItem, engine: PlayerEngine) {
        cancelAutoNextCountdown()
        currentItem = item
        activeEngine = engine
        errorOverlay.visibility = View.GONE
        loadingContainer.visibility = View.VISIBLE
        loadingText.text = "正在加载 (${if (engine == PlayerEngine.EXOPLAYER) "ExoPlayer" else "原生播放器"})..."

        osdTitle.text = item.title.ifBlank { "投屏视频" }
        osdEngineBadge.text = if (engine == PlayerEngine.EXOPLAYER) "ExoPlayer 2.19" else "原生 MediaPlayer"
        btnSwitchEngine.text = if (engine == PlayerEngine.EXOPLAYER) "切换原生播放器" else "切换 ExoPlayer"
        btnRetryNative.text = if (engine == PlayerEngine.EXOPLAYER) "切换原生播放器重试" else "切换 ExoPlayer 重试"
        showOsd(focusControls = false)

        releaseAllPlayers()
        DlnaController.updatePlaybackState(PlaybackState.TRANSITIONING)
        DiagLog.i("Player", "开始播放 [${engine.name}]: ${item.title} -> ${item.url.take(140)}")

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

        val player = ExoPlayer.Builder(this).build()
        exoPlayer = player
        exoPlayerView.player = player
        applyAspectRatio()

        player.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        loadingContainer.visibility = View.VISIBLE
                        loadingText.text = "正在缓冲..."
                        DlnaController.updatePlaybackState(PlaybackState.TRANSITIONING)
                    }
                    Player.STATE_READY -> {
                        loadingContainer.visibility = View.GONE
                        val st = if (player.playWhenReady) PlaybackState.PLAYING else PlaybackState.PAUSED_PLAYBACK
                        btnPlayPause.text = if (player.playWhenReady) "暂停" else "播放"
                        DlnaController.updatePlaybackState(st)
                    }
                    Player.STATE_ENDED -> {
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

    private fun buildMediaSource(item: MediaItem, factory: DefaultDataSource.Factory): MediaSource {
        val urlLower = item.url.lowercase()
        val mimeLower = item.mimeType.lowercase()
        val uri = Uri.parse(item.url)
        val exoItem = ExoMediaItem.fromUri(uri)
        return when {
            urlLower.contains(".m3u8") || mimeLower.contains("mpegurl") -> {
                HlsMediaSource.Factory(factory)
                    .setAllowChunklessPreparation(true)
                    .createMediaSource(exoItem)
            }
            urlLower.contains(".mpd") || mimeLower.contains("dash") -> {
                DashMediaSource.Factory(factory).createMediaSource(exoItem)
            }
            else -> {
                val extractors = DefaultExtractorsFactory()
                    .setConstantBitrateSeekingEnabled(true)
                ProgressiveMediaSource.Factory(factory, extractors).createMediaSource(exoItem)
            }
        }
    }

    private fun startMediaPlayer(item: MediaItem, holder: SurfaceHolder) {
        nativePrepared = false
        nativeVideoW = 0
        nativeVideoH = 0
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
                loadingContainer.visibility = View.GONE
                if (resumePositionMs > 0L) {
                    try { preparedMp.seekTo(resumePositionMs.toInt()) } catch (_: Throwable) {}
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
                onTrackEnded()
            }
            mp.setOnErrorListener { _, what, extra ->
                val msg = "系统原生播放器错误 (what=$what, extra=$extra)。老电视硬解可能不支持此编码或 HTTPS 证书。"
                DiagLog.e("Player", msg)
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
            exoPlayerView.resizeMode = if (fillMode) {
                AspectRatioFrameLayout.RESIZE_MODE_FILL
            } else {
                AspectRatioFrameLayout.RESIZE_MODE_FIT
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
        if (!fillMode && nativeVideoW > 0 && nativeVideoH > 0) {
            val videoAspect = nativeVideoW.toFloat() / nativeVideoH.toFloat()
            val screenAspect = pw.toFloat() / ph.toFloat()
            if (videoAspect > screenAspect) {
                lp.width = pw
                lp.height = (pw / videoAspect).toInt()
            } else {
                lp.height = ph
                lp.width = (ph * videoAspect).toInt()
            }
        }
        nativeSurfaceView.layoutParams = lp
    }

    private fun releaseAllPlayers() {
        pendingNativeStart = false
        nativePrepared = false
        try {
            exoPlayerView.player = null
            exoPlayer?.release()
        } catch (_: Throwable) {}
        exoPlayer = null

        try {
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (_: Throwable) {}
        mediaPlayer = null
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
        } catch (_: Throwable) {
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
        } catch (_: Throwable) {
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
        } catch (_: Throwable) {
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
            } catch (_: Throwable) {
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
        startPlayback(item, activeEngine)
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
        } catch (_: Throwable) {}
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
        } catch (_: Throwable) {}
    }

    override fun onStopPlayback() {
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
        } catch (_: Throwable) {}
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
        } catch (_: Throwable) {
            ""
        }
    }
}
