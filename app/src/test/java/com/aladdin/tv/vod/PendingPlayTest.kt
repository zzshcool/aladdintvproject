package com.aladdin.tv.vod

import com.aladdin.tv.vod.model.PendingPlay
import com.aladdin.tv.vod.model.PendingPlay.Action
import com.aladdin.tv.vod.model.StartupPress
import org.junit.Assert.*
import org.junit.Test

class PendingPlayTest {
    private val queue = PendingPlay()

    @Test fun extractionTimeIsIncludedInSingleTimeout() {
        val press = StartupPress()
        assertTrue(press.remember(100))
        assertFalse(press.remember(7000))
        val id = queue.begin(8000, press.take(8000))!!
        assertNull(press.take(8001))
        assertEquals(Action.TIMEOUT, queue.check(id, 8100, true, false))
    }

    @Test fun readyOnFirstProbeAfterExtractionDoesNotPauseAutoplay() {
        val press = StartupPress()
        press.remember(10)
        val id = queue.begin(200, press.take(200))!!
        assertEquals(Action.ALREADY_PLAYING, queue.check(id, 200, true, true))
    }

    @Test fun cancelledOrExpiredPressNeverReachesAnotherSource() {
        val press = StartupPress()
        press.remember(100)
        press.cancel()
        assertNull(press.take(200))
        press.remember(300)
        assertNull(press.take(8300))
        assertTrue(press.remember(8301))
        assertEquals(8301L, press.take(8400))
    }

    @Test fun earlyPressCoalescesAndDispatchesOnce() {
        val id = queue.begin(0)!!
        assertEquals(Action.WAIT, queue.check(id, 50, false, false))
        assertNull(queue.begin(60))
        assertEquals(Action.PLAY, queue.check(id, 900, true, false))
        assertEquals(Action.IGNORE, queue.check(id, 950, true, false))
    }

    @Test fun autoplayWhileWaitingDoesNotTurnIntoPause() {
        val id = queue.begin(0)!!
        queue.check(id, 0, false, false)
        assertEquals(Action.ALREADY_PLAYING, queue.check(id, 300, true, true))
    }

    @Test fun cancelledCallbackCannotStealNextRequest() {
        val old = queue.begin(0)!!
        queue.cancel()
        val next = queue.begin(100)!!
        assertEquals(Action.IGNORE, queue.check(old, 200, true, false))
        assertEquals(Action.PLAY, queue.check(next, 200, true, false))
    }

    @Test fun expiresWithoutLateClicksAndAcceptsFreshPress() {
        val id = queue.begin(100)!!
        assertEquals(Action.WAIT, queue.check(id, 8099, false, false))
        assertEquals(Action.TIMEOUT, queue.check(id, 8100, true, false))
        assertEquals(Action.IGNORE, queue.check(id, 8101, true, false))
        assertNotNull(queue.begin(8200))
    }
}
