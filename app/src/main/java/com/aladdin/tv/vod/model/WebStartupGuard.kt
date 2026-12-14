package com.aladdin.tv.vod.model

/** One watchdog run. An inaccessible frame gives no evidence of success or failure. */
internal class WebStartupGuard(startMs: Long) {
    private var deadline = startMs + 20_000L
    var opaque = false
        private set
    private var notified = false
    var tick = 0
    private var lastResult = 0
    private var readableSince = 0
    fun stalled(result: Int) = !opaque && result - readableSince >= 6

    fun expired(now: Long) = !opaque && now >= deadline

    fun accept(result: Int): Boolean {
        if (result <= lastResult) return false
        lastResult = result
        return true
    }

    fun observeFrame(inaccessible: Boolean, now: Long, result: Int): Boolean {
        if (opaque && !inaccessible) {
            deadline = now + 20_000L
            readableSince = result
        }
        opaque = inaccessible
        if (!opaque || notified || result < 3) return false
        notified = true
        return true
    }
}
