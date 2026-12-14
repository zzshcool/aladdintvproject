package com.aladdin.tv.vod.model

/** One remote OK per startup. A late callback cannot act on a replacement request. */
internal class PendingPlay {
    companion object { const val TIMEOUT_MS = 8000L }
    enum class Action { IGNORE, WAIT, PLAY, ALREADY_PLAYING, TIMEOUT }
    private var ticket = 0L
    private var started: Long? = null
    private var deferred = false

    fun begin(now: Long, queuedAt: Long? = null): Long? {
        if (started != null) return null
        started = queuedAt ?: now
        deferred = queuedAt != null
        return ++ticket
    }

    fun cancel() { started = null }

    fun check(id: Long, now: Long, ready: Boolean, playing: Boolean): Action {
        val start = started ?: return Action.IGNORE
        if (id != ticket) return Action.IGNORE
        if (now - start >= TIMEOUT_MS) {
            cancel()
            return Action.TIMEOUT
        }
        if (!ready) {
            deferred = true
            return Action.WAIT
        }
        cancel()
        return if (deferred && playing) Action.ALREADY_PLAYING else Action.PLAY
    }
}

/** Remembers the first OK during source extraction, before either engine is available. */
internal class StartupPress {
    private var pressedAt: Long? = null

    fun remember(now: Long): Boolean {
        if (pressedAt?.let { now - it < PendingPlay.TIMEOUT_MS } == true) return false
        pressedAt = now
        return true
    }

    fun take(now: Long): Long? {
        val first = pressedAt
        cancel()
        return first?.takeIf { now - it in 0 until PendingPlay.TIMEOUT_MS }
    }

    fun cancel() { pressedAt = null }
}
