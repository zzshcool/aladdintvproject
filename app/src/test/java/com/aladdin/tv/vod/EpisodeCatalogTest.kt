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

    private fun named(id: String, vararg titles: String) = VodSourceLine(id, id,
        titles.mapIndexed { i, title -> VodEpisode(title, "/$id/$i", i.toLong(), id) })

    private fun catalog(vararg lines: VodSourceLine) =
        EpisodeCatalog(show.copy(sourceLines = lines.toList()), 0)

    @Test fun qualityVariantsDoNotRepeat() {
        val merged = catalog(named("a", "第1集", "第2集"), named("b", "第1集1080P", "第2集 720p"))
        assertEquals(listOf("第1集", "第2集"), merged.episodes.map { it.title })
        assertEquals(VodRules.episodeKey("EP01"), VodRules.episodeKey("EP01 [4K]"))
    }

    @Test fun extrasAreSelectableButNotPartOfAutoplay() {
        val merged = catalog(named("a", "第7集預告", "第8集花絮"), named("b", "第7集", "第8集"))
        assertEquals(4, merged.episodes.size)
        val first = merged.firstPlayable!!
        assertEquals("第7集", first.title)
        val next = VodRules.adjacentEpisode(merged.episodes, first, 1)!!
        assertEquals("第8集", next.title)
        assertEquals(first, VodRules.adjacentEpisode(merged.episodes, next, -1))
        assertNull(VodRules.adjacentEpisode(merged.episodes, next, 1))
        assertNull(catalog(named("a", "預告")).firstPlayable)
    }

    @Test fun descendingSingleLinePlaysForward() {
        val merged = catalog(named("a", "第8集", "第7集", "第6集"))
        assertEquals("第6集", merged.firstPlayable?.title)
        assertEquals("第7集", VodRules.adjacentEpisode(merged.episodes, merged.firstPlayable!!, 1)?.title)
    }

    @Test fun seasonAndEpisodeSortNumerically() {
        val merged = catalog(named("a", "S02E01", "S01E10"), named("b", "S01E02", "S01E01"))
        assertEquals(listOf("S01E01","S01E02","S01E10","S02E01"), merged.episodes.map { it.title })
        assertTrue(VodRules.gap(merged.episodes[1], merged.episodes[2]))
        assertFalse(VodRules.gap(merged.episodes[2], merged.episodes[3]))
    }

    @Test fun dateOrderDoesNotRequireConsecutiveDays() {
        val merged = catalog(named("a", "20261220", "20261219"), named("b", "2026-12-12", "20261219"))
        assertEquals(listOf("2026-12-12", "20261219", "20261220"), merged.episodes.map { it.title })
        assertFalse(VodRules.gap(merged.episodes[0], merged.episodes[1]))
    }

    @Test fun gapClosesAfterLateSource() {
        val limited = named("a", "1", "3")
        val initial = catalog(limited).episodes
        assertTrue(VodRules.gap(initial[0], initial[1]))
        val filled = catalog(limited, named("b", "2")).episodes
        assertFalse(VodRules.gap(filled[0], filled[1]))
        assertEquals("2", VodRules.adjacentEpisode(filled, initial[0], 1)?.title)
    }

    @Test fun fallbackUsesOnlyMatchingUntriedDetails() {
        val preview = show.copy(detailUrl = "/preview", sourceLines = listOf(named("p", "第7集預告", "第6集")))
        val mirror = show.copy(detailUrl = "/mirror", sourceLines = listOf(full))
        val merged = EpisodeCatalog(show, 0, listOf(preview, mirror))
        val alternate = merged.fallback("第7集", setOf("/show"))!!
        assertEquals("/2/7", alternate.episode.playUrl)
        assertSame(mirror, alternate.detail)
        assertNull(merged.fallback("第7集", setOf("/show", "/mirror")))
        assertNull(merged.fallback("第7集預告", emptySet()))
        assertNull(VodRules.episodeOrder("1080P"))
        val displayed = merged.find(alternate.episode.playUrl, alternate.episode.title)!!.episode
        assertEquals("/1/8", VodRules.adjacentEpisode(merged.episodes, displayed, 1)?.playUrl)
    }

    @Test fun sameLineCollapsesEpisodeClassifierAliasesWithoutDroppingExtras() {
        val line = named("gimy", "第10集", "第10期", "第11期", "第11集", "第11集預告")
        val merged = catalog(line)
        assertEquals(listOf("第10集", "第11集", "第11集預告"), merged.episodes.map { it.title })
        assertEquals(3, VodRules.countUniqueEpisodes(line.episodes))
        assertEquals("第11集", VodRules.adjacentEpisode(merged.episodes, merged.episodes[0], 1)?.title)
        assertNull(VodRules.adjacentEpisode(merged.episodes, merged.episodes[1], 1))
        val backup = show.copy(detailUrl = "/gimy", sourceLines = listOf(line))
        val cross = EpisodeCatalog(show.copy(sourceLines = listOf(named("a", "EP10"))), 0, listOf(backup))
        assertEquals("第10集", cross.fallback("EP10", setOf("/show"))?.episode?.title)
    }

    @Test fun fallbackHandlesQualityVariantsAndSingleFeatureMovies() {
        val multiQuality = show.copy(
            detailUrl = "/multi",
            sourceLines = listOf(named("q", "第7集 720P", "第7集 1080P")),
        )
        val seriesCatalog = EpisodeCatalog(show, 0, listOf(multiQuality))
        val bestQuality = seriesCatalog.fallback("第7集", setOf("/show"))!!
        assertEquals("第7集 1080P", bestQuality.episode.title)
        assertSame(multiQuality, bestQuality.detail)

        val moviePrimary = show.copy(detailUrl = "/movie-a", sourceLines = listOf(named("m1", "HD")))
        val movieBackup = show.copy(
            site = VodSite.GIMY_TV,
            detailUrl = "/movie-b",
            sourceLines = listOf(named("m2", "正片", "預告片")),
        )
        val movieCatalog = EpisodeCatalog(moviePrimary, 0, listOf(movieBackup))
        val movieFallback = movieCatalog.fallback("HD", setOf("/movie-a"))!!
        assertEquals("正片", movieFallback.episode.title)
        assertSame(movieBackup, movieFallback.detail)
    }

    @Test fun savedGroupKeepsOtherUrlsWithoutNestedCopies() {
        val a = VodItem(show.site, "show", "/a")
        val b = a.copy(detailUrl = "/b", alternateSources = listOf(a))
        assertEquals(listOf(b.copy(alternateSources = emptyList())),
            VodRules.alternates("/a", listOf(a, b), listOf(b)))
        assertEquals(listOf(a), VodRules.alternates("/b", listOf(a, b)))
    }
}
