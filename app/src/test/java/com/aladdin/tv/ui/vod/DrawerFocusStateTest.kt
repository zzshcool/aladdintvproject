package com.aladdin.tv.ui.vod

import org.junit.Assert.*
import org.junit.Test

class DrawerFocusStateTest {
    private val state = DrawerFocusState()

    @Test fun reopeningSameDrawerRejectsBothOldCallbacks() {
        var calls = 0
        state.open(PlayerDrawer.SOURCES, true)
        val staleOpen = state.guarded { calls++ }
        assertEquals(PlayerDrawer.SOURCES, state.close(true))
        val staleClose = state.guarded { calls++ }
        state.open(PlayerDrawer.SOURCES, true)
        staleOpen()
        staleClose()
        assertEquals(0, calls)
        state.guarded { calls++ }()
        assertEquals(1, calls)
    }

    @Test fun switchingPanelsKeepsOriginalToolbarButton() {
        state.open(PlayerDrawer.EPISODES, true)
        val stale = state.guarded { fail("closed episode list stole focus") }
        state.open(PlayerDrawer.SOURCES, false)
        stale()
        assertEquals(PlayerDrawer.SOURCES, state.current)
        assertEquals(PlayerDrawer.EPISODES, state.close(true))
        assertNull(state.current)
    }

    @Test fun selectionDoesNotRestoreControlsOrLeakOrigin() {
        state.open(PlayerDrawer.EPISODES, true)
        assertNull(state.close(false))
        state.open(PlayerDrawer.SOURCES, false)
        assertNull(state.close(true))
    }
}
