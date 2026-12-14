package com.aladdin.tv.ui.vod

import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.VodPlaySource
import com.aladdin.tv.vod.model.VodRules
import org.junit.Assert.*
import org.junit.Test

class PlaybackContinuityTest {
    private val routes = listOf("A", "B", "C").map { VodPlaySource(it, it, "/$it") }
    private val recovery = SourceRecovery()

    @Test fun stableBackupWinsWithoutChangingManualSelection() {
        recovery.start(routes, 2, "site")
        recovery.record(true)
        recovery.start(routes, 0, "site")
        assertEquals(0, recovery.index)
        assertEquals(2, recovery.nextIndex())
    }

    @Test fun stallReplacesRepeatedStartupNotifications() {
        recovery.start(routes, 1, "site")
        repeat(5) { recovery.record(true) }
        recovery.record(false)
        recovery.start(routes, 0, "site")
        assertEquals(2, recovery.nextIndex())
    }

    @Test fun differentSitesDoNotShareLineScores() {
        recovery.start(routes, 2, "site")
        recovery.record(true)
        recovery.start(routes, 0, "other")
        assertEquals(1, recovery.nextIndex())
    }

    @Test fun oldFailuresExpire() {
        repeat(24) {
            recovery.start(routes, 2, "site")
            recovery.record(it >= 12)
        }
        recovery.start(routes, 0, "site")
        assertEquals(2, recovery.nextIndex())
    }

    @Test fun skipBlankAndRepeatedEpisodesInBothDirections() {
        val a = VodEpisode("1", "/1", 1L)
        val b = VodEpisode("2", "/2", 2L)
        val list = listOf(a, a.copy(playUrl = ""), a, b, a)
        assertEquals(b, VodRules.adjacentEpisode(list, a, 1))
        assertEquals(a, VodRules.adjacentEpisode(list, b, -1))
        assertNull(VodRules.adjacentEpisode(list, b, 1))
        assertNull(VodRules.adjacentEpisode(list, a.copy(playUrl = "/missing"), 1))
    }

    @Test fun explicitEndClearsResumeEvenWithoutDuration() {
        assertEquals(0, VodRules.historyPosition(800, 0, true))
        assertEquals(800, VodRules.historyPosition(800, 0, false))
        assertEquals(0, VodRules.historyPosition(885, 900, false))
        assertEquals(884, VodRules.historyPosition(884, 900, false))
    }
}
