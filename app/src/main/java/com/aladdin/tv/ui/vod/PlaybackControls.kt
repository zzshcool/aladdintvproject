package com.aladdin.tv.ui.vod

import android.os.SystemClock
import com.aladdin.tv.vod.model.PlaybackCommand
import com.aladdin.tv.vod.ui.VodNativePlayerController
import com.aladdin.tv.vod.ui.VodPlaybackSnapshot
import com.aladdin.tv.vod.ui.VodWebPlayerController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal class RemoteSeekSteps {
    private var streak = 0
    private var lastDirection = 0
    private var lastPress = 0L

    fun next(direction: Int, now: Long): Int {
        streak = if (direction == lastDirection && now - lastPress in 0L..1200L) streak + 1 else 1
        lastDirection = direction
        lastPress = now
        return when {
            streak >= 8 -> 60
            streak >= 4 -> 30
            else -> 10
        }
    }

    fun reset() { streak = 0 }
}

internal class PlaybackControls(
    private val lifecycleScope: CoroutineScope,
    private val nativePlayerController: VodNativePlayerController,
    private val playerController: VodWebPlayerController,
    private val nativeActive: () -> Boolean,
    private val inPlayer: () -> Boolean,
    private val showPlayerOsd: (String, VodPlaybackSnapshot) -> Unit,
    private val renderOsdSnapshot: (String, VodPlaybackSnapshot) -> Unit,
    private val saveCurrentPlaybackProgress: (VodPlaybackSnapshot) -> Unit,
    private val showHint: (String) -> Unit,
) {
    private val isNativePlayerActive get() = nativeActive()
    private val steps = RemoteSeekSteps()
    private var remoteSeekCommitJob: Job? = null
    private var remoteScrubTargetSec = -1
    var dragging = false
        private set
    val pending get() = remoteSeekCommitJob?.isActive == true
    val scrubbing get() = dragging || remoteScrubTargetSec >= 0 || pending

    fun beginDrag() {
        cancelRemoteScrub()
        dragging = true
    }

    fun applyPlaybackCommand(command: PlaybackCommand, remote: Boolean) {
        if (isNativePlayerActive) {
            nativePlayerController.applyPlaybackCommand(command) { snap ->
                showPlayerOsd(if (snap.isPaused) "已暫停" else "播放中", snap)
                saveCurrentPlaybackProgress(snap)
            }
        } else {
            playerController.applyPlaybackCommand(
                command = command,
                remote = remote,
                onSnapshot = { snap ->
                    showPlayerOsd(if (snap.isPaused) "已暫停" else "播放中", snap)
                },
                onFallbackTapped = { hint ->
                    showHint(hint)
                },
            )
        }
    }

    fun seekActivePlayerBy(deltaSeconds: Int, label: String) {
        cancelRemoteScrub()
        if (isNativePlayerActive) {
            nativePlayerController.seekBy(deltaSeconds) { snap ->
                showPlayerOsd(label, snap)
                saveCurrentPlaybackProgress(snap)
            }
        } else {
            playerController.seekBy(deltaSeconds) { snap ->
                showPlayerOsd(label, snap)
                saveCurrentPlaybackProgress(snap)
            }
        }
    }

    /**
     * TV Box 遙控器左右鍵／快進退加速預覽跳轉：
     * - 單按 ±10 秒；1.2 秒內連按 4 次起加速至 ±30 秒、8 次起加速至 ±60 秒
     * - 立即更新進度條與目標時間預覽，停手 350ms 後一次執行 seekTo，避免 HLS 重複重新緩衝
     */
    fun stepRemoteScrub(direction: Int) {
        if (!isNativePlayerActive) {
            seekActivePlayerBy(direction * 10, if (direction > 0) "快轉 10 秒" else "倒退 10 秒")
            return
        }
        val stepSec = steps.next(direction, SystemClock.elapsedRealtime())
        val snap = nativePlayerController.getSnapshot()
        val baseSec = if (remoteScrubTargetSec >= 0) remoteScrubTargetSec else snap.currentSec
        val maxSec = if (snap.durationSec > 0) (snap.durationSec - 1).coerceAtLeast(0) else Int.MAX_VALUE
        val targetSec = (baseSec + direction * stepSec).coerceIn(0, maxSec)
        remoteScrubTargetSec = targetSec

        val label = if (direction > 0) "快轉 +${stepSec} 秒" else "倒退 -${stepSec} 秒"
        showPlayerOsd(label, snap.copy(currentSec = targetSec))
        scheduleDebouncedSeekTo(targetSec)
    }

    fun scheduleDebouncedSeekTo(targetSec: Int) {
        remoteSeekCommitJob?.cancel()
        remoteSeekCommitJob = lifecycleScope.launch {
            delay(350L)
            commitSeekTo(targetSec)
        }
    }

    fun commitSeekTo(targetSec: Int) {
        remoteSeekCommitJob?.cancel()
        dragging = false
        remoteScrubTargetSec = -1
        if (!inPlayer()) return
        if (isNativePlayerActive) {
            nativePlayerController.seekTo(targetSec) { snap ->
                renderOsdSnapshot(if (snap.isPaused) "已暫停" else "播放中", snap)
                saveCurrentPlaybackProgress(snap)
            }
        } else {
            playerController.seekTo(targetSec) { snap ->
                renderOsdSnapshot(if (snap.isPaused) "已暫停" else "播放中", snap)
                saveCurrentPlaybackProgress(snap)
            }
        }
    }

    fun cancelRemoteScrub() {
        remoteSeekCommitJob?.cancel()
        remoteSeekCommitJob = null
        remoteScrubTargetSec = -1
        steps.reset()
        dragging = false
    }
}
