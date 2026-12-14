package com.aladdin.tv.ui.vod

/** Keep the initial OK target through repeats and key-up, even when focus moves. */
internal class PlayerInteraction {
    private var consumedDown: Long? = null

    fun pressOk(downTime: Long, repeat: Boolean, toggle: Boolean): Boolean {
        if (!repeat) consumedDown = downTime.takeIf { toggle }
        return consumedDown == downTime
    }

    fun releaseOk(downTime: Long): Boolean {
        if (consumedDown != downTime) return false
        consumedDown = null
        return true
    }

    fun reset() { consumedDown = null }

    fun allowAutoNext(resumed: Boolean, sameEpisode: Boolean, drawerOpen: Boolean, dialogOpen: Boolean) =
        resumed && sameEpisode && !drawerOpen && !dialogOpen
}
