package com.aladdin.tv.ui.vod

import com.aladdin.tv.vod.model.VodSite
import org.junit.Assert.*
import org.junit.Test

class BrowsePlaybackTest {
    @Test fun repeatedSearchRejectsOlderResultWithIdenticalFilters() {
        val first = CatalogFilter(null, null, 8, search = true)
        val second = first.copy()
        second.requireCurrent(second)
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            first.requireCurrent(second)
        }
    }

    @Test fun leavingSearchRejectsLateResultAfterFilterCleared() {
        val search = CatalogFilter(null, null, 8, search = true)
        assertThrows(java.util.concurrent.CancellationException::class.java) {
            search.requireCurrent(null)
        }
    }

    @Test fun seekAcceleratesOnFourthAndEighthPress() {
        val steps = RemoteSeekSteps()
        assertEquals(listOf(10, 10, 10, 30, 30, 30, 30, 60),
            (1..8).map { steps.next(1, it * 1200L) })
    }

    @Test fun seekResetsOnDirectionChangeTimeoutAndEpisodeSwitch() {
        val steps = RemoteSeekSteps()
        repeat(5) { steps.next(1, 100L) }
        assertEquals(10, steps.next(-1, 101L))
        repeat(5) { steps.next(-1, 200L) }
        assertEquals(10, steps.next(-1, 1401L))
        repeat(5) { steps.next(-1, 1500L) }
        steps.reset()
        assertEquals(10, steps.next(-1, 1501L))
    }

    @Test fun searchDoesNotInheritCategoryYear() {
        val category = CatalogFilter(null, "2025", 8, search = false)
        assertEquals("2025", category.yearFilter)
        assertNull(category.copy(search = true).yearFilter)
    }

    @Test fun singleSiteKeepsItsOwnListings() {
        val all = CatalogFilter(null, null, 8, search = true)
        assertTrue(all.combine)
        assertFalse(all.copy(site = VodSite.GIMY_TV).combine)
    }

    @Test fun changingSearchKeywordIsContextSwitch() {
        val searchA = CatalogFilter(null, null, 8, search = true, keyword = "車頂上的玄天上帝")
        val searchB = CatalogFilter(null, null, 8, search = true, keyword = "鄉村魔髮師")
        val searchASame = CatalogFilter(null, null, 8, search = true, keyword = "車頂上的玄天上帝")
        assertTrue(searchB.isContextSwitchFrom(searchA))
        assertFalse(searchASame.isContextSwitchFrom(searchA))
        assertTrue(searchA.isContextSwitchFrom(null))
    }
}
