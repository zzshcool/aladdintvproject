package com.aladdin.tv.ui.vod

import android.view.View
import androidx.core.view.doOnLayout
import com.aladdin.tv.databinding.ActivityVodBrowserBinding

internal enum class PlayerDrawer { SOURCES, EPISODES }

internal class DrawerFocusState {
    var current: PlayerDrawer? = null
        private set
    private var origin: PlayerDrawer? = null
    private var version = 0L

    fun open(drawer: PlayerDrawer, fromToolbar: Boolean) {
        if (current == null) origin = drawer.takeIf { fromToolbar }
        current = drawer
        version++
    }

    fun close(restore: Boolean): PlayerDrawer? {
        val target = origin.takeIf { restore }
        origin = null
        current = null
        version++
        return target
    }

    // Ignore queued focus changes even when the same drawer is reopened.
    fun guarded(action: () -> Unit): () -> Unit {
        val ticket = version
        return { if (version == ticket) action() }
    }
}

internal class PlayerDrawers(
    private val ui: ActivityVodBrowserBinding,
    private val inPlayer: () -> Boolean,
    private val prepareOpen: () -> Unit,
    private val restoreControls: (Boolean) -> Unit,
    private val selectedIndex: (PlayerDrawer) -> Int,
) {
    private val state = DrawerFocusState()
    val isOpen get() = state.current != null

    fun toggle(drawer: PlayerDrawer) {
        if (!inPlayer()) return
        if (state.current == drawer) return close()
        state.open(drawer, ui.playerTopBar.visibility == View.VISIBLE)
        prepareOpen()
        ui.playerTopBar.visibility = View.GONE
        ui.btnPlayerShowControls.visibility = View.GONE
        val sources = drawer == PlayerDrawer.SOURCES
        ui.playerSourceDrawer.visibility = if (sources) View.VISIBLE else View.GONE
        ui.playerEpisodeDrawer.visibility = if (sources) View.GONE else View.VISIBLE
        val list = if (sources) ui.rvPlayerSources else ui.rvPlayerEpisodes
        val fallback = if (sources) ui.btnCloseSourceDrawer else ui.btnCloseEpisodeDrawer
        val index = selectedIndex(drawer)
        if (index in 0 until (list.adapter?.itemCount ?: 0)) list.scrollToPosition(index)
        val focus = state.guarded {
            if (inPlayer() && list.isShown && selectedIndex(drawer) == index) {
                val target = if (index >= 0) list.findViewHolderForAdapterPosition(index)?.itemView else null
                if (target?.requestFocus() != true) fallback.requestFocus()
            }
        }
        list.doOnLayout { focus() }
    }

    fun close(restoreTopBar: Boolean = true) {
        val target = state.close(restoreTopBar)
        ui.playerSourceDrawer.visibility = View.GONE
        ui.playerEpisodeDrawer.visibility = View.GONE
        if (!inPlayer()) return
        restoreControls(target != null)
        if (target == null) return
        val button = if (target == PlayerDrawer.SOURCES) ui.btnPlayerSwitchSource else ui.btnPlayerEpisodes
        val focus = state.guarded {
            if (inPlayer() && button.isShown) button.requestFocus()
        }
        button.post { focus() }
    }
}
