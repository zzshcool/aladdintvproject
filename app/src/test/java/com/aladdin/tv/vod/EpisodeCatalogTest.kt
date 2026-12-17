package com.aladdin.tv.vod

import com.aladdin.tv.vod.model.*
import org.junit.Assert.*
import org.junit.Test

class EpisodeCatalogTest {
    @Test fun parsedPageWithPartialFirstLineAndCompleteSecondLine() {
        val site = VodSite.TW_DRAMAQ
        val item = VodItem(site, "Test", site.baseUrl + "/vod/detail/123.html")
        fun block(sid: Int, range: IntRange) = """<div class="sys-source-block"><div class="sys-source-name">Line $sid</div>""" +
            range.joinToString("") { """<a class="sys-play-btn" href="/vod/play/123-$sid-$it.html">第${it}集</a>""" } + "</div>"
        val detail = com.aladdin.tv.vod.parser.VodSiteParser.parseDetail(site, block(1, 7..8) + block(2, 1..8), item)
        assertEquals(listOf(2, 8), detail.sourceLines.map { it.episodes.size })
        val episodes = EpisodeCatalog(detail, 0).episodes
        assertEquals((1..8).map { "第${it}集" }, episodes.map { it.title })
        assertEquals(List(6) { "2" } + listOf("1", "1"), episodes.map { it.sid })
    }

    @Test fun emptyPrimaryUsesAlternateSite() {
        val empty = show.copy(sourceLines = emptyList())
        assertTrue(EpisodeCatalog(empty, 0).episodes.isEmpty())
        val catalog = EpisodeCatalog(empty, 0, listOf(show))
        assertEquals(8, catalog.episodes.size)
        assertSame(show, catalog.find("", "EP01")?.detail)
    }

    @Test fun historyResolvesAfterOtherSiteArrives() {
        val limited = show.copy(sourceLines = listOf(partial))
        assertNull(EpisodeCatalog(limited, 0).find("/old", "第3集"))
        val catalog = EpisodeCatalog(limited, 0, listOf(show.copy(sourceLines = listOf(full))))
        assertEquals("/2/3", catalog.find("/old", "第3集")?.episode?.playUrl)
    }

    private fun line(id: String, numbers: IntRange) = VodSourceLine(id, id, numbers.map {
        VodEpisode(if (id == "1") "第${it}集" else "EP${it.toString().padStart(2, '0')}", "/$id/$it", it.toLong(), id)
    })
    private val partial = line("1", 7..8)
    private val full = line("2", 1..8)
    private val show = VodDetail(VodSite.DRAMASQ_NET, "測試劇", "/show", "", "", "", listOf(partial, full))

    @Test fun preferredLineHasOnlySevenAndEight() {
        val catalog = EpisodeCatalog(show, 0)
        assertEquals((1L..8L).toList(), catalog.episodes.map { it.orderNumber })
        assertEquals((1..6).map { "/2/$it" } + listOf("/1/7", "/1/8"), catalog.episodes.map { it.playUrl })
        assertEquals(1, catalog.find("/2/1", "")!!.lineIndex)
        assertEquals(0, catalog.find("/1/7", "")!!.lineIndex)
        assertEquals("/1/7", VodRules.adjacentEpisode(catalog.episodes, full.episodes[5], 1)?.playUrl)
        assertEquals("/2/6", VodRules.adjacentEpisode(catalog.episodes, partial.episodes.first(), -1)?.playUrl)
    }

    @Test fun changingPreferredLineKeepsAllEpisodesAndMapsHistory() {
        val catalog = EpisodeCatalog(show, 1)
        assertEquals(full.episodes, catalog.episodes)
        assertEquals("/2/7", catalog.find("/1/7", "第7集")?.episode?.playUrl)
    }

    @Test fun complementaryLinesAndMissingEpisode() {
        val detail = show.copy(sourceLines = listOf(partial, line("2", 1..3), line("3", 5..7)))
        assertEquals(listOf(1L,2L,3L,5L,6L,7L,8L), EpisodeCatalog(detail, 0).episodes.map { it.orderNumber })
    }

    @Test fun additionalSiteFillsOnlyMissingEpisodes() {
        val other = show.copy(site = VodSite.GIMY_TV, detailUrl = "/other", sourceLines = listOf(full))
        val catalog = EpisodeCatalog(show.copy(sourceLines = listOf(partial)), 0, listOf(other))
        assertEquals(8, catalog.episodes.size)
        assertSame(other, catalog.find("/2/1", "")?.detail)
        assertEquals(VodSite.DRAMASQ_NET, catalog.find("/1/8", "")?.detail?.site)
    }

    @Test fun previewAndBlankUrlDoNotReplaceRealEpisode() {
        val extra = full.copy(episodes = listOf(VodEpisode("第7集預告", "/preview", 7), VodEpisode("第1集", "", 1)))
        val catalog = EpisodeCatalog(show.copy(sourceLines = listOf(partial, extra)), 0)
        assertEquals(3, catalog.episodes.size)
        assertNull(catalog.find("", "第1集"))
        assertEquals("/preview", catalog.find("", "第7集預告")?.episode?.playUrl)
    }
}
