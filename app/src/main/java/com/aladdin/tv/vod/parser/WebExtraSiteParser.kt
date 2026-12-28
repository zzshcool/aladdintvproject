package com.aladdin.tv.vod.parser

import com.aladdin.tv.vod.model.VodCategory
import com.aladdin.tv.vod.model.VodDetail
import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.model.VodSourceLine
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import java.net.URLEncoder

/**
 * 新增繁體網頁站解析器（已實測 HTTP 200 且無 Cloudflare 攔截）：
 * - GimyAI (`gimyai.tw`)：`<article class="poster">` 結構，`/genre/{id}.html`
 * - 小鴨影音 (`777tv.ai`)：Stui/MacCMS 結構，`<li class="stui-vodlist__item">`，`/vod/show/area/.../id/{id}.html`
 */
object WebExtraSiteParser {

    private val tagRegex = Regex("""<[^>]+>""")
    private val wsRegex = Regex("""\s+""")
    private val year4Regex = Regex("""(?<!\d)((?:19|20)\d{2})(?!\d)""")
    private val nextPageRegex = Regex(
        """<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>\s*(?:下一頁|下一页|Next)(?:\s*[›»])?\s*</a>""",
        RegexOption.IGNORE_CASE,
    )

    fun categoryUrls(site: VodSite, category: VodCategory, year: String? = null): List<String> {
        val yr = year?.trim()?.takeIf { Regex("""^\d{4}$""").matches(it) }
        return when (site) {
            VodSite.GIMY_AI_TW -> {
                if (yr != null) return emptyList()
                val path = when (category) {
                    VodCategory.TW_DRAMA -> "/genre/14.html"
                    VodCategory.KR_DRAMA -> "/genre/20.html"
                    VodCategory.JP_DRAMA -> "/genre/15.html"
                    VodCategory.ALL_MOVIE -> "/genre/1.html"
                    VodCategory.ALL_VARIETY -> "/genre/29.html"
                    VodCategory.ALL_ANIME -> "/genre/4.html"
                    VodCategory.TW_MOVIE,
                    VodCategory.JP_KR_MOVIE,
                    VodCategory.WESTERN_MOVIE,
                    VodCategory.TW_VARIETY,
                    VodCategory.KR_VARIETY,
                    VodCategory.JP_VARIETY,
                    VodCategory.JP_ANIME,
                    -> return emptyList()
                }
                listOf("https://gimyai.tw$path")
            }

            VodSite.XIAOYA_777 -> {
                val yrSeg = if (yr != null) "/year/$yr" else ""
                fun show(id: Int, area: String? = null): String {
                    val areaSeg = if (area != null) "/area/${URLEncoder.encode(area, "UTF-8").replace("+", "%20")}" else ""
                    return "https://777tv.ai/vod/show$areaSeg/id/$id$yrSeg.html"
                }
                when (category) {
                    VodCategory.TW_DRAMA -> listOf(show(2, "臺灣"))
                    VodCategory.KR_DRAMA -> listOf(show(2, "韓國"))
                    VodCategory.JP_DRAMA -> listOf(show(2, "日本"))
                    VodCategory.ALL_MOVIE -> listOf(show(1))
                    VodCategory.TW_MOVIE -> listOf(show(1, "臺灣"))
                    VodCategory.JP_KR_MOVIE -> listOf(show(1, "日本"), show(1, "韓國"))
                    VodCategory.WESTERN_MOVIE -> listOf(show(1, "美國"), show(1, "歐美"))
                    VodCategory.TW_VARIETY -> listOf(show(29, "臺灣"))
                    VodCategory.KR_VARIETY -> listOf(show(29, "韓國"))
                    VodCategory.JP_VARIETY -> listOf(show(29, "日本"))
                    VodCategory.ALL_VARIETY -> listOf(show(29))
                    VodCategory.JP_ANIME -> listOf(show(30, "日本"))
                    VodCategory.ALL_ANIME -> listOf(show(30))
                }
            }

            else -> emptyList()
        }
    }

    fun searchUrl(site: VodSite, keyword: String): String? = when (site) {
        VodSite.XIAOYA_777 -> {
            val encoded = URLEncoder.encode(keyword.trim(), "UTF-8").replace("+", "%20")
            "https://777tv.ai/vod/search.html?wd=$encoded"
        }
        else -> null
    }

    fun parseCatalog(site: VodSite, html: String, pageUrl: String): SitePageResult = when (site) {
        VodSite.GIMY_AI_TW -> parseGimyAiCatalog(html, pageUrl)
        VodSite.XIAOYA_777 -> parseXiaoyaCatalog(html, pageUrl)
        else -> SitePageResult(emptyList())
    }

    fun parseDetail(site: VodSite, html: String, fallbackItem: VodItem): VodDetail = when (site) {
        VodSite.GIMY_AI_TW -> parseGimyAiDetail(html, fallbackItem)
        VodSite.XIAOYA_777 -> parseXiaoyaDetail(html, fallbackItem)
        else -> VodDetail(
            site = site,
            title = fallbackItem.title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = fallbackItem.posterUrl,
            remark = fallbackItem.remark,
            synopsis = "",
            sourceLines = emptyList(),
        )
    }

    // ==================== GimyAI (gimyai.tw) ====================

    private val gimyAiArticleRegex = Regex(
        """<article\b[^>]*class\s*=\s*["'][^"']*\bposter\b[^"']*["'][^>]*>([\s\S]*?)</article>""",
        RegexOption.IGNORE_CASE,
    )
    private val gimyAiTitleLinkRegex = Regex(
        """<h3\b[^>]*class\s*=\s*["'][^"']*\bposter__title\b[^"']*["'][^>]*>[\s\S]*?<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE,
    )
    private val gimyAiStatusRegex = Regex("""<span\b[^>]*class\s*=\s*["'][^"']*\bposter__status\b[^"']*["'][^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
    private val imgSrcRegex = Regex("""<img\b[^>]*\b(?:data-original|data-src|src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val gimyAiPlayRegex = Regex("""href\s*=\s*["'](/play/([0-9]+)-([0-9]+)-([0-9]+)\.html)["'][^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)

    private fun parseGimyAiCatalog(html: String, pageUrl: String): SitePageResult {
        val base = pageUrl.toHttpUrl()
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()
        for (match in gimyAiArticleRegex.findAll(html)) {
            val block = match.groupValues[1]
            val titleMatch = gimyAiTitleLinkRegex.find(block) ?: continue
            val detailUrl = resolveUrl(base, titleMatch.groupValues[1]) ?: continue
            val title = clean(titleMatch.groupValues[2])
            if (title.isEmpty() || !seen.add(detailUrl)) continue
            val poster = resolveUrl(base, imgSrcRegex.find(block)?.groupValues?.get(1).orEmpty()).orEmpty()
            val remark = clean(gimyAiStatusRegex.find(block)?.groupValues?.get(1).orEmpty())
            val year = year4Regex.find(block)?.groupValues?.get(1).orEmpty()
            items.add(
                VodItem(
                    site = VodSite.GIMY_AI_TW,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = poster,
                    remark = remark,
                    year = year,
                )
            )
        }
        val nextUrl = nextPageRegex.find(html)?.groupValues?.get(1)?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    private fun parseGimyAiDetail(html: String, fallbackItem: VodItem): VodDetail {
        val base = fallbackItem.detailUrl.toHttpUrl()
        val title = clean(Regex("""<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1).orEmpty())
            .ifEmpty { fallbackItem.title }
        val synopsis = clean(
            Regex("""<meta\s+name="description"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
        )
        val grouped = LinkedHashMap<String, MutableList<VodEpisode>>()
        val seen = HashSet<String>()
        for (m in gimyAiPlayRegex.findAll(html)) {
            val playUrl = resolveUrl(base, m.groupValues[1]) ?: continue
            if (!seen.add(playUrl)) continue
            val sid = m.groupValues[3]
            val nid = m.groupValues[4].toLongOrNull() ?: 1L
            val epTitle = clean(m.groupValues[5]).ifEmpty { "第${nid}集" }
            grouped.getOrPut(sid) { mutableListOf() }.add(
                VodEpisode(title = epTitle, playUrl = playUrl, orderNumber = nid, sid = sid)
            )
        }
        val lines = grouped.entries.mapIndexed { idx, (sid, eps) ->
            VodSourceLine(
                name = "GimyAI 線路 ${idx + 1}",
                sid = sid,
                episodes = eps.sortedBy { it.orderNumber },
            )
        }
        return VodDetail(
            site = VodSite.GIMY_AI_TW,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = fallbackItem.posterUrl,
            remark = fallbackItem.remark,
            synopsis = synopsis,
            sourceLines = lines,
        )
    }

    // ==================== 小鴨影音 (777tv.ai) ====================

    private val xyItemRegex = Regex(
        """<li\b[^>]*class\s*=\s*["'][^"']*\bstui-vodlist__item\b[^"']*["'][^>]*>([\s\S]*?)</li>""",
        RegexOption.IGNORE_CASE,
    )
    private val xyThumbRegex = Regex(
        """<a\b[^>]*class\s*=\s*["'][^"']*\bstui-vodlist__thumb\b[^"']*["'][^>]*href\s*=\s*["']([^"']+)["'][^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE,
    )
    private val xyTitleAttrRegex = Regex("""title\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val xyOrigAttrRegex = Regex("""data-original\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val xySrcAttrRegex = Regex("""\bsrc\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val xyNoteRegex = Regex("""<span\b[^>]*class\s*=\s*["'][^"']*\bpic-text\b[^"']*["'][^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
    private val xyHeadingRegex = Regex("""<h([2-5])\b[^>]*>([\s\S]*?)</h\1>""", RegexOption.IGNORE_CASE)
    private val xyPlaylistUlRegex = Regex(
        """<ul\b[^>]*class\s*=\s*["'][^"']*\bstui-content__playlist\b[^"']*["'][^>]*>([\s\S]*?)</ul>""",
        RegexOption.IGNORE_CASE,
    )
    private val xyDetailPosterRegex = Regex(
        """<div\b[^>]*class\s*=\s*["'][^"']*\bstui-content__thumb\b[^"']*["'][^>]*>[\s\S]*?(?:data-original|src)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE,
    )
    private val xyH1Regex = Regex("""<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE)
    private val xyMetaDescRegex = Regex("""<meta\s+name="description"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
    private val xyParenSuffixRegex = Regex("""（[^）]*）|\([^)]*\)""")
    private val xyFallbackTitleRegex = Regex("""<h4[^>]*>[\s\S]*?<a[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val xyPlayRegex = Regex(
        """href\s*=\s*["']((?:https?:)?//[^"']*/vod/play/id/[0-9]+/sid/([0-9]+)/nid/([0-9]+)\.html|/vod/play/id/[0-9]+/sid/([0-9]+)/nid/([0-9]+)\.html)["'][^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE,
    )

    private fun parseXiaoyaCatalog(html: String, pageUrl: String): SitePageResult {
        val base = pageUrl.toHttpUrl()
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()
        for (match in xyItemRegex.findAll(html)) {
            val block = match.groupValues[1]
            val thumb = xyThumbRegex.find(block) ?: continue
            val detailUrl = resolveUrl(base, thumb.groupValues[1]) ?: continue
            val title = clean(
                xyTitleAttrRegex.find(thumb.value)?.groupValues?.get(1)
                    ?: xyFallbackTitleRegex.find(block)?.groupValues?.get(1)
                    ?: ""
            )
            if (title.isEmpty() || !seen.add(detailUrl)) continue
            val rawPoster = xyOrigAttrRegex.find(thumb.value)?.groupValues?.get(1)
                ?: xySrcAttrRegex.find(thumb.value)?.groupValues?.get(1)
                    ?.takeUnless { it.startsWith("data:") || it.contains("load", ignoreCase = true) }
                ?: ""
            val poster = resolveUrl(base, rawPoster).orEmpty()
            val remark = clean(xyNoteRegex.find(thumb.groupValues[2])?.groupValues?.get(1).orEmpty())
            items.add(
                VodItem(
                    site = VodSite.XIAOYA_777,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = poster,
                    remark = remark,
                )
            )
        }
        val nextUrl = nextPageRegex.find(html)?.groupValues?.get(1)?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    private fun parseXiaoyaDetail(html: String, fallbackItem: VodItem): VodDetail {
        val base = fallbackItem.detailUrl.toHttpUrl()
        val title = clean(xyH1Regex.find(html)?.groupValues?.get(1).orEmpty())
            .ifEmpty { fallbackItem.title }
        val poster = fallbackItem.posterUrl.ifBlank {
            xyDetailPosterRegex.find(html)?.groupValues?.get(1)
                ?.takeUnless { it.startsWith("data:") }
                ?.let { resolveUrl(base, it) }
                .orEmpty()
        }
        val synopsis = clean(xyMetaDescRegex.find(html)?.groupValues?.get(1).orEmpty())
        val parsedLines = mutableListOf<VodSourceLine>()
        val seen = HashSet<String>()
        // 依 stui-pannel__head 切分區塊，O(n) 掃描且天然隔離「劇情介紹」與各條播放線路
        for (chunk in html.split("stui-pannel__head").drop(1)) {
            val ulMatch = xyPlaylistUlRegex.find(chunk) ?: continue
            val headingHtml = chunk.substring(0, ulMatch.range.first)
            val rawLineName = clean(xyHeadingRegex.find(headingHtml)?.groupValues?.get(2).orEmpty())
                .replace(xyParenSuffixRegex, "")
                .trim()
            val ulHtml = ulMatch.groupValues[1]
            val eps = mutableListOf<VodEpisode>()
            var lineSid = ""
            for (m in xyPlayRegex.findAll(ulHtml)) {
                val epTitle = clean(m.groupValues[6])
                if (epTitle.isEmpty() || epTitle.contains("立即播放") || epTitle.contains("立即觀看")) continue
                val playUrl = resolveUrl(base, m.groupValues[1]) ?: continue
                if (!seen.add(playUrl)) continue
                val sid = m.groupValues[2].ifEmpty { m.groupValues[4] }
                val nid = (m.groupValues[3].ifEmpty { m.groupValues[5] }).toLongOrNull() ?: (eps.size + 1).toLong()
                if (lineSid.isEmpty() && sid.isNotEmpty()) lineSid = sid
                eps.add(VodEpisode(title = epTitle, playUrl = playUrl, orderNumber = nid, sid = sid))
            }
            if (eps.isNotEmpty()) {
                parsedLines.add(
                    VodSourceLine(
                        name = rawLineName.ifEmpty { "小鴨線路 ${parsedLines.size + 1}" },
                        sid = lineSid.ifEmpty { "${parsedLines.size + 1}" },
                        episodes = eps.sortedBy { it.orderNumber },
                    )
                )
            }
        }
        val lines = if (parsedLines.isNotEmpty()) {
            parsedLines.sortedBy { VodSiteParser.sourceLinePriority(it.name) }
        } else {
            val grouped = LinkedHashMap<String, MutableList<VodEpisode>>()
            for (m in xyPlayRegex.findAll(html)) {
                val epTitle = clean(m.groupValues[6])
                if (epTitle.isEmpty() || epTitle.contains("立即播放") || epTitle.contains("立即觀看")) continue
                val playUrl = resolveUrl(base, m.groupValues[1]) ?: continue
                if (!seen.add(playUrl)) continue
                val sid = m.groupValues[2].ifEmpty { m.groupValues[4] }
                val nid = (m.groupValues[3].ifEmpty { m.groupValues[5] }).toLongOrNull() ?: 1L
                grouped.getOrPut(sid) { mutableListOf() }.add(
                    VodEpisode(title = epTitle, playUrl = playUrl, orderNumber = nid, sid = sid)
                )
            }
            grouped.entries.mapIndexed { idx, (sid, eps) ->
                VodSourceLine(
                    name = "小鴨線路 ${idx + 1}",
                    sid = sid,
                    episodes = eps.sortedBy { it.orderNumber },
                )
            }
        }
        return VodDetail(
            site = VodSite.XIAOYA_777,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = poster,
            remark = fallbackItem.remark,
            synopsis = synopsis,
            sourceLines = lines,
        )
    }

    private fun resolveUrl(base: HttpUrl, raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val normalized = if (trimmed.startsWith("//")) "https:$trimmed" else trimmed
        return base.resolve(normalized)?.toString()
    }

    private fun clean(raw: String): String =
        raw.replace(tagRegex, " ")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace(wsRegex, " ")
            .trim()
}
