package com.aladdin.tv.ui.vod

import org.junit.Assert.*
import org.junit.Test
import com.aladdin.tv.vod.model.PlaybackCommand

class PlayerInteractionTest {
    @Test fun dedicatedMediaKeysAreIdempotent() {
        for (playing in listOf(true, false)) {
            assertTrue(PlaybackCommand.PLAY.targetPlaying(playing))
            assertFalse(PlaybackCommand.PAUSE.targetPlaying(playing))
            assertEquals(!playing, PlaybackCommand.TOGGLE.targetPlaying(playing))
        }
    }

    private val input = PlayerInteraction()

    @Test fun playbackPressKeepsReleaseAfterFocusMoves() {
        assertTrue(input.pressOk(10, false, true))
        assertTrue(input.pressOk(10, true, false))
        assertTrue(input.releaseOk(10))
        assertFalse(input.releaseOk(10))
    }

    @Test fun toolbarPressDoesNotTriggerPlaybackAfterToolbarHides() {
        assertFalse(input.pressOk(20, false, false))
        assertFalse(input.pressOk(20, true, true))
        assertFalse(input.releaseOk(20))
    }

    @Test fun pauseClearsHeldKey() {
        input.pressOk(30, false, true)
        input.reset()
        assertFalse(input.releaseOk(30))
    }

    @Test fun delayedNextEpisodeRequiresUninterruptedPlayback() {
        assertTrue(input.allowAutoNext(true, true, false, false))
        assertFalse(input.allowAutoNext(false, true, false, false))
        assertFalse(input.allowAutoNext(true, false, false, false))
        assertFalse(input.allowAutoNext(true, true, true, false))
        assertFalse(input.allowAutoNext(true, true, false, true))
    }
}
