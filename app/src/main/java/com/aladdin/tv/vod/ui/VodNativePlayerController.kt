package com.aladdin.tv.vod.ui

import com.aladdin.tv.vod.model.PlaybackCommand

import com.aladdin.tv.vod.model.BufferGuard
import android.os.SystemClock
import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.aladdin.tv.vod.parser.VodExtractedStream
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * 原生 Media3 ExoPlayer 硬體解碼控制器：
 * - 專為 X96 200M（2GB RAM 電視盒）調校低記憶體緩衝與硬體解碼渲染（SurfaceView）
 * - 自動透過 OkHttpDataSource 轉發站點必帶的 Referer / User-Agent / Cookie 標頭
 * - 支援 100% 原生倍速、±10s / +90s 跳轉、精準續播秒數、滿版／原比例切換與播畢自動連播
 * - 解碼或拉流失敗時回呼 onPlaybackError，由上層自動無縫切換備援源或退回 WebView 劇院模式
 */
@OptIn(UnstableApi::class)
class VodNativePlayerController(
    private val context: Context,
    private val host: FrameLayout,
    private val onPlaybackStarted: () -> Unit,
    private val onPlaybackEnded: () -> Unit,
    private val onPlaybackProgress: (VodPlaybackSnapshot) -> Unit,
    private val onPlaybackResumed: (Int) -> Unit,
    private val onPlaybackError: (reason: String) -> Unit,
    private val onSurfaceTapped: () -> Unit,
    private val isScrubbing: () -> Boolean = { false },
    private val onRetry: () -> Unit = {},
    private val onBufferingChanged: (Boolean) -> Unit = {},
) {
    companion object {
        private const val TAG = "AladdinNativePlayer"
        const val STALL_TIMEOUT = "持續緩衝，重試逾時"
        const val SSL_HANDSHAKE_ERROR = "SSL 憑證驗證失敗"
    }

    private fun classifySslError(error: Throwable?): String? {
        var cur = error
        var seenHandshake = false
        for (i in 0 until 8) {
            val node = cur ?: break
            when (node) {
                is java.security.cert.CertPathValidatorException,
                is javax.net.ssl.SSLPeerUnverifiedException,
                -> return "cert"
                is javax.net.ssl.SSLHandshakeException -> seenHandshake = true
            }
            cur = node.cause
        }
        return if (seenHandshake) "handshake" else null
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val streamOkHttp: OkHttpClient = OkHttpClient.Builder()
        .followRedirects(true)
        .followSslRedirects(true)
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    private var player: ExoPlayer? = null
    private var playerView: PlayerView? = null
    private var playbackToken: Int = 0
    private var guard = BufferGuard()
    private var pendingResumeSec: Int = 0
    private var playbackConfirmed: Boolean = false
    private var endedNotified: Boolean = false
    private var wasPlayingBeforePause: Boolean = false
    private var progressRunnable: Runnable? = null
    private var startupTimeoutRunnable: Runnable? = null

    var isFillScreen: Boolean = false
        private set

    var playbackRate: Float = 1.0f
        private set

    var isActive: Boolean = false
        private set

    fun play(stream: VodExtractedStream, resumePositionSec: Int = 0) {
        stopTimers()
        releasePlayerOnly()

        playbackToken++
        val token = playbackToken
        guard = BufferGuard()
        pendingResumeSec = resumePositionSec.coerceAtLeast(0)
        playbackConfirmed = false
        endedNotified = false
        wasPlayingBeforePause = false
        isActive = true

        val headers = HashMap<String, String>().apply {
            put("User-Agent", stream.userAgent)
            if (stream.referer.isNotBlank()) put("Referer", stream.referer)
            if (stream.cookie.isNotBlank()) put("Cookie", stream.cookie)
        }

        val dataSourceFactory = OkHttpDataSource.Factory(streamOkHttp)
            .setDefaultRequestProperties(headers)

        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                10_000, // minBufferMs
                30_000, // maxBufferMs（控制 2GB RAM 電視盒記憶體）
                1_500,  // bufferForPlaybackMs（快速起播）
                3_000,  // bufferForPlaybackAfterRebufferMs
            )
            .build()

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        val exo = try {
            ExoPlayer.Builder(context)
                .setMediaSourceFactory(DefaultMediaSourceFactory(dataSourceFactory))
                .setLoadControl(loadControl)
                .setAudioAttributes(audioAttributes, true)
                .setHandleAudioBecomingNoisy(true)
                .build()
        } catch (err: Throwable) {
            Log.e(TAG, "Failed to initialize ExoPlayer", err)
            isActive = false
            onPlaybackError("原生解碼器啟動失敗")
            return
        }

        val pv = ensurePlayerView()
        pv.player = exo
        pv.resizeMode = if (isFillScreen) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        } else {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        }

        exo.playbackParameters = PlaybackParameters(playbackRate)
        exo.addListener(object : Player.Listener {
            private var reportedPlaying = false

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (token != playbackToken || !isPlaying || reportedPlaying) return
                reportedPlaying = true
                onPlaybackStarted()
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (token != playbackToken) return
                if (playbackState != Player.STATE_BUFFERING) guard.interrupt()
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (playbackConfirmed) {
                            onBufferingChanged(true)
                        }
                    }

                    Player.STATE_READY -> {
                        onBufferingChanged(false)
                        if (!playbackConfirmed) {
                            playbackConfirmed = true
                            stopStartupTimeout()
                            val resume = pendingResumeSec
                            pendingResumeSec = 0
                            val durSec = (exo.duration / 1000L).toInt().coerceAtLeast(0)
                            val nearEnd = durSec > 60 && resume >= durSec - 15
                            if (resume > 0 && !nearEnd && (durSec == 0 || resume < durSec)) {
                                exo.seekTo(resume * 1000L)
                                if (resume >= 10) {
                                    onPlaybackResumed(resume)
                                }
                            }
                            startProgressTicker(token)
                        }
                    }

                    Player.STATE_ENDED -> {
                        onBufferingChanged(false)
                        if (!endedNotified) {
                            endedNotified = true
                            stopTimers()
                            val snap = getSnapshot()
                            onPlaybackProgress(snap.copy(isPaused = true, currentSec = snap.durationSec))
                            onPlaybackEnded()
                        }
                    }

                    Player.STATE_IDLE -> {
                        onBufferingChanged(false)
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                if (token != playbackToken) return
                val sslKind = classifySslError(error)
                val sslError = sslKind != null
                Log.w(TAG, "ExoPlayer error code=${error.errorCodeName} ssl=${sslKind ?: "none"}")
                val transient = !sslError && (
                    error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ||
                        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED
                    )
                if (transient && playbackConfirmed && isActive && exo.playWhenReady &&
                    guard.requestRetry() == BufferGuard.Action.RETRY) {
                    onPlaybackProgress(getSnapshot())
                    onRetry()
                    if (token == playbackToken && player === exo) exo.prepare()
                    return
                }
                onBufferingChanged(false)
                stopTimers()
                val msg = if (sslError) SSL_HANDSHAKE_ERROR else error.errorCodeName.ifBlank { "原生解碼異常" }
                onPlaybackError(msg)
            }
        })

        player = exo
        exo.setMediaItem(MediaItem.fromUri(stream.streamUrl))
        exo.playWhenReady = true
        exo.prepare()
        startStartupTimeout(token)
        Log.d(TAG, "Native playback requested")
    }

    fun applyPlaybackCommand(command: PlaybackCommand, onSnapshot: ((VodPlaybackSnapshot) -> Unit)? = null) {
        val exo = player ?: return
        if (command.targetPlaying(exo.playWhenReady)) exo.play() else exo.pause()
        onSnapshot?.invoke(getSnapshot())
    }

    fun seekBy(deltaSeconds: Int, onSnapshot: ((VodPlaybackSnapshot) -> Unit)? = null) {
        val exo = player ?: return
        val durMs = exo.duration
        val curMs = exo.currentPosition.coerceAtLeast(0L)
        val rawTarget = curMs + deltaSeconds * 1000L
        val nextMs = if (durMs > 0L) {
            rawTarget.coerceIn(0L, (durMs - 1000L).coerceAtLeast(0L))
        } else {
            rawTarget.coerceAtLeast(0L)
        }
        guard.interrupt()
        exo.seekTo(nextMs)
        onSnapshot?.invoke(
            VodPlaybackSnapshot(
                isPaused = !exo.playWhenReady,
                currentSec = (nextMs / 1000L).toInt(),
                durationSec = if (durMs > 0L) (durMs / 1000L).toInt() else 0,
            )
        )
    }

    fun seekTo(targetSeconds: Int, onSnapshot: ((VodPlaybackSnapshot) -> Unit)? = null) {
        val exo = player ?: return
        val durMs = exo.duration
        val rawTarget = targetSeconds.coerceAtLeast(0) * 1000L
        val nextMs = if (durMs > 0L) {
            rawTarget.coerceIn(0L, (durMs - 1000L).coerceAtLeast(0L))
        } else {
            rawTarget
        }
        guard.interrupt()
        exo.seekTo(nextMs)
        onSnapshot?.invoke(
            VodPlaybackSnapshot(
                isPaused = !exo.playWhenReady,
                currentSec = (nextMs / 1000L).toInt(),
                durationSec = if (durMs > 0L) (durMs / 1000L).toInt() else 0,
            )
        )
    }

    fun setPlaybackRate(rate: Float) {
        playbackRate = rate.coerceIn(0.5f, 2.5f)
        player?.playbackParameters = PlaybackParameters(playbackRate)
    }

    fun setFillScreen(fill: Boolean) {
        isFillScreen = fill
        playerView?.resizeMode = if (isFillScreen) {
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        } else {
            AspectRatioFrameLayout.RESIZE_MODE_FIT
        }
    }

    fun toggleFillScreen(): Boolean {
        setFillScreen(!isFillScreen)
        return isFillScreen
    }

    fun getSnapshot(): VodPlaybackSnapshot {
        val exo = player ?: return VodPlaybackSnapshot(isPaused = true, currentSec = 0, durationSec = 0)
        val curSec = (exo.currentPosition.coerceAtLeast(0L) / 1000L).toInt()
        val durSec = if (exo.duration > 0L) (exo.duration / 1000L).toInt() else 0
        return VodPlaybackSnapshot(
            isPaused = !exo.playWhenReady,
            currentSec = curSec,
            durationSec = durSec,
        )
    }

    fun onPause() {
        stopTimers()
        guard.interrupt()
        val exo = player
        wasPlayingBeforePause = isActive && exo != null && exo.playWhenReady && !endedNotified
        exo?.pause()
    }

    fun onResume() {
        if (isActive && !endedNotified) {
            if (wasPlayingBeforePause) {
                wasPlayingBeforePause = false
                player?.play()
            }
            if (playbackConfirmed) startProgressTicker(playbackToken) else startStartupTimeout(playbackToken)
        }
    }

    fun stopAndRelease() {
        stopTimers()
        playbackToken++
        isActive = false
        playbackConfirmed = false
        endedNotified = false
        wasPlayingBeforePause = false
        onBufferingChanged(false)
        releasePlayerOnly()
        playerView?.player = null
    }

    fun shutdown() {
        stopAndRelease()
        runCatching {
            streamOkHttp.dispatcher.cancelAll()
            streamOkHttp.connectionPool.evictAll()
            streamOkHttp.dispatcher.executorService.shutdown()
        }
    }

    private fun ensurePlayerView(): PlayerView {
        playerView?.let { return it }
        val pv = PlayerView(context).apply {
            useController = false
            keepScreenOn = true
            setShutterBackgroundColor(Color.BLACK)
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            )
            setOnClickListener { onSurfaceTapped() }
        }
        host.removeAllViews()
        host.addView(pv)
        playerView = pv
        return pv
    }

    private fun releasePlayerOnly() {
        player?.let { exo ->
            runCatching {
                exo.stop()
                exo.release()
            }
        }
        player = null
    }

    private fun startStartupTimeout(token: Int) {
        stopStartupTimeout()
        val r = Runnable {
            if (token != playbackToken || playbackConfirmed || !isActive) return@Runnable
            onPlaybackError("原生串流起播逾時")
        }
        startupTimeoutRunnable = r
        mainHandler.postDelayed(r, 9000L)
    }

    private fun stopStartupTimeout() {
        startupTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        startupTimeoutRunnable = null
    }

    private fun startProgressTicker(token: Int) {
        stopProgressTicker()
        val r = object : Runnable {
            private var savedAt = SystemClock.elapsedRealtime()

            override fun run() {
                if (token != playbackToken || !isActive || endedNotified) return
                val exo = player ?: return
                val now = SystemClock.elapsedRealtime()
                val buffering = exo.playbackState == Player.STATE_BUFFERING
                val active = !isScrubbing() && exo.playWhenReady && (buffering || exo.isPlaying) &&
                    exo.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE
                when (guard.observe(now, exo.currentPosition, active, buffering)) {
                    BufferGuard.Action.RETRY -> {
                        val position = exo.currentPosition.coerceAtLeast(0L)
                        onPlaybackProgress(getSnapshot())
                        onRetry()
                        exo.stop()
                        exo.seekTo(position)
                        exo.prepare()
                    }
                    BufferGuard.Action.FALLBACK -> {
                        onPlaybackProgress(getSnapshot())
                        onPlaybackError(STALL_TIMEOUT)
                        return
                    }
                    BufferGuard.Action.WAIT -> Unit
                }
                if (now - savedAt >= 12_000L) {
                    savedAt = now
                    val snap = getSnapshot()
                    if (snap.currentSec >= 5) onPlaybackProgress(snap)
                }
                if (token == playbackToken && isActive) mainHandler.postDelayed(this, 1_000L)
            }
        }
        progressRunnable = r
        mainHandler.postDelayed(r, 1_000L)
    }

    private fun stopProgressTicker() {
        progressRunnable?.let { mainHandler.removeCallbacks(it) }
        progressRunnable = null
    }

    private fun stopTimers() {
        stopStartupTimeout()
        stopProgressTicker()
    }
}
