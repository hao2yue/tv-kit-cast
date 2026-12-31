package com.kitcast.tv.dlna

import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import com.kitcast.tv.config.AppPrefs
import com.kitcast.tv.diag.DiagLog
import com.kitcast.tv.player.PlayerActivity
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

object DlnaController : DlnaActionHandler {
    interface PlayerCallback {
        fun onPlayMedia(item: MediaItem)
        fun onResumePlayback()
        fun onPausePlayback()
        fun onStopPlayback()
        fun onSeekTo(positionMs: Long)
    }

    @Volatile private var appContext: Context? = null
    @Volatile private var httpServerRef: DlnaHttpServer? = null
    @Volatile private var playerCallback: PlayerCallback? = null

    private const val LAUNCH_GRACE_MS = 10_000L

    private val mainHandler = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val playbackGeneration = AtomicLong(0L)
    @Volatile private var snapshot = TransportSnapshot()
    @Volatile private var lastNotifiedState: PlaybackState = PlaybackState.NO_MEDIA_PRESENT
    @Volatile private var mutedFlag: Boolean = false
    @Volatile private var pendingMedia: MediaItem? = null
    @Volatile private var pendingLaunchAtMs: Long = 0L

    fun attachContext(context: Context) {
        appContext = context.applicationContext
    }

    fun attachHttpServer(server: DlnaHttpServer?) {
        httpServerRef = server
    }

    fun attachPlayer(callback: PlayerCallback): MediaItem? {
        synchronized(lock) {
            playerCallback = callback
            val pending = pendingMedia
            pendingMedia = null
            pendingLaunchAtMs = 0L
            return pending
        }
    }

    fun detachPlayer(callback: PlayerCallback, markStoppedIfActive: Boolean = false) {
        var shouldNotify = false
        synchronized(lock) {
            if (playerCallback === callback) {
                playerCallback = null
                if (markStoppedIfActive && pendingMedia == null &&
                    snapshot.state != PlaybackState.STOPPED &&
                    snapshot.state != PlaybackState.NO_MEDIA_PRESENT
                ) {
                    snapshot = snapshot.copy(state = PlaybackState.STOPPED)
                    shouldNotify = true
                }
            }
        }
        if (shouldNotify) {
            emitTransportEvent(force = true)
        }
    }

    override fun getDeviceName(): String = AppPrefs.deviceName

    override fun getUdn(): String = AppPrefs.udn

    override fun getSnapshot(): TransportSnapshot {
        var reconciled = false
        val snap = synchronized(lock) {
            val cur = snapshot
            val noActivePlayer = playerCallback == null
            val launchExpired = pendingMedia == null ||
                (pendingLaunchAtMs > 0L && System.currentTimeMillis() - pendingLaunchAtMs > LAUNCH_GRACE_MS)
            if (noActivePlayer && launchExpired &&
                (cur.state == PlaybackState.PLAYING ||
                    cur.state == PlaybackState.PAUSED_PLAYBACK ||
                    cur.state == PlaybackState.TRANSITIONING)
            ) {
                pendingMedia = null
                pendingLaunchAtMs = 0L
                snapshot = cur.copy(state = PlaybackState.STOPPED)
                reconciled = true
                snapshot
            } else {
                cur
            }
        }
        if (reconciled) {
            emitTransportEvent(force = true)
        }
        return snap
    }

    override fun onSetAvTransportUri(uri: String, metadata: String) {
        if (uri.isBlank()) {
            onStop()
            return
        }
        val parsed = DidlMetadataParser.parse(metadata)
        val title = parsed.title.ifBlank { extractFallbackTitle(uri) }
        val item = MediaItem(
            url = uri,
            title = title,
            mimeType = parsed.mimeType,
            metadataXml = metadata,
            subtitles = parsed.subtitles
        )
        DiagLog.lastCastTitle = title
        DiagLog.lastCastUrl = uri
        DiagLog.lastError = ""
        val subHint = if (parsed.subtitles.isNotEmpty()) ", subtitles=${parsed.subtitles.size}" else ""
        DiagLog.i("DLNA", "收到投屏: title=\"$title\", mime=${parsed.mimeType}$subHint")

        val gen = playbackGeneration.incrementAndGet()
        synchronized(lock) {
            snapshot = snapshot.copy(
                state = PlaybackState.TRANSITIONING,
                currentUrl = uri,
                title = title,
                metadataXml = metadata,
                positionMs = 0L,
                durationMs = parsed.durationMs,
                errorMessage = ""
            )
            pendingMedia = item
            pendingLaunchAtMs = System.currentTimeMillis()
        }
        emitTransportEvent(force = true)

        // Start playback immediately so apps that omit Play or send Play 50ms later both work seamlessly
        mainHandler.post {
            if (playbackGeneration.get() != gen) return@post
            val cb = playerCallback
            if (cb != null) {
                synchronized(lock) {
                    pendingMedia = null
                    pendingLaunchAtMs = 0L
                }
                cb.onPlayMedia(item)
            } else {
                launchPlayerActivity(item)
            }
        }
    }

    override fun onSetNextAvTransportUri(uri: String, metadata: String) {
        synchronized(lock) {
            snapshot = snapshot.copy(
                nextUrl = uri,
                nextMetadataXml = metadata
            )
        }
        DiagLog.i("DLNA", "预加载下一集: ${uri.take(100)}")
    }

    override fun onPlay(speed: String) {
        val current = snapshot
        if (current.currentUrl.isBlank()) return
        DiagLog.i("DLNA", "Play (当前状态=${current.state})")
        mainHandler.post {
            val cb = playerCallback
            if (cb != null) {
                when (snapshot.state) {
                    PlaybackState.PAUSED_PLAYBACK -> cb.onResumePlayback()
                    PlaybackState.STOPPED, PlaybackState.NO_MEDIA_PRESENT -> {
                        val parsed = DidlMetadataParser.parse(current.metadataXml)
                        val item = MediaItem(current.currentUrl, current.title, mimeType = parsed.mimeType, metadataXml = current.metadataXml, subtitles = parsed.subtitles)
                        cb.onPlayMedia(item)
                    }
                    else -> {
                        // Already playing or transitioning; keep idempotent
                    }
                }
            } else if (current.currentUrl.isNotBlank()) {
                val alreadyLaunching = synchronized(lock) { pendingMedia?.url == current.currentUrl }
                if (alreadyLaunching && current.state == PlaybackState.TRANSITIONING) {
                    return@post
                }
                val parsed = DidlMetadataParser.parse(current.metadataXml)
                val item = MediaItem(current.currentUrl, current.title, mimeType = parsed.mimeType, metadataXml = current.metadataXml, subtitles = parsed.subtitles)
                synchronized(lock) {
                    pendingMedia = item
                    pendingLaunchAtMs = System.currentTimeMillis()
                }
                launchPlayerActivity(item)
            }
        }
    }

    override fun onPause() {
        DiagLog.i("DLNA", "Pause")
        mainHandler.post { playerCallback?.onPausePlayback() }
    }

    override fun onStop() {
        DiagLog.i("DLNA", "Stop")
        val gen = playbackGeneration.incrementAndGet()
        synchronized(lock) {
            pendingMedia = null
            pendingLaunchAtMs = 0L
            snapshot = snapshot.copy(
                state = PlaybackState.STOPPED,
                nextUrl = "",
                nextMetadataXml = "",
                positionMs = 0L
            )
        }
        emitTransportEvent(force = true)
        mainHandler.post {
            if (playbackGeneration.get() != gen) return@post
            playerCallback?.onStopPlayback()
        }
    }

    override fun onSeek(unit: String, target: String) {
        if (!unit.equals("REL_TIME", ignoreCase = true) && !unit.equals("ABS_TIME", ignoreCase = true)) {
            return
        }
        val posMs = UpnpXml.parseTime(target)
        DiagLog.i("DLNA", "Seek: $target ($posMs ms)")
        synchronized(lock) {
            snapshot = snapshot.copy(positionMs = posMs)
        }
        mainHandler.post { playerCallback?.onSeekTo(posMs) }
    }

    override fun onNext() {
        val nextUrl = snapshot.nextUrl
        if (nextUrl.isNotBlank()) {
            onSetAvTransportUri(nextUrl, snapshot.nextMetadataXml)
            synchronized(lock) { snapshot = snapshot.copy(nextUrl = "", nextMetadataXml = "") }
        }
    }

    override fun onPrevious() {
        onSeek("REL_TIME", "00:00:00")
    }

    override fun getVolume(): Int {
        val ctx = appContext ?: return snapshot.volume
        return try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
            val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            ((cur * 100.0) / max).roundToInt().coerceIn(0, 100)
        } catch (t: Throwable) {
            DiagLog.w("DLNA", "读取系统音量失败", t)
            snapshot.volume
        }
    }

    override fun onSetVolume(volume: Int) {
        val clamped = volume.coerceIn(0, 100)
        val ctx = appContext
        if (ctx != null) {
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                val target = ((clamped / 100.0) * max).roundToInt().coerceIn(0, max)
                am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
            } catch (t: Throwable) {
                DiagLog.w("DLNA", "调节音量失败", t)
            }
        }
        synchronized(lock) { snapshot = snapshot.copy(volume = clamped) }
        httpServerRef?.notifyRenderingControlChanged(clamped, mutedFlag)
    }

    override fun getMute(): Boolean = mutedFlag

    override fun onSetMute(muted: Boolean) {
        mutedFlag = muted
        val ctx = appContext
        if (ctx != null) {
            try {
                val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
                @Suppress("DEPRECATION")
                am.setStreamMute(AudioManager.STREAM_MUSIC, muted)
            } catch (t: Throwable) {
                DiagLog.w("DLNA", "静音切换失败", t)
            }
        }
        synchronized(lock) { snapshot = snapshot.copy(muted = muted) }
        httpServerRef?.notifyRenderingControlChanged(getVolume(), muted)
    }

    fun updatePlaybackState(state: PlaybackState, errorMessage: String = "") {
        synchronized(lock) {
            snapshot = snapshot.copy(
                state = state,
                errorMessage = errorMessage
            )
        }
        emitTransportEvent(force = false)
    }

    fun updatePlaybackProgress(positionMs: Long, durationMs: Long, state: PlaybackState) {
        synchronized(lock) {
            snapshot = snapshot.copy(
                state = state,
                positionMs = positionMs.coerceAtLeast(0L),
                durationMs = if (durationMs > 0L) durationMs else snapshot.durationMs
            )
        }
        if (state != lastNotifiedState) {
            emitTransportEvent(force = false)
        }
    }

    fun handleTrackCompleted(): Boolean {
        val nextUrl: String
        val nextMeta: String
        synchronized(lock) {
            nextUrl = snapshot.nextUrl
            nextMeta = snapshot.nextMetadataXml
            if (nextUrl.isNotBlank()) {
                snapshot = snapshot.copy(nextUrl = "", nextMetadataXml = "")
            } else {
                snapshot = snapshot.copy(state = PlaybackState.STOPPED, positionMs = snapshot.durationMs)
            }
        }
        return if (nextUrl.isNotBlank()) {
            onSetAvTransportUri(nextUrl, nextMeta)
            true
        } else {
            emitTransportEvent(force = true)
            false
        }
    }

    private fun emitTransportEvent(force: Boolean) {
        val snap = snapshot
        if (force || snap.state != lastNotifiedState) {
            lastNotifiedState = snap.state
            httpServerRef?.notifyAvTransportChanged(snap)
        }
    }

    private fun launchPlayerActivity(item: MediaItem) {
        val ctx = appContext ?: return
        try {
            val intent = Intent(ctx, PlayerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(PlayerActivity.EXTRA_URL, item.url)
                putExtra(PlayerActivity.EXTRA_TITLE, item.title)
                putExtra(PlayerActivity.EXTRA_MIME_TYPE, item.mimeType)
            }
            ctx.startActivity(intent)
        } catch (t: Throwable) {
            DiagLog.e("DLNA", "拉起播放器失败", t)
        }
    }

    private fun extractFallbackTitle(url: String): String {
        return try {
            val segment = url.substringBefore("?").substringAfterLast("/").trim()
            if (segment.isNotEmpty() && segment.length <= 60) segment else "投屏视频"
        } catch (t: Throwable) {
            DiagLog.w("DLNA", "解析兜底标题失败", t)
            "投屏视频"
        }
    }
}
