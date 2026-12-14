package com.aladdin.tv.ui.vod

import com.aladdin.tv.vod.model.VodPlaySource
import org.junit.Assert.*
import org.junit.Test

class SourceRecoveryTest {
    private val a = VodPlaySource("a", "A", "/play")
    private val b = VodPlaySource("b", "B", "/other")
    private val recovery = SourceRecovery().apply { start(listOf(a, b), 1) }

    @Test fun preferredSourceThenRemainingSourceThenStop() {
        assertEquals(0, recovery.nextIndex())
        recovery.select(0, automatic = true)
        assertNull(recovery.nextIndex())
        recovery.fail()
        assertTrue(recovery.exhausted)
        assertFalse(recovery.shouldTryWeb(false, false))
    }

    @Test fun manualRetryOfSameSourceStartsNewRound() {
        recovery.select(0, automatic = true)
        recovery.fail()
        recovery.select(0, automatic = false)
        assertFalse(recovery.exhausted)
        assertEquals(1, recovery.nextIndex())
    }

    @Test fun duplicateNamesDoNotDetermineRouteIdentity() {
        recovery.start(listOf(a, a.copy(id = "alias", label = "mirror"),
            a.copy(cookieSid = "2"), a.copy(directStreamUrl = "/stream")), 0)
        assertEquals(2, recovery.nextIndex())
        recovery.select(2, automatic = true)
        assertEquals(3, recovery.nextIndex())
        recovery.select(3, automatic = true)
        assertNull(recovery.nextIndex())
    }

    @Test fun nativeDecodeErrorTriesWebOnlyOnce() {
        assertTrue(recovery.shouldTryWeb(stalled = false, alreadyTriedWeb = false))
        assertFalse(recovery.shouldTryWeb(stalled = false, alreadyTriedWeb = true))
    }

    @Test fun persistentStallPrefersAnotherSourceThenWebOnLastSource() {
        assertFalse(recovery.shouldTryWeb(true, false))
        recovery.select(0, automatic = true)
        assertTrue(recovery.shouldTryWeb(true, false))
    }

    @Test fun repeatedExtractionAndCloseInvalidateDelayedResults() {
        val old = recovery.beginAttempt()
        val current = recovery.beginAttempt()
        assertFalse(recovery.accepts(old))
        assertTrue(recovery.accepts(current))
        recovery.invalidate()
        assertFalse(recovery.accepts(current))
    }

    @Test fun resumeUsesRecentPositionEvenAfterBackwardSeek() {
        assertEquals(340, recovery.resumePosition(0, 340))
        assertEquals(120, recovery.resumePosition(120, 340))
        assertEquals(0, recovery.resumePosition(-1, -1))
    }
}
