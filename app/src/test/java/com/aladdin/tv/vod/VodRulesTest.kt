package com.aladdin.tv.vod

import com.aladdin.tv.vod.model.*
import com.aladdin.tv.vod.data.VodCatalogMerger
import com.aladdin.tv.vod.parser.SitePageResult
import com.aladdin.tv.vod.parser.VodSiteParser
import org.junit.Assert.*
import org.junit.Test

class VodRulesTest {
    @Test fun networkAndStallShareRetryAcrossPause() {
        val g = BufferGuard()
        assertEquals(BufferGuard.Action.RETRY, g.requestRetry())
        g.observe(0, 0, true, false)
        g.observe(1000, 1000, true, false)
        g.interrupt()
        g.observe(90000, 2000, true, false)
        g.observe(91000, 2000, true, true)
        assertEquals(BufferGuard.Action.FALLBACK, g.observe(101000, 2000, true, true))
        for (i in 0..62) g.observe(102000L + i * 1000L, 3000L + i * 1000L, true, false)
        assertEquals(BufferGuard.Action.RETRY, g.requestRetry())
    }

    @Test fun allCatalogParsersKeepValidDuplicateAfterBlankTitle() {
        for (site in VodSite.entries) {
            if (site.isMacCmsApi) {
                val json = """{"page":1,"pagecount":2,"list":[{"vod_id":42,"vod_name":"測試劇","vod_pic":"${site.baseUrl}/poster.jpg","vod_year":"2026","vod_area":"台灣","vod_remarks":"已完結","vod_time":"2026-12-27 12:00:00"}]}"""
                val page = VodSiteParser.parseCatalog(site, json, "${site.baseUrl}/api.php/provide/vod/?ac=detail&t=1&pg=1")
                assertEquals(site.name, 1, page.items.size)
                val item = page.items.single()
                assertEquals(site.name, "測試劇", item.title)
                assertEquals(site.name, "2026", item.year)
                assertTrue(site.name, item.detailUrl.contains("ids=42"))
                assertTrue(site.name, VodSiteParser.parseCatalog(site, """{"list":[]}""", site.baseUrl).items.isEmpty())
                continue
            }
            fun card(title: String): String {
                val img = """<img alt="$title" src="/poster.jpg">"""
                return when (site) {
                    VodSite.TW_DRAMAQ -> """<article class='card'><a href='/vod/detail/42.html'>$img</a></article>"""
                    VodSite.DRAMASQ_NET, VodSite.DRAMASQ_TR, VodSite.CHINAQ_NET ->
                        """<div class='drama'><a href='/voddetail/42.html'>$img</a></div>"""
                    VodSite.GIMY_TV -> """<a title='$title' href='/voddetail2/42.html' class='video-pic' data-original='/poster.jpg'></a>"""
                    VodSite.AIGM_TV -> """<a href='/play/42' class='vc__pic'>$img</a><div class='vc__info'><a class='vc__title'>$title</a></div>"""
                    VodSite.DRAMAQ_XYZ -> """<div id='x' class='card'><a href='/kr/42/'>$img</a></div>"""
                    VodSite.DRAMASQ_IO -> """<div class='card'><a href='/detail/42.html'>$img</a></div>"""
                    VodSite.GIMY_AI_TW -> """<article class='poster'><div class='poster__thumb'>$img</div><h3 class='poster__title'><a href='/detail/42.html'>$title</a></h3></article>"""
                    VodSite.XIAOYA_777 -> """<li class='stui-vodlist__item'><a class='stui-vodlist__thumb' href='/vod/detail/id/42.html' title='$title' data-original='/poster.jpg'></a></li>"""
                    else -> ""
                }
            }
            val page = VodSiteParser.parseCatalog(site, card(" ") + card("測試劇") + card("重複"), site.baseUrl)
            assertEquals(site.name, 1, page.items.size)
            val item = page.items.single()
            assertEquals(site.name, "測試劇", item.title)
            assertEquals(site.name, site.baseUrl + "/poster.jpg", item.posterUrl)
            assertTrue(site.name, item.detailUrl.startsWith(site.baseUrl + "/"))
            assertTrue(site.name, VodSiteParser.parseCatalog(site, "<div>empty</div>", site.baseUrl).items.isEmpty())
        }
    }

    @Test fun sharedUrlUsesSelectedLineAndRestoresItsSid() {
        val ep = VodEpisode("第3集", "shared", 3)
        val lines = listOf(VodSourceLine("A", "1", listOf(ep)), VodSourceLine("B", "2", listOf(ep)))
        val sources = lines.map { VodPlaySource(it.sid, it.name, ep.playUrl, it.sid) }
        assertEquals(1, VodRules.preferredSource(sources, ep, lines[1]))
        assertEquals(1, VodRules.resumeTarget(lines, "shared", "第3集", "2")?.first)
        assertEquals(0, VodRules.preferredSource(sources, ep.copy(sid = "1"), lines[1]))
        assertEquals(1, VodRules.preferredSource(sources.map { it.copy(cookieSid = "") }, ep, lines[1]))
        assertEquals(0, VodRules.preferredSource(sources.take(1), ep, null))
    }

    @Test fun opaquePlayerWarnsOnceAndNeverTimesOutBlindly() {
        val guard = WebStartupGuard(0)
        assertFalse(guard.observeFrame(true, 2500, 1))
        assertTrue(guard.observeFrame(true, 6500, 3))
        assertFalse(guard.observeFrame(true, 30500, 6))
        assertFalse(guard.expired(60000))
        assertFalse(guard.stalled(10))
    }

    @Test fun readableFrameGetsFreshTimeoutAfterOpaquePlayback() {
        val guard = WebStartupGuard(0)
        guard.observeFrame(true, 2500, 1)
        guard.observeFrame(false, 40000, 10)
        assertFalse(guard.expired(59999))
        assertTrue(guard.expired(60000))
        assertFalse(guard.stalled(15))
        assertTrue(guard.stalled(16))
    }

    @Test fun startupRejectsLateCallbacksAndRetainsNormalDeadline() {
        val guard = WebStartupGuard(100)
        assertTrue(guard.accept(3))
        assertFalse(guard.accept(2))
        assertFalse(guard.accept(3))
        assertTrue(guard.accept(4))
        assertTrue(guard.expired(20100))
    }

    @Test fun failedCursorAndSuccessfulSiblingBothSurvive() {
        val failed = Triple(a.site, SitePageResult(emptyList(), "failed-p2"), java.io.IOException())
        val ok = Triple(a.site, SitePageResult(listOf(a), "next-p3"), null)
        val page = merger.buildCatalogPage(listOf(ok, failed, failed), emptyMap(), true)
        assertEquals(listOf(a), page.items)
        assertEquals(setOf(a.site to "failed-p2", a.site to "next-p3"), page.nextPageUrls.toSet())
        assertEquals(2, page.nextPageUrls.size)
        val retry = merger.buildCatalogPage(listOf(failed), emptyMap(), true)
        assertEquals(listOf(a.site to "failed-p2"), retry.nextPageUrls)
        assertTrue(retry.items.isEmpty())
    }

    @Test fun crossSiteHistoryUsesOnlyTheCurrentGroupAndKeepsProgress() {
        fun history(url: String, time: Long) = VodWatchHistoryItem(
            "site", "同名作品", url, "", "第37集", "expired", "", "", time, 612)
        val records = listOf(history("other", 99), history("a", 1), history("b", 2))
        val latest = requireNotNull(VodRules.latestHistory(records, "a", listOf(a,b)))
        assertEquals("b", latest.detailUrl)
        assertEquals(612, latest.positionSec)
        assertEquals("a", VodRules.latestHistory(records, "a", emptyList())?.detailUrl)
        assertNull(VodRules.latestHistory(records, "unrelated", emptyList()))
        val ep = VodEpisode("EP037", "new", 37)
        val lines = listOf(VodSourceLine("line", "1", listOf(ep)))
        assertEquals(ep, VodRules.resumeTarget(lines, latest.playUrl, latest.episodeTitle)?.second)
        assertNull(VodRules.resumeTarget(lines, latest.playUrl, "第38集"))
    }

    @Test fun rangesReflectDisplayedEpisodeOrder() {
        assertEquals("1–40", VodRules.rangeLabel(77, 1, 40, false))
        assertEquals("77–38", VodRules.rangeLabel(77, 1, 40, true))
        assertEquals("37–1", VodRules.rangeLabel(77, 41, 77, true))
        assertEquals("40–1", VodRules.rangeLabel(80, 41, 80, true))
    }

    @Test fun delayedMirrorWithOverlappingSiteAndDifferentDetailUrls() {
        val first = VodItem(VodSite.TW_DRAMAQ, "慾望的陷阱2026", "dq", "p1", "更新至第77集")
        val mirror = first.copy(site = VodSite.CHINAQ_NET, title = "欲望的陷阱", detailUrl = "old", posterUrl = "old-cover")
        val delayed = mirror.copy(title = "欲望的陷阱（2026）", detailUrl = "new", posterUrl = "p2", remark = "更新至76集")
        val cards = merger.mergePages(listOf(first, mirror), listOf(delayed), true)
        assertEquals(2, cards.size)
        val card = merger.mergePosters(cards, lookup = { if (it == "p1") 100L else 101L }).single()
        assertEquals(2, card.totalSiteCount)
        assertEquals(2, card.alternateSources.size)
        assertEquals("更新至第77集", VodRules.cardRemark(card))
        for (conflict in listOf(delayed.copy(year = "2024"), delayed.copy(regionTag = "日本"))) {
            val separate = merger.mergePages(listOf(first.copy(regionTag = "韓國")), listOf(conflict), true)
            assertEquals(2, merger.mergePosters(separate, lookup = { 100L }).size)
        }
    }

    @Test fun webFormattingInsideYearTag() {
        for (title in listOf("欲望的陷阱（\u200B2026）", "欲望的陷阱\u2060(2026)", "慾望的陷阱20\u200D26")) {
            val identity = VodTitle.identify(a.copy(title = title))
            assertEquals("欲望的陷阱", identity.key)
            assertEquals("2026", identity.year)
        }
    }

    @Test fun sixSitesAndOneDelayedSourceWithoutLoadedPosters() {
        val sources = VodSite.entries.filter { it != VodSite.CHINAQ_NET }.take(6).map {
            VodItem(it, "慾望的陷阱2026", it.id, remark = "更新至第77集")
        }
        val delayed = VodItem(VodSite.CHINAQ_NET, "欲望的陷阱（2026）", "delayed", remark = "更新至76集")
        val first = merger.mergePages(emptyList(), sources, true)
        for (cards in listOf(merger.mergePages(first, listOf(delayed), true),
            merger.mergePages(listOf(delayed), first, true))) {
            val card = cards.single()
            assertEquals(7, card.totalSiteCount)
            assertEquals("更新至第77集", VodRules.cardRemark(card))
            assertEquals(0, VodRules.indexOfCard(cards, "delayed"))
        }
    }

    @Test fun posterSamplesAndMetadataGuards() {
        // 9x8 luminance samples from the two family drama posters, without UI badges.
        fun hash(vararg gray: Int) = requireNotNull(PosterHash.compute(IntArray(72) { gray[it] * 0x010101 }))
        val left = hash(19,22,75,64,22,20,48,81,32,25,26,35,27,24,23,24,51,57,32,45,47,27,47,105,39,55,48,34,95,126,109,39,88,132,107,81,30,143,184,94,30,71,189,174,114,27,91,122,22,10,12,102,133,82,29,45,70,43,24,21,56,69,45,23,15,37,59,46,47,41,33,13)
        val right = hash(18,21,74,60,24,27,48,81,32,23,26,36,29,23,23,24,51,57,31,45,47,26,47,105,39,56,49,32,95,126,110,39,88,133,108,80,28,142,184,93,30,71,189,173,114,25,91,122,21,11,12,102,133,83,27,44,70,44,25,22,56,68,45,21,15,37,58,47,47,40,32,13)
        assertTrue((left xor right).countOneBits() <= 3)
        assertNull(PosterHash.compute(IntArray(72)))
        val first = a.copy(title = "家庭關係證明書", posterUrl = "a", remark = "更新至第98集", year = "2026", regionTag = "韓國")
        val other = first.copy(site = b.site, detailUrl = "b", title = "家族關係證明", posterUrl = "b")
        fun merge(item: VodItem, fingerprint: Long? = right) =
            merger.mergePosters(listOf(first, item), lookup = { if (it == "a") left else fingerprint })
        assertEquals(other, merge(other).single().alternateSources.single())
        assertEquals(2, merge(other, null).size)
        assertEquals(2, merge(other, left.inv()).size)
        assertEquals(2, merge(other.copy(title = "家族關係證明第二季")).size)
        assertEquals(2, merge(other.copy(title = "家族關係證明電影版")).size)
        assertEquals(2, merge(other.copy(title = "家族關係證明特別篇")).size)
        assertEquals(2, merge(other.copy(year = "2024")).size)
        assertEquals(2, merge(other.copy(regionTag = "日本")).size)
        assertEquals(2, merge(other.copy(remark = "")).size)
        assertEquals(2, merge(other.copy(remark = "更新至97集")).size)
        val delayed = other.copy(title = "家族關係證明書", remark = "更新至97集")
        assertEquals(1, merge(delayed).size)
        assertEquals(2, merge(delayed.copy(year = "")).size)
        assertEquals(2, merge(delayed.copy(remark = "更新至96集")).size)
        assertEquals(2, merge(delayed, left.inv()).size)
    }

    @Test fun dramaEditionLabelsAcrossPages() {
        val title = "我才不會對黑崎君說的話言聽計從"
        val first = a.copy(title = "$title(劇)", remark = "已完結")
        val second = b.copy(title = "$title(劇版)", remark = "全6集 · 已完結")
        val card = merger.mergePages(listOf(first), listOf(second), true).single()
        assertEquals(2, card.totalSiteCount)
        assertEquals("全6集 · 已完結", VodRules.cardRemark(card))
        val movie = second.copy(title = "$title(電影版)")
        assertEquals(2, merger.mergePages(listOf(first), listOf(movie), true).size)
    }

    @Test fun repeatedSiteDoesNotSplitTheCatalog() {
        val entries = VodSite.entries.take(6).mapIndexed { i, site ->
            VodItem(site, "欲望的陷阱", "url$i", remark = "更新至第77集")
        } + listOf(
            VodItem(VodSite.CHINAQ_NET, "欲望的陷阱", "one", remark = "更新更新至77集"),
            VodItem(VodSite.CHINAQ_NET, "欲望的陷阱（2026）", "two", remark = "更新至77集")
        )
        fun page(items: List<VodItem>) = merger.buildCatalogPage(
            items.groupBy { it.site }.map { Triple(it.key, SitePageResult(it.value), null) }, emptyMap(), true
        ).items
        val first = page(entries.take(4))
        val second = page(listOf(entries[6], entries[4]))
        val third = page(listOf(entries[7], entries[5]))
        assertEquals(listOf(4, 2, 2), (first + second + third).map { it.totalSiteCount })
        for (cards in listOf(page(entries), merger.mergePages(first, second + third, true),
            merger.mergePages(third, second + first, true), merger.mergePages(page(entries), third, true))) {
            val card = cards.single()
            assertEquals(7, card.totalSiteCount)
            assertEquals(7, card.alternateSources.size)
            assertEquals(entries.map { it.detailUrl }.toSet(), (listOf(card) + card.alternateSources).map { it.detailUrl }.toSet())
        }
        assertEquals("更新至77集", VodRules.cardRemark(entries[6]))
        val messages = mutableListOf<String>()
        merger.onSplit = { messages.add(it) }
        assertEquals(2, merger.mergePages(listOf(entries[6].copy(year="2025")), listOf(entries[7]), true).size)
        assertTrue(messages.single().contains("reason=year"))
        assertEquals(2, merger.mergePages(listOf(entries[6].copy(remark="")), listOf(entries[7]), true).size)
        assertTrue(messages.last().contains("same-site-insufficient-evidence"))
    }

    @Test fun groupedSourcesAcrossPages() {
        for ((left, right) in listOf("老闆，禁止辦公室戀愛" to "老板，禁止辦公室戀愛", "天賦" to "天賦2026")) {
            val items = VodSite.entries.take(7).mapIndexed { i, site ->
                VodItem(site, if (i < 5) left else right, "url$i", remark = if (i < 5) "更新至第3集" else "更新至03集")
            }
            val first = merger.mergePages(emptyList(), items.take(5), true)
            val more = merger.mergePages(emptyList(), items.drop(5), true)
            assertEquals(7, merger.mergePages(first, more, true).single().totalSiteCount)
        }
    }

    @Test fun sixSourcesWithVariantCharacters() {
        val sources = VodSite.entries.take(6).mapIndexed { i, site ->
            VodItem(site, if (i < 3) "有愛我們床上談" else "有愛我們牀上談",
                "url$i", remark = if (i < 3) "更新至第5集" else "更新至05集")
        }
        fun page(items: List<VodItem>) = merger.buildCatalogPage(
            items.map { Triple(it.site, SitePageResult(listOf(it)), null) }, emptyMap(), true
        ).items
        val left = page(sources.take(3))
        val right = page(sources.drop(3))
        for (cards in listOf(page(sources), merger.mergePages(left, right, true), merger.mergePages(right, left, true))) {
            val card = cards.single()
            assertEquals(6, card.totalSiteCount)
            assertEquals(sources.map { it.detailUrl }.toSet(), (listOf(card) + card.alternateSources).map { it.detailUrl }.toSet())
        }
    }

    @Test fun conflictingTitlesStaySeparate() {
        for ((first, second) in listOf(
            "心機（臺劇）" to "心機（日劇）",
            "慾望的陷阱2026" to "慾望的陷阱(2024)",
            "有愛我們牀上談第二季" to "有愛我們床上談第一季",
            "女帝之路外傳" to "女帝",
            "1988" to "1989",
        )) {
            val cards = merger.mergePages(listOf(a.copy(title = first)), listOf(b.copy(title = second)), true)
            assertEquals(first, 2, cards.size)
        }
    }

    @Test fun screenshotTitlePairs() {
        for ((first, second) in listOf(
            "家庭關系證明書" to "家庭關係證明書",
            "慾望的陷阱2026" to "慾望的陷阱 （2026）",
            "任何事都為你做-秘書鎮2" to "任何事都爲你做-秘書鎮2",
            "青之花器之森" to "青之花 器之森",
            "溺愛 ～ 其實，是最強英雄 ～" to "溺愛 ～ 其實，是最強英雄 ～ ",
            "我才不會對黑崎君說的話言聽計從2026" to "我才不會對黑崎君說的話言聽計從(劇)",
            "女帝之路" to "女帝",
            "心機" to "心機（臺劇）",
        )) {
            val cards = merger.mergePages(listOf(a.copy(title = first)),
                listOf(b.copy(site = VodSite.DRAMASQ_NET, title = second)), true)
            assertEquals(first, 1, cards.size)
            assertEquals(first, 2, cards.single().totalSiteCount)
        }
    }

    private val a = VodItem(VodSite.AIGM_TV, "測試", "a")
    private val b = a.copy(site = VodSite.GIMY_TV, detailUrl = "b")

    @Test fun calendarEpisodes() {
        assertEquals(VodRules.episodeKey("2026年12月1日"), VodRules.episodeKey("20261201"))
        assertNotEquals(VodRules.episodeKey("2026-12-08"), VodRules.episodeKey("2026-12-01"))
        assertNotEquals(VodRules.episodeKey("20261201上"), VodRules.episodeKey("20261201下"))
    }

    @Test fun series() {
        assertEquals(VodRules.episodeKey("第01集"), VodRules.episodeKey("EP1"))
        assertNotEquals(VodRules.episodeKey("S2E1"), VodRules.episodeKey("S2E2"))
        assertNotEquals(VodRules.episodeKey("第1集預告"), VodRules.episodeKey("第1集"))
    }

    @Test fun dualLabels() {
        val urls = VodSiteParser.categoryUrls(VodSite.AIGM_TV, VodCategory.TW_VARIETY, "2025")
        assertEquals(2, urls.distinct().size)
        assertTrue(urls.all { it.endsWith("2025.html") })
    }

    @Test fun mixedRegions() {
        for (cat in listOf(VodCategory.KR_VARIETY, VodCategory.JP_VARIETY, VodCategory.TW_VARIETY)) {
            assertNull(VodSiteParser.categoryUrl(VodSite.DRAMASQ_NET, cat))
        }
        assertNotNull(VodSiteParser.categoryUrl(VodSite.DRAMASQ_NET, VodCategory.ALL_VARIETY))
    }

    @Test fun versions() {
        assertTrue(VodRules.compatible(a,b))
        // 跨站允許跨年檔期 1 年誤差；2 年以上或同站異年維持拆分
        assertTrue(VodRules.compatible(a.copy(year="2025"), b.copy(year="2026")))
        assertFalse(VodRules.compatible(a.copy(year="2024"), b.copy(year="2026")))
        assertFalse(VodRules.compatible(a.copy(year="2025"), a.copy(detailUrl="a2", year="2026")))
        assertFalse(VodRules.compatible(a.copy(regionTag="香港"), b.copy(regionTag="台灣")))
        assertTrue(VodRules.compatible(a.copy(regionTag="臺灣"), b.copy(regionTag="台灣")))
        assertFalse(VodRules.compatible(a.copy(year="2025"), a.copy(year="2025")))
    }

    @Test fun stableSorting() {
        val card = b.copy(stats = VodStats(20261201, 20260101, 123, 8.8))
        for (sort in VodSort.entries - VodSort.ORIGINAL) {
            assertEquals(card, sort.sort(listOf(a,card)).first())
            assertEquals(listOf(a,b), sort.sort(listOf(a,b)))
        }
    }

    @Test fun retryOnlyOnce() {
        val g = BufferGuard()
        assertEquals(BufferGuard.Action.WAIT, g.sample(0,true))
        assertEquals(BufferGuard.Action.WAIT, g.sample(9999,true))
        assertEquals(BufferGuard.Action.RETRY, g.sample(10000,true))
        assertEquals(BufferGuard.Action.WAIT, g.sample(11000,true))
        assertEquals(BufferGuard.Action.FALLBACK, g.sample(21000,true))
    }

    @Test fun pauseOrSeekResetsTimer() {
        val g = BufferGuard()
        g.sample(0,true)
        g.sample(9000,false)
        assertEquals(BufferGuard.Action.WAIT, g.sample(50000,true))
    }

    @Test fun updates() {
        assertEquals(12, VodRules.progress("更新至第12集"))
        assertEquals(20261201, VodRules.progress("2026-12-01"))
        assertNull(VodRules.progress("評分 9.0"))
    }

    private val merger = VodCatalogMerger { 1 }

    @Test fun mergeTwoCursors() {
        val site = a.site
        val pages = listOf("nextA", "nextB", "nextA").map {
            Triple(site, SitePageResult(listOf(a), it), null)
        }
        val page = merger.buildCatalogPage(pages.reversed(), mapOf(site to 0), false)
        assertEquals(listOf(a), page.items)
        assertEquals(listOf(site to "nextA", site to "nextB"), page.nextPageUrls)
    }

    @Test fun duplicateAcrossPages() {
        val first = a.copy(year = "2026")
        val second = b.copy(year = "2026")
        val merged = merger.mergePages(listOf(first), listOf(second, first), true)
        assertEquals(1, merged.size)
        assertEquals(listOf(second), merged.single().alternateSources)
        assertEquals(merged, merger.mergePages(merged, listOf(second), true))
        assertEquals(2, merger.mergePages(listOf(first), listOf(second), false).size)
    }

    @Test fun partialFailureKeepsOtherLabel() {
        val results = listOf(
            Triple(a.site, SitePageResult(listOf(a), "next"), null),
            Triple(a.site, SitePageResult(emptyList()), java.io.IOException())
        )
        val page = merger.buildCatalogPage(results, emptyMap(), true)
        assertEquals(listOf(a), page.items)
        assertEquals(listOf(a.site), page.failedSites)
        assertEquals(1, page.nextPageUrls.size)
    }

    @Test fun statsFromMarkup() {
        val stats = VodSiteParser.stats("<span>更新：2026-12-01</span> 上映：2025/1/8 人氣：2.5萬 評分：8.7")
        assertEquals(VodStats(20261201, 20250108, 25000, 8.7), stats)
        assertEquals(VodStats(), VodSiteParser.stats("更新至第3集"))
    }

    @Test fun chinaYearFilter() {
        assertEquals("https://chinaq.net/vodtype/14.html?year=2025",
            VodSiteParser.categoryUrl(VodSite.CHINAQ_NET, VodCategory.TW_DRAMA, "2025"))
        assertTrue(VodSiteParser.chinaYearMatches("<h1>台劇 2025 線上看</h1>", "2025"))
        assertFalse(VodSiteParser.chinaYearMatches("<h1>台劇</h1><a>2025</a>", "2025"))
        assertFalse(VodSiteParser.chinaYearMatches("<title>台劇 2026</title>", "2025"))
    }

    @Test fun sameTitleDoesNotRequireIdenticalMetadata() {
        val first = a.copy(posterUrl = "poster1", year = "2026", regionTag = "台劇")
        val other = b.copy(posterUrl = "poster2")
        val results = listOf(first, other).map { Triple(it.site, SitePageResult(listOf(it)), null) }
        val page = merger.buildCatalogPage(results, emptyMap(), true)
        assertEquals(2, page.items.single().totalSiteCount)
        assertEquals(2, merger.mergePages(listOf(other), listOf(first), true).single().totalSiteCount)
        assertEquals(2, merger.mergePages(listOf(a), listOf(b), true).single().totalSiteCount)
    }

    @Test fun missingYearCannotJoinTwoRemakes() {
        val older = a.copy(year = "2001")
        val newer = b.copy(year = "2026")
        val unknown = a.copy(site = VodSite.CHINAQ_NET, detailUrl = "c")
        val merged = merger.mergePages(listOf(unknown), listOf(older, newer), true)
        assertEquals(2, merged.size)
        assertEquals(3, merged.sumOf { it.totalSiteCount })
    }

    @Test fun differentSeasonsStaySeparate() {
        val one = a.copy(title = "測試【第一季】")
        val two = b.copy(title = "測試【第二季】")
        assertEquals(2, merger.mergePages(listOf(one), listOf(two), true).size)
    }

    @Test fun compactYearOptions() {
        assertEquals(listOf("2026", "2025", "2024", "2023", "2022", "更早年份"), VodRules.years(2026))
        for (top in 2026..2035) {
            val groups = VodRules.olderYears(top)
            assertTrue(groups.size <= 10)
            assertTrue(groups.all { it.size in 1..10 })
            val all = VodRules.years(top).dropLast(1).map { it.toInt() } + groups.flatten()
            assertEquals((top downTo 1950).toList(), all)
        }
    }

    @Test fun restoreAfterResortAndSourceChange() {
        val merged = b.copy(alternateSources = listOf(a))
        assertEquals(1, VodRules.indexOfCard(listOf(b.copy(detailUrl = "other"), merged), a.detailUrl))
        assertEquals(-1, VodRules.indexOfCard(listOf(b), a.detailUrl))
    }

    @Test fun resumeOnlyTheRightEpisode() {
        val ep1 = VodEpisode("第1集", "new1", 1)
        val ep2 = VodEpisode("第2集", "new2", 2)
        val line = VodSourceLine("A", "1", listOf(ep1, ep2))
        assertEquals(ep2, VodRules.resumeTarget(listOf(line), "old2", "EP02")?.second)
        assertNull(VodRules.resumeTarget(listOf(line), "old3", "第3集"))
        assertNull(VodRules.resumeTarget(listOf(line.copy(episodes = listOf(ep2, ep2))), "old2", "EP02"))
        assertEquals(ep1, VodRules.resumeTarget(listOf(line), "new1", "改名")?.second)
    }

    @Test fun cardLabels() {
        assertEquals("全12集 · 已完結", VodRules.cardRemark(a.copy(remark = "全12集")))
        assertEquals("更新至3集", VodRules.cardRemark(a.copy(remark = "更新至3集")))
        assertEquals("上次：第3集", VodRules.cardRemark(a.copy(remark = "上次：第3集")))
    }

    @Test fun recoveryAfterLongPlayback() {
        val g = BufferGuard()
        for (second in 0..7200) {
            assertEquals(BufferGuard.Action.WAIT, g.observe(second * 1000L, second * 1000L, true, false))
        }
        g.observe(7201000, 7200000, true, false)
        assertEquals(BufferGuard.Action.RETRY, g.observe(7211000, 7200000, true, false))
        for (second in 0..65) g.observe(7212000 + second * 1000L, 7201000 + second * 1000L, true, false)
        g.observe(7278000, 7266000, true, true)
        assertEquals(BufferGuard.Action.RETRY, g.observe(7288000, 7266000, true, true))
    }

    @Test fun noFallbackWhilePausedOrDragging() {
        val g = BufferGuard()
        g.observe(0, 5000, true, true)
        g.observe(9000, 5000, false, true)
        assertEquals(BufferGuard.Action.WAIT, g.observe(99999, 5000, false, true))
        assertEquals(BufferGuard.Action.WAIT, g.observe(110000, 5000, true, false))
    }

    @Test fun mixedLanguageAndSeasonSpelling() {
        val first = a.copy(title = "愛與夢 第一季（2026）", remark = "更新至3集")
        for (label in listOf("爱与梦 S01", "愛與夢 Season 1", "愛與夢 第 1 季【國語版】", "愛與夢（第一季）")) {
            val other = b.copy(title = label, remark = "更新至8集")
            val card = merger.mergePages(listOf(first), listOf(other), true).single()
            assertEquals(2, card.totalSiteCount)
            assertEquals("更新至8集", VodRules.cardRemark(card))
            assertEquals("更新至3集", card.remark)
            assertEquals(other, card.alternateSources.single())
        }
    }

    @Test fun remakeSpecialAndSeasonConflicts() {
        val first = a.copy(title = "星空（2025）")
        for (label in listOf("星空(2023)", "星空【特別篇】", "星空 第二季", "星空2")) {
            assertEquals(2, merger.mergePages(listOf(first), listOf(b.copy(title = label)), true).size)
        }
    }

    @Test fun unrelatedTitlePosterMergeRequiresTightDistance() {
        val first = a.copy(title = "晨光咖啡廳", posterUrl = "p1", remark = "更新至第2集", year = "2026", regionTag = "韓國")
        val unrelated = b.copy(title = "午夜美術館", posterUrl = "p2", remark = "更新至第2集", year = "2026", regionTag = "韓國")
        assertEquals(2, merger.mergePosters(listOf(first, unrelated), lookup = { if (it == "p1") 0L else 0b11L }).size)
        val ongoingA = first.copy(remark = "更新至第6集")
        val ongoingB = unrelated.copy(remark = "更新至第6集")
        assertEquals(1, merger.mergePosters(listOf(ongoingA, ongoingB), lookup = { if (it == "p1") 0L else 0b1L }).size)
    }

    @Test fun versionChoicesSurviveMerge() {
        val first = a.copy(title = "星空（國語版）")
        val other = b.copy(title = "星空 粵語版")
        val merged = merger.mergePages(listOf(first), listOf(other), true).single()
        assertTrue(VodTitle.sourceLabel(merged).contains("國語"))
        assertTrue(VodTitle.sourceLabel(merged.alternateSources.single()).contains("粵語"))
    }

    @Test fun macCmsKeepsOtherLinesAfterM3u8() {
        val json = """
            {"list":[{"vod_id":100,"vod_name":"測試劇","vod_pic":"https://example.com/p.jpg","vod_remarks":"更新至第8集",
            "vod_play_from":"yun${'$'}${'$'}${'$'}lzm3u8",
            "vod_play_url":"第1集${'$'}https://share.test/1#第2集${'$'}https://share.test/2#第7集${'$'}https://share.test/7#第8集${'$'}https://share.test/8${'$'}${'$'}${'$'}第7集${'$'}https://cdn.test/7.m3u8#第8集${'$'}https://cdn.test/8.m3u8"}]}
        """.trimIndent()
        val detail = VodSiteParser.parseDetail(
            VodSite.LZI_API,
            json,
            VodItem(VodSite.LZI_API, "測試劇", "https://cj.lziapi.com/api.php/provide/vod/?ac=detail&ids=100"),
        )
        assertEquals(2, detail.sourceLines.size)
        assertTrue(detail.sourceLines[0].name.contains("lzm3u8"))
        assertEquals(2, detail.sourceLines[0].episodes.size)
        assertEquals(4, detail.sourceLines[1].episodes.size)
        val catalog = EpisodeCatalog(detail, 0)
        assertEquals(4, catalog.episodes.size)
    }

    @Test fun macCmsWesternAreaDoesNotMatchMalaysia() {
        assertFalse(com.aladdin.tv.vod.parser.MacCmsApiParser.matchesCategoryArea(VodCategory.WESTERN_MOVIE, "马来西亚"))
        assertFalse(com.aladdin.tv.vod.parser.MacCmsApiParser.matchesCategoryArea(VodCategory.WESTERN_MOVIE, "馬來西亞"))
        assertTrue(com.aladdin.tv.vod.parser.MacCmsApiParser.matchesCategoryArea(VodCategory.WESTERN_MOVIE, "西班牙"))
        assertTrue(com.aladdin.tv.vod.parser.MacCmsApiParser.matchesCategoryArea(VodCategory.WESTERN_MOVIE, "美国/英国"))
        assertTrue(com.aladdin.tv.vod.parser.MacCmsApiParser.matchesCategoryArea(VodCategory.TW_MOVIE, "中国台湾"))
        assertTrue(com.aladdin.tv.vod.parser.MacCmsApiParser.matchesCategoryArea(VodCategory.JP_KR_MOVIE, "韩国"))
    }

    @Test fun screenshotSplitTitlesAndXiShuoCollectionMerge() {
        // 1. Unicode non-breaking hyphen (U+2011) + 後/后
        val doubtA = a.copy(title = "Doubt\u201115年后的复仇\u2011", detailUrl = "d1", year = "2026")
        val doubtB = b.copy(title = "Doubt-15年後的復仇", detailUrl = "d2", year = "2026")
        val mergedDoubt = merger.mergePages(listOf(doubtA), listOf(doubtB), true).single()
        assertEquals("Doubt-15年後的復仇", mergedDoubt.title)

        // 2. 無括號地區尾綴（女帝 日劇 vs 女帝(日剧)）
        val empressA = a.copy(title = "女帝 日劇", detailUrl = "e1")
        val empressB = b.copy(title = "女帝(日剧)", detailUrl = "e2")
        assertEquals(1, merger.mergePages(listOf(empressA), listOf(empressB), true).size)

        // 3. 繁體標題優先（小孩才做选择 vs 小孩才做選擇）
        val choiceA = a.copy(site = VodSite.LZI_API, title = "小孩才做选择", detailUrl = "c1", year = "2026", regionTag = "台灣")
        val choiceB = b.copy(site = VodSite.TW_DRAMAQ, title = "小孩才做選擇", detailUrl = "c2", year = "2026", regionTag = "台灣")
        val mergedChoice = merger.mergePages(listOf(choiceA), listOf(choiceB), true).single()
        assertEquals("小孩才做選擇", mergedChoice.title)

        // 4. 戲說台灣單元劇歸納為單張系列卡
        val units = listOf(
            VodItem(VodSite.LZI_API, "【戏说台湾】蜘蛛笑笑十八娆", "x1", year = "2026"),
            VodItem(VodSite.LZI_API, "【戏说台湾】上帝公度蚕妖", "x2", year = "2026"),
            VodItem(VodSite.LZI_API, "【戏说台湾】金虎爷镇邪灵", "x3", year = "2026"),
        )
        val mergedSeries = merger.mergePages(units, emptyList(), true).single()
        assertEquals("戲說台灣", mergedSeries.title)
        assertEquals("共 3 個單元", mergedSeries.remark)
        assertEquals(2, mergedSeries.alternateSources.size)
    }

    @Test fun traditionalDisplayConversionAndNoiseTagsAndFuzzyMerge() {
        // 1. 保守簡轉繁（轉安全一對一字元，不誤改歧義字「后」「台」「复」）
        assertEquals("小孩才做選擇", VodTitle.toTraditionalDisplay("小孩才做选择"))
        assertEquals("皇后在台灣", VodTitle.toTraditionalDisplay("皇后在台湾"))
        assertEquals("戲說台灣", VodTitle.toTraditionalDisplay("戏说台湾"))
        assertEquals("Doubt-15年后的复仇", VodTitle.toTraditionalDisplay("Doubt-15年后的复仇"))

        // 2. 新增分類前綴、地區括號與畫質／解說尾綴
        val taggedA = a.copy(title = "【電影】沙丘3 TC中字", detailUrl = "n1", year = "2026")
        val taggedB = b.copy(title = "沙丘3【美國】搶先版", detailUrl = "n2", year = "2026")
        assertEquals(1, merger.mergePages(listOf(taggedA), listOf(taggedB), true).size)

        val commentaryA = a.copy(title = "星際效應 電影解說", detailUrl = "cm1", year = "2014")
        val commentaryB = b.copy(title = "星際效應 導演剪輯版", detailUrl = "cm2", year = "2014")
        assertEquals(1, merger.mergePages(listOf(commentaryA), listOf(commentaryB), true).size)

        // 3. 無海報雜湊時的嚴格模糊合併（同年份、同國家、同集數、高重疊且無季數／數字衝突）
        val familyA = a.copy(title = "家庭關係證明書", detailUrl = "f1", year = "2026", regionTag = "韓國", remark = "更新至第98集")
        val familyB = b.copy(title = "家族關係證明", detailUrl = "f2", year = "2026", regionTag = "韓國", remark = "更新至98集")
        assertEquals(1, merger.mergePages(listOf(familyA), listOf(familyB), true).size)

        // 負向保護：年份、國家、集數、季數或數字任一不同皆不可模糊合併
        assertEquals(2, merger.mergePages(listOf(familyA), listOf(familyB.copy(year = "2025")), true).size)
        assertEquals(2, merger.mergePages(listOf(familyA), listOf(familyB.copy(regionTag = "日本")), true).size)
        assertEquals(2, merger.mergePages(listOf(familyA), listOf(familyB.copy(remark = "更新至97集")), true).size)
        assertEquals(2, merger.mergePages(listOf(familyA), listOf(familyB.copy(title = "家族關係證明第二季")), true).size)
        assertEquals(
            2,
            merger.mergePages(
                listOf(a.copy(title = "請回答1988", detailUrl = "r1", year = "2015", regionTag = "韓國", remark = "全20集")),
                listOf(b.copy(title = "請回答1989", detailUrl = "r2", year = "2015", regionTag = "韓國", remark = "全20集")),
                true,
            ).size,
        )
    }

    @Test fun posterNccSecondaryMatchAndMacCmsAliases() {
        // 1. 截圖案例：完全不同譯名（老板的露骨取嚮 vs BOSS的甜蜜誘惑），dHash 距離 = 2
        val baseThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> ((i * 7 + (i / 18) * 19) % 200 + 20).toByte() }
        val shiftedThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> (((baseThumb[i].toInt() and 255) + 12).coerceAtMost(255)).toByte() }
        val differentThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> (255 - (baseThumb[i].toInt() and 255)).toByte() }
        val flatThumb = ByteArray(PosterHash.THUMB_BYTES) { 128.toByte() }
        assertTrue(PosterHash.ncc(baseThumb, shiftedThumb) >= 0.99)
        assertTrue(PosterHash.ncc(baseThumb, differentThumb) < 0.0)
        assertEquals(0.0, PosterHash.ncc(baseThumb, flatThumb), 0.0001)

        val left = a.copy(title = "老板的露骨取嚮", detailUrl = "boss1", posterUrl = "p_boss_1", year = "2026", regionTag = "韓國", remark = "全12集 · 已完結")
        val right = b.copy(title = "BOSS的甜蜜誘惑", detailUrl = "boss2", posterUrl = "p_boss_2", year = "2026", regionTag = "韓國", remark = "更新至12集")
        val hashLookup: (String) -> Long? = { url -> if (url == "p_boss_1") 0L else 0b11L }

        // 無縮圖時維持嚴格 distance <= 1 行為
        assertEquals(2, merger.mergePosters(listOf(left, right), hashLookup).size)
        // 有高相似度縮圖（NCC >= 0.92）時允許在 distance 2..3 合併
        assertEquals(
            1,
            merger.mergePosters(listOf(left, right), hashLookup) { url ->
                if (url == "p_boss_1") baseThumb else shiftedThumb
            }.size,
        )
        // 不同縮圖仍拒絕合併
        assertEquals(
            2,
            merger.mergePosters(listOf(left, right), hashLookup) { url ->
                if (url == "p_boss_1") baseThumb else differentThumb
            }.size,
        )

        // 2. MacCMS API vod_sub 別名解析與雙向合併
        val json = """{"page":1,"pagecount":1,"list":[{"vod_id":77,"vod_name":"老板的露骨取向","vod_sub":"BOSS的甜蜜誘惑, 韓劇","vod_pic":"https://x.test/p.jpg","vod_year":"2026","vod_area":"韩国","vod_remarks":"全12集"}]}"""
        val parsed = VodSiteParser.parseCatalog(VodSite.LZI_API, json, "${VodSite.LZI_API.baseUrl}/api.php/provide/vod/?ac=detail&t=15&pg=1")
        val apiItem = parsed.items.single()
        assertEquals(listOf("BOSS的甜蜜誘惑"), apiItem.aliases)
        assertEquals(1, merger.mergePages(listOf(right), listOf(apiItem), true).size)
        assertEquals(1, merger.mergePages(listOf(apiItem), listOf(right), true).size)
        // 不同季不可被別名誤併
        assertEquals(2, merger.mergePages(listOf(right.copy(title = "BOSS的甜蜜誘惑 第二季")), listOf(apiItem), true).size)
    }

    @Test fun seriesCollectionSurvivesPaginationAndKeepsUnitBackups() {
        val u1a = VodItem(VodSite.LZI_API, "【戏说台湾】蜘蛛笑笑十八娆", "x1a", year = "2026")
        val u1b = VodItem(VodSite.SUONI_API, "【戏说台湾】蜘蛛笑笑十八娆", "x1b", year = "2026")
        val u2 = VodItem(VodSite.LZI_API, "【戏说台湾】上帝公度蚕妖", "x2", year = "2026")
        val u3 = VodItem(VodSite.FFZY_API, "【戏说台湾】金虎爷镇邪灵", "x3", year = "2026")

        val page1 = merger.mergePages(listOf(u1a, u1b, u2), emptyList(), true)
        assertEquals(1, page1.size)
        assertEquals("戲說台灣", page1.single().title)
        assertEquals(2, page1.single().seriesMembers.size)
        // 同單元多來源須保存於該單元的 alternateSources
        assertEquals(1, page1.single().seriesMembers.first().alternateSources.size)

        // 翻頁加入第 3 個單元後重新合併，仍只會有 1 張系列卡且 3 個單元全數保留
        val page2 = merger.mergePages(page1, listOf(u3), true)
        assertEquals(1, page2.size)
        assertEquals("戲說台灣", page2.single().title)
        assertEquals("共 3 個單元", page2.single().remark)
        assertEquals(3, page2.single().seriesMembers.size)
        assertEquals(1, page2.single().seriesMembers.first().alternateSources.size)
        // 集合卡不可被海報指紋誤併入單一作品
        val normal = VodItem(VodSite.GIMY_TV, "別的作品", "other", posterUrl = "p_same", year = "2026", regionTag = "台灣", remark = "全12集")
        val withPoster = page2.single().copy(posterUrl = "p_same")
        assertEquals(2, merger.mergePosters(listOf(withPoster, normal), lookup = { 100L }).size)
    }

    @Test fun titleKeyCacheDistinguishesSameTitleDifferentYears() {
        val y2024 = VodItem(VodSite.LZI_API, "測試劇2024", "ty1", year = "2024", regionTag = "韓國", remark = "全12集", posterUrl = "pt1")
        val y2023 = VodItem(VodSite.LZI_API, "測試劇2024", "ty2", year = "2023", regionTag = "韓國", remark = "全12集", posterUrl = "pt2")
        val blankYear = VodItem(VodSite.GIMY_TV, "測試劇2024", "ty3", year = "", regionTag = "韓國", remark = "全12集", posterUrl = "pt3")

        // 同站同名不同年，無論輸入順序皆須各自獨立（不可誤共用 key）
        assertEquals("测试剧", VodTitle.identify(y2024).key)
        assertEquals("测试剧2024", VodTitle.identify(y2023).key)
        assertEquals(2, merger.mergePages(listOf(y2024), listOf(y2023), true).size)
        assertEquals(2, merger.mergePages(listOf(y2023), listOf(y2024), true).size)
        assertEquals(2, merger.mergePosters(listOf(y2024, y2023), lookup = { 100L }).size)
        assertEquals(2, merger.mergePosters(listOf(y2023, y2024), lookup = { 100L }).size)

        // 年份空白時尾年應視為 2024，與 y2024 同組而與 y2023 不同組
        assertEquals(1, merger.mergePages(listOf(y2024), listOf(blankYear), true).size)
        assertEquals(2, merger.mergePages(listOf(y2023), listOf(blankYear), true).size)
    }

    @Test fun simplifiedSearchMovieSingleMergeAndXiaoyaLineRanking() {
        // 1. 簡體搜尋轉換與 MacCMS API 搜尋 URL
        assertEquals("车顶上的玄天上帝", VodTitle.toSimplifiedSearch("車頂上的玄天上帝"))
        val ffzySearch = VodSiteParser.searchUrl(VodSite.FFZY_API, "車頂上的玄天上帝").orEmpty()
        assertTrue(ffzySearch.contains("%E8%BD%A6%E9%A1%B6%E4%B8%8A%E7%9A%84%E7%8E%84%E5%A4%A9%E4%B8%8A%E5%B8%9D"))

        // 2. 電影單集標籤（正片／HD／HD中字）歸併為單一入口，語音版維持區隔
        assertEquals(VodRules.episodeKey("正片"), VodRules.episodeKey("HD"))
        assertEquals(VodRules.episodeKey("HD"), VodRules.episodeKey("HD中字"))
        assertNotEquals(VodRules.episodeKey("HD國語"), VodRules.episodeKey("HD粵語"))
        val movieDetail = VodDetail(
            site = VodSite.XIAOYA_777,
            title = "車頂上的玄天上帝",
            detailUrl = "https://777tv.ai/vod/detail/id/266617.html",
            posterUrl = "",
            remark = "HD",
            synopsis = "",
            sourceLines = listOf(
                VodSourceLine("光速線路", "5", listOf(VodEpisode("正片", "https://play.777tv.ai/5", 1, "5"))),
                VodSourceLine("豪華線路", "7", listOf(VodEpisode("HD", "https://play.777tv.ai/7", 1, "7"))),
                VodSourceLine("優質線路", "13", listOf(VodEpisode("HD中字", "https://play.777tv.ai/13", 1, "13"))),
            ),
        )
        assertEquals(1, EpisodeCatalog(movieDetail, 0).episodes.size)

        // 3. 小鴨影音解析真實線路名（含前置 <h4> 劇情介紹區塊）、套用穩定度排序（速播線路排後）並回填詳情頁海報
        val html = """
            <h1>車頂上的玄天上帝</h1>
            <div class="stui-content__thumb"><img data-original="https://img.example/poster.jpg" /></div>
            <div class="stui-pannel clearfix" id="desc">
                <div class="stui-pannel__head clearfix"><h4 class="title"> 劇情介紹 </h4></div>
                <div class="stui-content__desc"><p>簡介內容</p></div>
            </div>
            <div class="stui-pannel clearfix">
                <div class="stui-pannel__head clearfix"><h4 class="title"> 速播線路 </h4></div>
                <ul class="stui-content__playlist clearfix"><li><a href="//play.777tv.ai/vod/play/id/266617/sid/8/nid/1.html">正片</a></li></ul>
            </div>
            <div class="stui-pannel clearfix">
                <div class="stui-pannel__head clearfix"><h4 class="title"> 光速線路 </h4></div>
                <ul class="stui-content__playlist clearfix"><li><a href="//play.777tv.ai/vod/play/id/266617/sid/5/nid/1.html">HD</a></li></ul>
            </div>
            <div class="stui-pannel clearfix">
                <div class="stui-pannel__head clearfix"><h4 class="title"> 豪華線路 </h4></div>
                <ul class="stui-content__playlist clearfix"><li><a href="//play.777tv.ai/vod/play/id/266617/sid/7/nid/1.html">HD中字</a></li></ul>
            </div>
        """.trimIndent()
        val parsed = VodSiteParser.parseDetail(
            VodSite.XIAOYA_777,
            html,
            VodItem(VodSite.XIAOYA_777, "車頂上的玄天上帝", "https://777tv.ai/vod/detail/id/266617.html"),
        )
        assertEquals("https://img.example/poster.jpg", parsed.posterUrl)
        assertEquals(listOf("光速線路", "豪華線路", "速播線路"), parsed.sourceLines.map { it.name })
    }

    @Test fun croppedPosterNccNonNumericRemarksAndSubtitleBracketsMerge() {
        val baseThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> ((i * 7 + (i / 18) * 19) % 200 + 20).toByte() }
        val similarThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> (((baseThumb[i].toInt() and 255) + 8).coerceAtMost(255)).toByte() }
        val diffThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> (255 - (baseThumb[i].toInt() and 255)).toByte() }

        // 1. 截圖案例：鄉村魔髮師第二季 vs 小鎮魔發師第二季，跨站微裁切 dHash 距離 = 5 且 NCC 高相似
        val barberA = VodItem(VodSite.AIGM_TV, "鄉村魔髮師第二季", "barber_a", "p_barber_a", "更新至05期", "韓國", "2026")
        val barberB = VodItem(VodSite.TW_DRAMAQ, "小鎮魔發師第二季", "barber_b", "p_barber_b", "更新第05集", "韓國", "2026")
        val dist5Hash: (String) -> Long? = { if (it == "p_barber_a") 0L else 0b11111L }
        // 無縮圖時維持嚴格距離 <= 3，不誤併
        assertEquals(2, merger.mergePosters(listOf(barberA, barberB), dist5Hash).size)
        // 有高相似度縮圖（NCC >= 0.92）時即使 dHash = 5 亦正確合併
        assertEquals(
            1,
            merger.mergePosters(listOf(barberA, barberB), dist5Hash) {
                if (it == "p_barber_a") baseThumb else similarThumb
            }.size,
        )
        // 縮圖不相似時仍拒絕合併
        assertEquals(
            2,
            merger.mergePosters(listOf(barberA, barberB), dist5Hash) {
                if (it == "p_barber_a") baseThumb else diffThumb
            }.size,
        )

        // 2. 截圖案例：2026 SBS 歌謠大戰 (30週年歌謠大戰) vs 2026 SBS 歌謠大戰（含括號副標題＋HD中字非數字集數）
        val sbsA = VodItem(VodSite.SUONI_API, "2026 SBS 歌謠大戰 (30週年歌謠大戰)", "sbs_a", "p_sbs_a", "更新第04集", "韓國", "2026")
        val sbsB = VodItem(VodSite.AIGM_TV, "2026 SBS 歌謠大戰", "sbs_b", "p_sbs_b", "HD中字", "韓國", "2026")
        // 透過括號副標題別名在無海報時即可直接合併
        assertEquals(1, merger.mergePages(listOf(sbsA), listOf(sbsB), true).size)
        assertEquals(1, merger.mergePages(listOf(sbsB), listOf(sbsA), true).size)
        // 透過海報 NCC 即使一方為 HD中字（非數字集數）亦可合併
        val dist1Hash: (String) -> Long? = { if (it == "p_sbs_a") 0L else 1L }
        assertEquals(
            1,
            merger.mergePosters(listOf(sbsA, sbsB), dist1Hash) {
                if (it == "p_sbs_a") baseThumb else similarThumb
            }.size,
        )
        // 負向保護：括號內為版次／季數時不可誤拆並合併
        val seasonOne = VodItem(VodSite.AIGM_TV, "星空", "star_1", "p_star_1", "HD中字", "韓國", "2026")
        val seasonTwo = VodItem(VodSite.TW_DRAMAQ, "星空 (第二季)", "star_2", "p_star_2", "全12集", "韓國", "2026")
        assertEquals(2, merger.mergePages(listOf(seasonOne), listOf(seasonTwo), true).size)
        assertEquals(
            2,
            merger.mergePosters(listOf(seasonOne, seasonTwo), { 0L }) { baseThumb }.size,
        )
    }

    @Test fun httpClientDistinguishesFreshCacheFromStaleFallback() {
        val tempDir = java.nio.file.Files.createTempDirectory("vod-http-stale-test").toFile()
        try {
            val client = com.aladdin.tv.vod.network.VodHttpClient(
                cacheDir = tempDir,
                cacheTtlMs = java.util.concurrent.TimeUnit.HOURS.toMillis(1),
            )
            val url = "http://offline.invalid/catalog"
            val digest = java.security.MessageDigest.getInstance("SHA-256")
                .digest("$url|".toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
            val cacheFolder = java.io.File(tempDir, "vod-html-cache").apply { mkdirs() }
            val cacheFile = java.io.File(cacheFolder, digest).apply { writeText("<html>cached-ok</html>", Charsets.UTF_8) }

            // 1. 新鮮快取（10 分鐘前）：fromCache=true、isStaleFallback=false
            cacheFile.setLastModified(System.currentTimeMillis() - java.util.concurrent.TimeUnit.MINUTES.toMillis(10))
            val fresh = client.fetchHtmlWithMeta(url, fallbackToStaleOnError = true)
            assertTrue(fresh.fromCache)
            assertFalse(fresh.isStaleFallback)
            assertNull(fresh.fallbackError)
            assertEquals("<html>cached-ok</html>", fresh.html)

            // 2. 過期快取救援（2 小時前）：請求失敗後回傳舊快取，且明確標記 isStaleFallback=true
            cacheFile.setLastModified(System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(2))
            val stale = client.fetchHtmlWithMeta(url, fallbackToStaleOnError = true)
            assertTrue(stale.fromCache)
            assertTrue(stale.isStaleFallback)
            assertNotNull(stale.fallbackError)
            assertEquals("<html>cached-ok</html>", stale.html)

            // 3. 超過 14 天上限（384 小時前）：拒絕救援並拋出 IOException
            cacheFile.setLastModified(System.currentTimeMillis() - java.util.concurrent.TimeUnit.HOURS.toMillis(384))
            assertThrows(java.io.IOException::class.java) {
                client.fetchHtmlWithMeta(url, fallbackToStaleOnError = true)
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test fun searchRelevanceFilterYearSuffixAndSameTitleLaggedPosterMerge() {
        // 1. 過濾忽略 wd 參數或單字誤中的無關搜尋結果
        assertTrue(VodTitle.matchesSearchKeyword(a.copy(title = "車頂上的玄天上帝"), "車頂上的玄天上帝"))
        assertFalse(VodTitle.matchesSearchKeyword(a.copy(title = "一品布衣5：入蜀篇"), "車頂上的玄天上帝"))
        assertFalse(VodTitle.matchesSearchKeyword(a.copy(title = "西行囚車"), "車頂上的玄天上帝"))
        assertFalse(VodTitle.matchesSearchKeyword(a.copy(title = "常在妳左右"), "車頂上的玄天上帝"))
        assertTrue(VodTitle.matchesSearchKeyword(a.copy(title = "嗨！營業中第四季"), "嗨！營業中"))
        assertTrue(VodTitle.matchesSearchKeyword(a.copy(title = "繼續營業中"), "嗨！營業中"))
        assertFalse(VodTitle.matchesSearchKeyword(a.copy(title = "嗨！道奇"), "嗨！營業中"))
        assertFalse(VodSite.WUJIN_API.supportsSearch)

        // 2. 2026年SBS歌謠大戰 與 2026 SBS 歌謠大戰 (30週年歌謠大戰) 合併為單張卡
        val sbsYearSuffix = VodItem(VodSite.LZI_API, "2026年SBS歌謠大戰", "sbs_y1", year = "2026", regionTag = "韓國", remark = "全2期")
        val sbsSubtitle = VodItem(VodSite.SUONI_API, "2026 SBS 歌謠大戰 (30週年歌謠大戰)", "sbs_y2", year = "2026", regionTag = "韓國", remark = "全4集")
        assertEquals(1, merger.mergePages(listOf(sbsSubtitle), listOf(sbsYearSuffix), true).size)

        // 3. 同片名同海報但慢站落後數集（更新至14集 vs 更新至17集）在高 NCC 驗證下合併
        val baseThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> ((i * 7 + (i / 18) * 19) % 200 + 20).toByte() }
        val sameThumb = ByteArray(PosterHash.THUMB_BYTES) { i -> (((baseThumb[i].toInt() and 255) + 4).coerceAtMost(255)).toByte() }
        val lagA = VodItem(VodSite.TW_DRAMAQ, "嗨！營業中第四季", "lag_a", "p_lag_a", "更新至14集", "台灣", "2024")
        val lagB = VodItem(VodSite.TW_DRAMAQ, "嗨！營業中第四季", "lag_b", "p_lag_b", "更新至17集", "台灣", "2024")
        // 無縮圖時維持原保護不誤併
        assertEquals(2, merger.mergePosters(listOf(lagA, lagB), { 100L }).size)
        // 有高相似度縮圖（NCC >= 0.95）時允許合併
        assertEquals(
            1,
            merger.mergePosters(listOf(lagA, lagB), { 100L }) { if (it == "p_lag_a") baseThumb else sameThumb }.size,
        )
    }
}
