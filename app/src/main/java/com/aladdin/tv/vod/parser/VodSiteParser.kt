package com.aladdin.tv.vod.parser

import com.aladdin.tv.vod.model.VodRules
import com.aladdin.tv.vod.model.VodStats
import android.os.Build
import android.text.Html
import com.aladdin.tv.vod.model.VodCategory
import com.aladdin.tv.vod.model.VodDetail
import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodPlaySource
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.model.VodSourceLine
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder

data class SitePageResult(
    val items: List<VodItem>,
    val nextPageUrl: String? = null,
)

object VodSiteParser {

    fun supportedSitesFor(category: VodCategory, year: String? = null): List<VodSite> =
        VodSite.entries.filter { categoryUrls(it, category, year).isNotEmpty() }

    /**
     * 支援單一站點同分類對應多組標籤網址（例如 aigm.tv 台灣綜藝同時收錄「臺灣」與「台灣」標籤，
     * 或日韓電影同時抓取日本與韓國網址），由上層併發抓取、個別快取並依作品網址去重。
     */
    fun categoryUrls(site: VodSite, category: VodCategory, year: String? = null): List<String> {
        val yr = year?.trim()?.takeIf { Regex("""^\d{4}$""").matches(it) }
        if (site.isMacCmsApi) {
            return listOfNotNull(MacCmsApiParser.categoryUrl(site, category))
        }
        if (site == VodSite.GIMY_AI_TW || site == VodSite.XIAOYA_777) {
            return WebExtraSiteParser.categoryUrls(site, category, year)
        }
        if (site == VodSite.AIGM_TV && category == VodCategory.TW_VARIETY) {
            val bases = listOf(
                "https://aigm.tv/show/49-%E8%87%BA%E7%81%A3----------.html",
                "https://aigm.tv/show/49-%E5%8F%B0%E7%81%A3----------.html",
            )
            return if (yr == null) bases else bases.map { it.removeSuffix(".html") + "$yr.html" }
        }
        if (category == VodCategory.JP_KR_MOVIE) {
            val bases = when (site) {
                VodSite.TW_DRAMAQ -> listOf(
                    "https://tw.dramaq.io/vod/show/1-%E6%97%A5%E6%9C%AC----------.html",
                    "https://tw.dramaq.io/vod/show/1-%E9%9F%93%E5%9C%8B----------.html",
                )
                VodSite.DRAMASQ_NET -> listOf(
                    "https://dramasq.net.tw/vodshow/1-%E6%97%A5%E6%9C%AC-time-----desc----.html",
                    "https://dramasq.net.tw/vodshow/1-%E9%9F%93%E5%9C%8B-time-----desc----.html",
                )
                VodSite.GIMY_TV -> listOf(
                    "https://gimytw.cc/movie/?country=jp",
                    "https://gimytw.cc/movie/?country=kr",
                )
                VodSite.AIGM_TV -> listOf(
                    "https://aigm.tv/show/21-%E6%97%A5%E6%9C%AC----------.html",
                    "https://aigm.tv/show/21-%E9%9F%93%E5%9C%8B----------.html",
                )
                else -> emptyList()
            }
            return if (yr == null) bases else bases.map { b ->
                if (site == VodSite.GIMY_TV) "${b}&year=$yr&order_by=-aired&page=1"
                else b.removeSuffix(".html") + "$yr.html"
            }
        }
        if (site == VodSite.AIGM_TV && category == VodCategory.WESTERN_MOVIE) {
            val bases = listOf(
                "https://aigm.tv/show/21-%E7%BE%8E%E5%9C%8B----------.html",
                "https://aigm.tv/show/21-%E6%AD%90%E7%BE%8E----------.html",
            )
            return if (yr == null) bases else bases.map { it.removeSuffix(".html") + "$yr.html" }
        }
        return listOfNotNull(categoryUrl(site, category, year))
    }

    fun categoryUrl(site: VodSite, category: VodCategory, year: String? = null): String? {
        val yr = year?.trim()?.takeIf { Regex("""^\d{4}$""").matches(it) }
        if (site.isMacCmsApi) return MacCmsApiParser.categoryUrl(site, category)
        if (site == VodSite.GIMY_AI_TW || site == VodSite.XIAOYA_777) {
            return WebExtraSiteParser.categoryUrls(site, category, year).firstOrNull()
        }
        return when (site) {
            VodSite.TW_DRAMAQ -> {
                val base = when (category) {
                    VodCategory.TW_DRAMA -> "https://tw.dramaq.io/vod/show/14-----------.html"
                    VodCategory.KR_DRAMA -> "https://tw.dramaq.io/vod/show/15-----------.html"
                    VodCategory.JP_DRAMA -> "https://tw.dramaq.io/vod/show/35-----------.html"
                    VodCategory.ALL_MOVIE ->
                        if (yr == null) "https://tw.dramaq.io/vod/type/1.html"
                        else "https://tw.dramaq.io/vod/show/1-----------.html"
                    // 實測 tw.dramaq.io 台灣電影須使用「臺」字才有資料
                    VodCategory.TW_MOVIE -> "https://tw.dramaq.io/vod/show/1-%E8%87%BA%E7%81%A3----------.html"
                    VodCategory.JP_KR_MOVIE -> "https://tw.dramaq.io/vod/show/1-%E6%97%A5%E6%9C%AC----------.html"
                    VodCategory.WESTERN_MOVIE -> "https://tw.dramaq.io/vod/show/1-%E7%BE%8E%E5%9C%8B----------.html"
                    VodCategory.TW_VARIETY -> "https://tw.dramaq.io/vod/show/3-%E8%87%BA%E7%81%A3----------.html"
                    VodCategory.KR_VARIETY -> "https://tw.dramaq.io/vod/show/3-%E9%9F%93%E5%9C%8B----------.html"
                    VodCategory.JP_VARIETY -> "https://tw.dramaq.io/vod/show/3-%E6%97%A5%E6%9C%AC----------.html"
                    VodCategory.ALL_VARIETY ->
                        if (yr == null) "https://tw.dramaq.io/vod/type/3.html"
                        else "https://tw.dramaq.io/vod/show/3-----------.html"
                    VodCategory.JP_ANIME -> "https://tw.dramaq.io/vod/show/4-%E6%97%A5%E6%9C%AC----------.html"
                    VodCategory.ALL_ANIME ->
                        if (yr == null) "https://tw.dramaq.io/vod/type/4.html"
                        else "https://tw.dramaq.io/vod/show/4-----------.html"
                }
                if (yr == null) base else base.removeSuffix(".html") + "$yr.html"
            }

            VodSite.DRAMASQ_NET -> {
                val base = when (category) {
                    VodCategory.TW_DRAMA ->
                        if (yr == null) "https://dramasq.net.tw/vodtype/14.html"
                        else "https://dramasq.net.tw/vodshow/14--time-----desc----.html"
                    VodCategory.KR_DRAMA ->
                        if (yr == null) "https://dramasq.net.tw/vodtype/15.html"
                        else "https://dramasq.net.tw/vodshow/15--time-----desc----.html"
                    VodCategory.JP_DRAMA ->
                        if (yr == null) "https://dramasq.net.tw/vodtype/20.html"
                        else "https://dramasq.net.tw/vodshow/20--time-----desc----.html"
                    VodCategory.ALL_MOVIE ->
                        if (yr == null) "https://dramasq.net.tw/vodtype/1.html"
                        else "https://dramasq.net.tw/vodshow/1--time-----desc----.html"
                    VodCategory.TW_MOVIE -> "https://dramasq.net.tw/vodshow/1-%E5%8F%B0%E7%81%A3-time-----desc----.html"
                    VodCategory.JP_KR_MOVIE -> "https://dramasq.net.tw/vodshow/1-%E6%97%A5%E6%9C%AC-time-----desc----.html"
                    VodCategory.WESTERN_MOVIE -> "https://dramasq.net.tw/vodshow/1-%E7%BE%8E%E5%9C%8B-time-----desc----.html"
                    // 港台與日韓混合頁沒有可靠的單國標籤，僅在綜合分類收錄。
                    VodCategory.TW_VARIETY, VodCategory.KR_VARIETY,
                    VodCategory.JP_VARIETY -> return null
                    VodCategory.ALL_VARIETY ->
                        if (yr == null) "https://dramasq.net.tw/vodtype/3.html"
                        else "https://dramasq.net.tw/vodshow/3--time-----desc----.html"
                    VodCategory.JP_ANIME -> "https://dramasq.net.tw/vodshow/4-%E6%97%A5%E6%9C%AC-time-----desc----.html"
                    VodCategory.ALL_ANIME ->
                        if (yr == null) "https://dramasq.net.tw/vodtype/4.html"
                        else "https://dramasq.net.tw/vodshow/4--time-----desc----.html"
                }
                if (yr == null) base else base.removeSuffix(".html") + "$yr.html"
            }

            VodSite.DRAMASQ_IO -> when (category) {
                VodCategory.TW_DRAMA -> "https://dramasq.io/type-tv/tw/"
                VodCategory.KR_DRAMA -> "https://dramasq.io/type-tv/kr/"
                VodCategory.JP_DRAMA -> "https://dramasq.io/type-tv/jp/"
                VodCategory.ALL_MOVIE,
                VodCategory.TW_MOVIE,
                VodCategory.JP_KR_MOVIE,
                VodCategory.WESTERN_MOVIE,
                VodCategory.TW_VARIETY,
                VodCategory.KR_VARIETY,
                VodCategory.JP_VARIETY,
                VodCategory.ALL_VARIETY,
                VodCategory.JP_ANIME,
                VodCategory.ALL_ANIME,
                -> null
            }

            VodSite.GIMY_TV -> {
                val base = when (category) {
                    VodCategory.TW_DRAMA -> "https://gimytw.cc/drama/?country=tw"
                    VodCategory.KR_DRAMA -> "https://gimytw.cc/drama/?country=kr"
                    VodCategory.JP_DRAMA -> "https://gimytw.cc/drama/?country=jp"
                    VodCategory.ALL_MOVIE -> "https://gimytw.cc/movie/"
                    VodCategory.TW_MOVIE -> "https://gimytw.cc/movie/?country=tw"
                    VodCategory.JP_KR_MOVIE -> "https://gimytw.cc/movie/?country=jp"
                    VodCategory.WESTERN_MOVIE -> "https://gimytw.cc/movie/?country=us"
                    VodCategory.TW_VARIETY -> "https://gimytw.cc/variety/?country=tw"
                    VodCategory.KR_VARIETY -> "https://gimytw.cc/variety/?country=kr"
                    VodCategory.JP_VARIETY -> "https://gimytw.cc/variety/?country=jp"
                    VodCategory.ALL_VARIETY -> "https://gimytw.cc/variety/"
                    VodCategory.JP_ANIME -> "https://gimytw.cc/anime/?country=jp"
                    VodCategory.ALL_ANIME -> "https://gimytw.cc/anime/"
                }
                if (yr == null) {
                    base
                } else {
                    val sep = if (base.contains('?')) "&" else "?"
                    "${base}${sep}year=$yr&order_by=-aired&page=1"
                }
            }

            VodSite.AIGM_TV -> {
                val base = when (category) {
                    VodCategory.TW_DRAMA ->
                        if (yr == null) "https://aigm.tv/type/34.html"
                        else "https://aigm.tv/show/34-----------.html"
                    VodCategory.KR_DRAMA ->
                        if (yr == null) "https://aigm.tv/type/40.html"
                        else "https://aigm.tv/show/40-----------.html"
                    VodCategory.JP_DRAMA ->
                        if (yr == null) "https://aigm.tv/type/35.html"
                        else "https://aigm.tv/show/35-----------.html"
                    // /type/21.html 為分類匯總頁不含下一頁連結，統一改用 /show/ 支援分頁與年份篩選
                    VodCategory.ALL_MOVIE -> "https://aigm.tv/show/21-----------.html"
                    VodCategory.TW_MOVIE -> "https://aigm.tv/show/21-%E5%8F%B0%E7%81%A3----------.html"
                    VodCategory.JP_KR_MOVIE -> "https://aigm.tv/show/21-%E6%97%A5%E6%9C%AC----------.html"
                    VodCategory.WESTERN_MOVIE -> "https://aigm.tv/show/21-%E7%BE%8E%E5%9C%8B----------.html"
                    VodCategory.TW_VARIETY -> "https://aigm.tv/show/49-%E8%87%BA%E7%81%A3----------.html"
                    VodCategory.KR_VARIETY -> "https://aigm.tv/show/49-%E9%9F%93%E5%9C%8B----------.html"
                    VodCategory.JP_VARIETY -> "https://aigm.tv/show/49-%E6%97%A5%E6%9C%AC----------.html"
                    VodCategory.ALL_VARIETY ->
                        if (yr == null) "https://aigm.tv/type/49.html"
                        else "https://aigm.tv/show/49-----------.html"
                    VodCategory.JP_ANIME -> "https://aigm.tv/show/24-%E6%97%A5%E6%9C%AC----------.html"
                    VodCategory.ALL_ANIME ->
                        if (yr == null) "https://aigm.tv/type/24.html"
                        else "https://aigm.tv/show/24-----------.html"
                }
                if (yr == null) base else base.removeSuffix(".html") + "$yr.html"
            }

            VodSite.DRAMASQ_TR -> {
                if (yr != null) return null
                when (category) {
                    VodCategory.TW_DRAMA -> "https://dramasq.com.tr/vodtype/14.html"
                    VodCategory.KR_DRAMA -> "https://dramasq.com.tr/vodtype/15.html"
                    VodCategory.JP_DRAMA -> "https://dramasq.com.tr/vodtype/20.html"
                    VodCategory.ALL_MOVIE -> "https://dramasq.com.tr/vodtype/1.html"
                    VodCategory.ALL_VARIETY -> "https://dramasq.com.tr/vodtype/3.html"
                    VodCategory.ALL_ANIME -> "https://dramasq.com.tr/vodtype/4.html"
                    VodCategory.TW_MOVIE,
                    VodCategory.JP_KR_MOVIE,
                    VodCategory.WESTERN_MOVIE,
                    VodCategory.TW_VARIETY,
                    VodCategory.KR_VARIETY,
                    VodCategory.JP_VARIETY,
                    VodCategory.JP_ANIME,
                    -> null
                }
            }

            VodSite.DRAMAQ_XYZ -> when (category) {
                VodCategory.TW_DRAMA -> "https://dramaq.xyz/list/tw/"
                VodCategory.KR_DRAMA -> "https://dramaq.xyz/list/kr/"
                VodCategory.JP_DRAMA -> "https://dramaq.xyz/list/jp/"
                VodCategory.ALL_MOVIE,
                VodCategory.TW_MOVIE,
                VodCategory.JP_KR_MOVIE,
                VodCategory.WESTERN_MOVIE,
                VodCategory.TW_VARIETY,
                VodCategory.KR_VARIETY,
                VodCategory.JP_VARIETY,
                VodCategory.ALL_VARIETY,
                VodCategory.JP_ANIME,
                VodCategory.ALL_ANIME,
                -> null
            }

            VodSite.CHINAQ_NET -> {
                val base = when (category) {
                    VodCategory.TW_DRAMA -> "https://chinaq.net/vodtype/14.html"
                    VodCategory.KR_DRAMA -> "https://chinaq.net/vodtype/15.html"
                    VodCategory.JP_DRAMA -> "https://chinaq.net/vodtype/20.html"
                    VodCategory.ALL_VARIETY -> "https://chinaq.net/vodtype/3.html"
                    VodCategory.ALL_MOVIE,
                    VodCategory.TW_MOVIE,
                    VodCategory.JP_KR_MOVIE,
                    VodCategory.WESTERN_MOVIE,
                    VodCategory.TW_VARIETY,
                    VodCategory.KR_VARIETY,
                    VodCategory.JP_VARIETY,
                    VodCategory.JP_ANIME,
                    VodCategory.ALL_ANIME,
                    -> null
                } ?: return null
                if (yr == null) base else "$base?year=$yr"
            }

            else -> null
        }
    }

    fun searchUrl(site: VodSite, keyword: String): String? {
        if (!site.supportsSearch) return null
        if (site.isMacCmsApi) return MacCmsApiParser.searchUrl(site, keyword)
        if (site == VodSite.GIMY_AI_TW || site == VodSite.XIAOYA_777) {
            return WebExtraSiteParser.searchUrl(site, keyword)
        }
        val encoded = URLEncoder.encode(keyword.trim(), "UTF-8").replace("+", "%20")
        return when (site) {
            VodSite.TW_DRAMAQ -> "https://tw.dramaq.io/vod/search/$encoded-------------.html"
            VodSite.DRAMASQ_NET -> "https://dramasq.net.tw/vodsearch/-------------.html?wd=$encoded"
            VodSite.DRAMASQ_IO -> "https://dramasq.io/search?q=$encoded"
            VodSite.GIMY_TV -> "https://gimytw.cc/search?q=$encoded"
            VodSite.AIGM_TV -> null
            VodSite.DRAMASQ_TR -> "https://dramasq.com.tr/vodsearch/-------------.html?wd=$encoded"
            VodSite.DRAMAQ_XYZ -> "https://dramaq.xyz/search?q=$encoded"
            VodSite.CHINAQ_NET -> "https://chinaq.net/vodsearch/-------------.html?wd=$encoded"
            else -> null
        }
    }

    private val heading = Regex("""<(?:title|h1)\b[^>]*>([\s\S]*?)</(?:title|h1)>""", RegexOption.IGNORE_CASE)
    internal fun chinaYearMatches(html: String, year: String): Boolean =
        heading.findAll(html).any { commonYear4Regex.find(it.groupValues[1])?.value == year }

    private val tagPattern = Regex("""<[^>]+>""")
    private val updatedLabel = Regex("""(?:更新時間|更新时间|更新日期|更新)\s*[:：]?\s*((?:19|20)\d{2}[-./年]\d{1,2}[-./月]\d{1,2})""")
    private val releaseLabel = Regex("""(?:首播|上映|發行|发行)\s*[:：]?\s*((?:19|20)\d{2}[-./年]\d{1,2}[-./月]\d{1,2})""")
    private val ratingLabel = Regex("""(?:評分|评分|豆瓣)\s*[:：]?\s*(\d+(?:\.\d+)?)""")
    private val viewsLabel = Regex("""(?:人氣|人气|播放量|點擊|点击)\s*[:：]?\s*([\d,.]+)\s*([萬万]?)""")
    internal fun stats(block: String, score: String = ""): VodStats {
        val text = block.replace(tagPattern, " ")
        val views = viewsLabel.find(text)?.groupValues
        val rating = score.toDoubleOrNull() ?: ratingLabel.find(text)?.groupValues?.get(1)?.toDoubleOrNull()
        return VodStats(
            updatedLabel.find(text)?.value?.let(VodRules::dateKey),
            releaseLabel.find(text)?.value?.let(VodRules::dateKey),
            views?.get(1)?.replace(",", "")?.toDoubleOrNull()?.let {
                (it * if (views[2].isEmpty()) 1 else 10000).toLong()
            },
            rating?.takeIf { it in 0.0..10.0 },
        )
    }

    fun parseCatalog(site: VodSite, html: String, pageUrl: String): SitePageResult {
        if (site.isMacCmsApi) return MacCmsApiParser.parseCatalog(site, html, pageUrl)
        if (site == VodSite.GIMY_AI_TW || site == VodSite.XIAOYA_777) {
            return WebExtraSiteParser.parseCatalog(site, html, pageUrl)
        }
        return when (site) {
            VodSite.TW_DRAMAQ -> parseTwDramaqCatalog(html, pageUrl)
            VodSite.DRAMASQ_NET -> parseMacCmsCatalog(site, html, pageUrl)
            VodSite.DRAMASQ_IO -> parseDramasqIoCatalog(html, pageUrl)
            VodSite.GIMY_TV -> parseGimyTvCatalog(html, pageUrl)
            VodSite.AIGM_TV -> parseAigmCatalog(html, pageUrl)
            VodSite.DRAMASQ_TR -> parseMacCmsCatalog(site, html, pageUrl)
            VodSite.DRAMAQ_XYZ -> parseDramaqXyzCatalog(html, pageUrl)
            VodSite.CHINAQ_NET -> parseMacCmsCatalog(site, html, pageUrl)
            else -> SitePageResult(emptyList())
        }
    }

    fun parseSearch(site: VodSite, html: String, pageUrl: String): SitePageResult {
        if (site.isMacCmsApi) return MacCmsApiParser.parseCatalog(site, html, pageUrl)
        if (site == VodSite.GIMY_AI_TW || site == VodSite.XIAOYA_777) {
            return WebExtraSiteParser.parseCatalog(site, html, pageUrl)
        }
        return when (site) {
            VodSite.TW_DRAMAQ -> parseTwDramaqCatalog(html, pageUrl)
            VodSite.DRAMASQ_NET -> parseMacCmsCatalog(site, html, pageUrl)
            VodSite.DRAMASQ_IO -> parseDramasqIoSearch(html, pageUrl)
            VodSite.GIMY_TV -> parseGimyTvSearch(html, pageUrl)
            VodSite.AIGM_TV -> SitePageResult(emptyList())
            VodSite.DRAMASQ_TR -> parseMacCmsCatalog(site, html, pageUrl)
            VodSite.DRAMAQ_XYZ -> parseDramaqXyzSearch(html, pageUrl)
            VodSite.CHINAQ_NET -> parseMacCmsCatalog(site, html, pageUrl)
            else -> SitePageResult(emptyList())
        }
    }

    fun parseDetail(site: VodSite, html: String, fallbackItem: VodItem): VodDetail {
        if (site.isMacCmsApi) return MacCmsApiParser.parseDetail(site, html, fallbackItem)
        if (site == VodSite.GIMY_AI_TW || site == VodSite.XIAOYA_777) {
            return WebExtraSiteParser.parseDetail(site, html, fallbackItem)
        }
        return when (site) {
            VodSite.TW_DRAMAQ -> parseTwDramaqDetail(html, fallbackItem)
            VodSite.DRAMASQ_NET -> parseMacCmsDetail(site, html, fallbackItem)
            VodSite.DRAMASQ_IO -> parseDramasqIoDetail(html, fallbackItem)
            VodSite.GIMY_TV -> parseGimyTvDetail(html, fallbackItem)
            VodSite.AIGM_TV -> parseAigmDetail(html, fallbackItem)
            VodSite.DRAMASQ_TR -> parseMacCmsDetail(site, html, fallbackItem)
            VodSite.DRAMAQ_XYZ -> parseDramaqXyzDetail(html, fallbackItem)
            VodSite.CHINAQ_NET -> parseMacCmsDetail(site, html, fallbackItem)
            else -> VodDetail(site, fallbackItem.title, fallbackItem.detailUrl, fallbackItem.posterUrl, fallbackItem.remark, "", emptyList())
        }
    }

    /**
     * 解析 dramasq.io 的 /drq/{showId}/{epSlug} JSON。
     */
    fun dramasqIoPlaysApiUrl(playUrl: String): String? {
        val match = Regex("""^https?://(?:www\.)?dramasq\.io/vodplay/([0-9]+)/([^/?#]+)\.html""", RegexOption.IGNORE_CASE)
            .find(playUrl) ?: return null
        val showId = match.groupValues[1]
        val epSlug = match.groupValues[2]
        return "https://dramasq.io/drq/$showId/$epSlug"
    }

    fun parseDramasqIoPlays(jsonText: String, playUrl: String): List<VodPlaySource> {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("video_plays") ?: return emptyList()
        val raw = mutableListOf<Pair<Int, VodPlaySource>>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val rawData = obj.optString("play_data", "").trim()
                .ifEmpty { obj.optString("v_data", "").trim() }
            if (rawData.isEmpty()) continue
            val decodedUrl = runCatching { URLDecoder.decode(rawData, "UTF-8") }.getOrDefault(rawData)
            val siteCode = obj.optString("src_site", "").trim().ifEmpty { "來源 ${i + 1}" }
            val label = "片源${i + 1} · ${friendlySourceCode(siteCode)}"
            val priority = xyzSourcePriority(siteCode)
            raw.add(
                priority to VodPlaySource(
                    id = "dsqio_$i",
                    label = label,
                    playUrl = playUrl,
                    directStreamUrl = decodedUrl,
                )
            )
        }
        return raw.sortedBy { it.first }.map { it.second }
    }

    /**
     * 解析 dramaq.xyz 的 /x_plays/{showId}/{epSlug} JSON。
     */
    fun dramaqXyzPlaysApiUrl(playUrl: String): String? {
        val match = Regex("""^https?://(?:www\.)?dramaq\.xyz/[^/]+/([0-9]+)/([^/?#]+)\.html""", RegexOption.IGNORE_CASE)
            .find(playUrl) ?: return null
        val showId = match.groupValues[1]
        val epSlug = match.groupValues[2]
        return "https://dramaq.xyz/x_plays/$showId/$epSlug"
    }

    fun parseDramaqXyzPlays(jsonText: String, playUrl: String): List<VodPlaySource> {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return emptyList()
        val array = root.optJSONArray("video_plays") ?: return emptyList()
        val raw = mutableListOf<Pair<Int, VodPlaySource>>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val rawData = obj.optString("play_data", "").trim()
            if (rawData.isEmpty()) continue
            val decodedUrl = runCatching { URLDecoder.decode(rawData, "UTF-8") }.getOrDefault(rawData)
            val siteCode = obj.optString("src_site", "").trim().ifEmpty { "來源 ${i + 1}" }
            val label = "片源${i + 1} · ${friendlySourceCode(siteCode)}"
            val priority = xyzSourcePriority(siteCode)
            raw.add(
                priority to VodPlaySource(
                    id = "xyz_$i",
                    label = label,
                    playUrl = playUrl,
                    directStreamUrl = decodedUrl,
                )
            )
        }
        return raw.sortedBy { it.first }.map { it.second }
    }

    private fun xyzSourcePriority(code: String): Int = when (code.lowercase()) {
        "mdzy" -> 1
        "lzzy" -> 2
        "ffzy" -> 3
        "bfzy" -> 4
        "gszy" -> 5
        "wjzy" -> 6
        "hnzy" -> 80
        "sdzy", "sdzy2" -> 85
        else -> 20
    }

    // ==================== 1. tw.dramaq.io ====================

    private val twCardRegex = Regex(
        """<article\b[^>]*class\s*=\s*["'][^"']*\bcard\b[^"']*["'][^>]*>([\s\S]*?)</article>""",
        RegexOption.IGNORE_CASE,
    )
    private val twDetailHrefRegex = Regex("""href\s*=\s*["']((?:https?://tw\.dramaq\.io)?/vod/detail/[^"'#?]+\.html)["']""", RegexOption.IGNORE_CASE)
    private val twHeadlineRegex = Regex("""<h2\b[^>]*class\s*=\s*"title"[^>]*>[\s\S]*?<a\b[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val twImgSrcRegex = Regex("""<img\b[^>]*\b(?:data-original|data-src|src)\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val twEpsLinkRegex = Regex("""<a\b[^>]*class\s*=\s*"eps-link"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val twRegionRegex = Regex("""<span\b[^>]*class\s*=\s*"icon-region"[^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
    private val nextPageCommonRegex = Regex("""<a\b[^>]*href\s*=\s*["']([^"']+)["'][^>]*>\s*(?:下一頁|下一页|Next)\s*</a>""", RegexOption.IGNORE_CASE)

    private fun parseTwDramaqCatalog(html: String, pageUrl: String): SitePageResult {
        val base = parseBaseUrl(pageUrl, VodSite.TW_DRAMAQ)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        for (match in twCardRegex.findAll(html)) {
            val block = match.groupValues[1]
            val rawHref = twDetailHrefRegex.find(block)?.groupValues?.get(1) ?: continue
            val detailUrl = resolveUrl(base, rawHref) ?: continue

            val title = cleanText(
                twHeadlineRegex.find(block)?.groupValues?.get(1)
                    ?: commonAltRegex.find(block)?.groupValues?.get(2)
                    ?: ""
            )
            if (title.isEmpty() || !seen.add(detailUrl)) continue

            val rawPoster = Regex("""itemprop\s*=\s*"thumbnailUrl"[^>]*content\s*=\s*"([^"]+)"""").find(block)?.groupValues?.get(1)
                ?: twImgSrcRegex.find(block)?.groupValues?.get(1)
                ?: ""
            val posterUrl = resolveUrl(base, rawPoster).orEmpty()
            val remark = cleanText(twEpsLinkRegex.find(block)?.groupValues?.get(1).orEmpty())
            val region = cleanText(twRegionRegex.find(block)?.groupValues?.get(1).orEmpty())
            val rawStats = stats(block)
            val metaDate = twUploadDateRegex.find(block)?.groupValues?.get(1)?.let(VodRules::dateKey)
            val itemStats = if (rawStats.updated == null && metaDate != null) rawStats.copy(updated = metaDate) else rawStats

            items.add(
                VodItem(
                    site = VodSite.TW_DRAMAQ,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    stats = itemStats,
                    remark = remark,
                    regionTag = region,
                )
            )
        }

        val nextHref = nextPageCommonRegex.find(html)?.groupValues?.get(1)
        val nextUrl = nextHref?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    private val twSourceBlockRegex = Regex(
        """<div\s+class="sys-source-block">([\s\S]*?)(?=<div\s+class="sys-source-block">|</section>|</div>\s*</div>\s*</section>|<div\s+class="sys-module"|$)""",
        RegexOption.IGNORE_CASE,
    )
    private val twSourceNameRegex = Regex("""<div\s+class="sys-source-name">([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val twPlayBtnRegex = Regex(
        """<a\b[^>]*class="[^"]*\bsys-play-btn\b[^"]*"[^>]*href="([^"]+)"[^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE,
    )

    private fun parseTwDramaqDetail(html: String, fallbackItem: VodItem): VodDetail {
        val base = parseBaseUrl(fallbackItem.detailUrl, VodSite.TW_DRAMAQ)
        val title = cleanText(
            Regex("""<div\s+class="sys-detail-info">[\s\S]*?<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
        ).ifEmpty { fallbackItem.title }

        val poster = Regex("""<div\s+class="sys-detail-pic">[\s\S]*?<img\b[^>]*src="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)
            ?.let { resolveUrl(base, it) }
            ?: fallbackItem.posterUrl

        val remark = cleanText(
            Regex("""<span\s+class="sys-vod-remarks">([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
        ).ifEmpty { fallbackItem.remark }

        val synopsis = extractTwDramaqSynopsis(html)

        val sourceLines = mutableListOf<VodSourceLine>()
        for (blockMatch in twSourceBlockRegex.findAll(html)) {
            val block = blockMatch.groupValues[1]
            val rawName = twSourceNameRegex.find(block)?.groupValues?.get(1).orEmpty()
                .replace(Regex("""<span[^>]*class="sys-source-count"[^>]*>[\s\S]*?</span>""", RegexOption.IGNORE_CASE), "")
            val lineName = cleanText(rawName).ifEmpty { "線路 ${sourceLines.size + 1}" }

            val episodes = mutableListOf<VodEpisode>()
            val seenPaths = HashSet<String>()
            var lineSid = ""

            for (btnMatch in twPlayBtnRegex.findAll(block)) {
                val rawHref = btnMatch.groupValues[1]
                val epTitle = cleanText(btnMatch.groupValues[2])
                if (epTitle.isEmpty()) continue

                val normalizedPlayUrl = normalizeTwDramaqPlayUrl(rawHref, base) ?: continue
                if (!seenPaths.add(normalizedPlayUrl)) continue

                val sidMatch = Regex("""/vod/play/[^/-]+-([0-9]+)-([0-9]+)\.html""").find(normalizedPlayUrl)
                val sid = sidMatch?.groupValues?.get(1).orEmpty()
                val nid = sidMatch?.groupValues?.get(2)?.toLongOrNull()
                if (lineSid.isEmpty() && sid.isNotEmpty()) lineSid = sid

                episodes.add(
                    VodEpisode(
                        title = epTitle,
                        playUrl = normalizedPlayUrl,
                        orderNumber = extractOrderNumber(epTitle, nid ?: (episodes.size + 1).toLong()),
                        sid = sid,
                    )
                )
            }

            if (episodes.isNotEmpty()) {
                sourceLines.add(
                    VodSourceLine(
                        name = lineName,
                        sid = lineSid.ifEmpty { "${sourceLines.size + 1}" },
                        episodes = episodes,
                    )
                )
            }
        }

        val orderedLines = sourceLines.sortedBy { sourceLinePriority(it.name) }

        return VodDetail(
            site = VodSite.TW_DRAMAQ,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = poster,
            remark = remark,
            synopsis = synopsis,
            sourceLines = orderedLines,
        )
    }

    private fun extractTwDramaqSynopsis(html: String): String {
        val ldDesc = Regex(""""description"\s*:\s*"((?:\\.|[^"\\])*)"""").find(html)?.groupValues?.get(1)
        if (!ldDesc.isNullOrBlank()) {
            val unescaped = runCatching { JSONObject("""{"d":"$ldDesc"}""").getString("d") }.getOrDefault(ldDesc)
            val cleaned = unescaped.substringAfter("劇情簡介：", unescaped).trim()
            if (cleaned.isNotEmpty()) return cleaned
        }
        val metaDesc = Regex("""<meta\s+name="description"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        return cleanText(metaDesc)
    }

    private fun normalizeTwDramaqPlayUrl(rawHref: String, base: HttpUrl): String? {
        val resolved = resolveUrl(base, rawHref) ?: return null
        val pathMatch = Regex("""(/vod/play/[^"'#?]+\.html)""", RegexOption.IGNORE_CASE).find(resolved)
        return if (pathMatch != null) {
            "https://tw.dramaq.io${pathMatch.groupValues[1]}"
        } else {
            resolved
        }
    }

    // ==================== 2. MacCMS 系（dramasq.net.tw / dramasq.com.tr / chinaq.net） ====================

    private val macCardRegex = Regex(
        """<(?:article|div)\b[^>]*class\s*=\s*["'][^"']*\bdrama\b[^"']*["'][^>]*>\s*<a\b[^>]*href\s*=\s*["'](/voddetail/[0-9]+\.html)["'][^>]*>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE,
    )
    private val trBgImgRegex = Regex("""background-image\s*:\s*url\(\s*['"]?([^'")]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
    private val trRegionRegex = Regex("""<span\s+class="icon-region">([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
    private val trRemarkRegex = Regex("""(?:<div\s+class="carousel-caption">\s*<p>([\s\S]*?)</p>|<span\s+class="category-remark">([\s\S]*?)</span>)""", RegexOption.IGNORE_CASE)
    private val trTitleRegex = Regex("""<div\s+class="title\s+sizing">([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)

    private fun parseMacCmsCatalog(site: VodSite, html: String, pageUrl: String): SitePageResult {
        val requestedYear = if (site == VodSite.CHINAQ_NET) pageUrl.toHttpUrlOrNull()?.queryParameter("year") else null
        if (requestedYear != null && !chinaYearMatches(html, requestedYear)) return SitePageResult(emptyList())
        val base = parseBaseUrl(pageUrl, site)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        for (match in macCardRegex.findAll(html)) {
            val detailUrl = resolveUrl(base, match.groupValues[1]) ?: continue

            val inner = match.groupValues[2]
            val title = cleanText(
                trTitleRegex.find(inner)?.groupValues?.get(1)
                    ?: commonAltRegex.find(inner)?.groupValues?.get(2)
                    ?: ""
            )
            if (title.isEmpty() || !seen.add(detailUrl)) continue

            val rawPoster = trBgImgRegex.find(inner)?.groupValues?.get(1)
                ?: twImgSrcRegex.find(inner)?.groupValues?.get(1)
                ?: ""
            val posterUrl = resolveUrl(base, rawPoster).orEmpty()
            val remarkMatch = trRemarkRegex.find(inner)
            val remark = cleanText(
                remarkMatch?.groupValues?.get(1)?.ifEmpty { remarkMatch.groupValues[2] }.orEmpty()
            )
            val region = cleanText(trRegionRegex.find(inner)?.groupValues?.get(1).orEmpty())

            items.add(
                VodItem(
                    site = site,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    stats = stats(inner),
                    remark = remark,
                    regionTag = region,
                )
            )
        }

        val nextHref = nextPageCommonRegex.find(html)?.groupValues?.get(1)
        val nextUrl = nextHref?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        val nextWithFilter = if (requestedYear == null) nextUrl else nextUrl?.toHttpUrlOrNull()
            ?.newBuilder()?.setQueryParameter("year", requestedYear)?.build()?.toString()
        return SitePageResult(items = items, nextPageUrl = nextWithFilter?.takeIf { it != pageUrl })
    }

    private val trSourceSectionRegex = Regex(
        """<b>\s*(片源[^<]*)</(?:div|b|font)>[\s\S]*?<ul>([\s\S]*?)</ul>""",
        RegexOption.IGNORE_CASE,
    )
    private val trAnchorRegex = Regex("""<a\b([^>]*)>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)

    private fun parseMacCmsDetail(site: VodSite, html: String, fallbackItem: VodItem): VodDetail {
        val base = parseBaseUrl(fallbackItem.detailUrl, site)
        val episodeSection = Regex("""<div\s+class="episode\b[\s\S]*""", RegexOption.IGNORE_CASE)
            .find(html)?.value ?: html
        val rawH1 = Regex("""<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE)
            .find(episodeSection)?.groupValues?.get(1).orEmpty()
        val parsedTitle = cleanText(rawH1.replace(Regex("""<font[^>]*>[\s\S]*?</font>""", RegexOption.IGNORE_CASE), ""))
        val cleanTitle = parsedTitle
            .takeIf {
                it.isNotEmpty() &&
                    !it.contains("DramasQ", ignoreCase = true) &&
                    !it.contains("ChinaQ", ignoreCase = true)
            }
            ?: fallbackItem.title
        val synopsis = cleanText(Regex("""<pre[^>]*>([\s\S]*?)</pre>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1).orEmpty())

        val sourceLines = mutableListOf<VodSourceLine>()
        for (section in trSourceSectionRegex.findAll(html)) {
            val sourceLabel = cleanText(section.groupValues[1])
            val ulBody = section.groupValues[2]
            val episodes = mutableListOf<VodEpisode>()
            val seenKeys = HashSet<String>()
            var lineSid = ""

            for (anchor in trAnchorRegex.findAll(ulBody)) {
                val attrs = anchor.groupValues[1]
                val epTitle = cleanText(anchor.groupValues[2])
                if (epTitle.isEmpty()) continue

                val rawHref = commonHrefRegex.find(attrs)?.groupValues?.get(1) ?: continue
                if (!rawHref.contains("/video/") && !rawHref.contains("/vodplay/")) continue

                val onclickSid = commonChangeSidRegex.find(attrs)?.groupValues?.get(1).orEmpty()
                val hashSid = commonHashSidRegex.find(rawHref)?.groupValues?.get(1).orEmpty()
                val sid = onclickSid.ifEmpty { hashSid }.ifEmpty { "1" }
                if (lineSid.isEmpty()) lineSid = sid

                val cleanPath = rawHref.substringBefore('#')
                val resolved = resolveUrl(base, cleanPath) ?: continue
                val finalUrl = "$resolved#sid=$sid"
                if (!seenKeys.add(finalUrl)) continue

                val urlEpNum = commonUrlEpNumRegex.find(cleanPath)?.groupValues?.get(1)?.toLongOrNull()
                episodes.add(
                    VodEpisode(
                        title = epTitle,
                        playUrl = finalUrl,
                        orderNumber = extractOrderNumber(epTitle, urlEpNum ?: (episodes.size + 1).toLong()),
                        sid = sid,
                    )
                )
            }

            if (episodes.isNotEmpty()) {
                sourceLines.add(
                    VodSourceLine(
                        name = sourceLabel.ifEmpty { "片源 $lineSid" },
                        sid = lineSid.ifEmpty { "${sourceLines.size + 1}" },
                        episodes = episodes,
                    )
                )
            }
        }

        if (sourceLines.isEmpty()) {
            val fallbackEps = mutableListOf<VodEpisode>()
            val seen = HashSet<String>()
            for (anchor in trAnchorRegex.findAll(html)) {
                val attrs = anchor.groupValues[1]
                val rawHref = commonHrefRegex.find(attrs)?.groupValues?.get(1) ?: continue
                if (!rawHref.contains("/video/") && !rawHref.contains("/vodplay/")) continue
                val epTitle = cleanText(anchor.groupValues[2])
                if (epTitle.isEmpty()) continue
                val sid = commonChangeSidRegex.find(attrs)?.groupValues?.get(1)
                    ?: commonHashSidRegex.find(rawHref)?.groupValues?.get(1)
                    ?: "1"
                val cleanPath = rawHref.substringBefore('#')
                val resolved = resolveUrl(base, cleanPath) ?: continue
                val finalUrl = "$resolved#sid=$sid"
                if (!seen.add(finalUrl)) continue
                fallbackEps.add(
                    VodEpisode(
                        title = epTitle,
                        playUrl = finalUrl,
                        orderNumber = extractOrderNumber(epTitle, (fallbackEps.size + 1).toLong()),
                        sid = sid,
                    )
                )
            }
            if (fallbackEps.isNotEmpty()) {
                sourceLines.add(VodSourceLine(name = "預設片源", sid = "1", episodes = fallbackEps))
            }
        }

        val orderedLines = sourceLines.sortedBy { sourceLinePriority(it.name) }

        return VodDetail(
            site = site,
            title = cleanTitle,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = fallbackItem.posterUrl,
            remark = fallbackItem.remark,
            synopsis = synopsis,
            sourceLines = orderedLines,
        )
    }

    // ==================== 3. gimytw.cc (Gimy TV) ====================

    private val gimyCardRegex = Regex(
        """<a\b([^>]*\bclass\s*=\s*["'][^"']*\bvideo-pic\b[^"']*["'][^>]*)>([\s\S]*?)</a>""",
        RegexOption.IGNORE_CASE,
    )
    private val gimyHref = Regex("""\shref\s*=\s*["'](/voddetail2/[^"'<>]+\.html)["']""", RegexOption.IGNORE_CASE)
    private val gimyTitle = Regex("""\stitle\s*=\s*(?:"([^"]*)"|'([^']*)')""", RegexOption.IGNORE_CASE)
    private val gimyPoster = Regex("""\sdata-original\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)

    private fun parseGimyTvCatalog(html: String, pageUrl: String): SitePageResult {
        val base = parseBaseUrl(pageUrl, VodSite.GIMY_TV)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        fun addMatch(rawHref: String, rawTitle: String, rawPoster: String, inner: String) {
            val detailUrl = resolveUrl(base, rawHref) ?: return
            val title = cleanText(rawTitle).substringBefore('/').trim()
            if (title.isEmpty() || !seen.add(detailUrl)) return
            val posterUrl = resolveUrl(base, rawPoster).orEmpty()
            val remark = cleanText(gimyNoteRegex.find(inner)?.groupValues?.get(1).orEmpty())
            val yearFromUrl = gimyYearFromUrlRegex.find(rawHref)?.groupValues?.get(1).orEmpty()
            items.add(
                VodItem(
                    site = VodSite.GIMY_TV,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    stats = stats(inner),
                    remark = remark,
                    year = yearFromUrl,
                )
            )
        }

        for (m in gimyCardRegex.findAll(html)) {
            val attrs = m.groupValues[1]
            val href = gimyHref.find(attrs)?.groupValues?.get(1) ?: continue
            val title = gimyTitle.find(attrs)?.groupValues ?: continue
            addMatch(href, title[1].ifBlank { title[2] }, gimyPoster.find(attrs)?.groupValues?.get(1).orEmpty(), m.groupValues[2])
        }

        val nextHref = nextPageCommonRegex.find(html)?.groupValues?.get(1)
        val nextUrl = nextHref?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    private fun parseGimyTvSearch(html: String, pageUrl: String): SitePageResult =
        parseGimyTvCatalog(html, pageUrl)

    private fun parseGimyTvDetail(html: String, fallbackItem: VodItem): VodDetail {
        val base = parseBaseUrl(fallbackItem.detailUrl, VodSite.GIMY_TV)
        val title = cleanText(
            Regex("""<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1).orEmpty()
        ).replace("線上看", "").trim().ifEmpty { fallbackItem.title }

        val poster = Regex("""<a\b[^>]*class="[^"]*\bvideo-pic\b[^"]*"[^>]*data-original="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)
            ?.let { resolveUrl(base, it) }
            ?: fallbackItem.posterUrl

        val rawSynopsis = cleanText(
            Regex("""<div\b[^>]*class="[^"]*\bdetails-content-all\b[^"]*"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1)
                ?: Regex("""<meta\s+name="description"\s+content="([^"]+)"""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)
                ?: ""
        )
        val synopsis = rawSynopsis.replace(Regex("""^[^|｜:：\-–—]{1,40}(?:免費)?線上看\s*[|｜:：\-–—]\s*"""), "").trim()

        val tabNames = Regex("""<div\s+class="details-play-title">[\s\S]*?</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.value?.let { sec ->
                Regex("""<a\b[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
                    .findAll(sec).map { cleanText(it.groupValues[1]) }.filter { it.isNotEmpty() }.toList()
            }.orEmpty()

        val ulBlocks = Regex("""<ul\b[^>]*id="con_playlist_([0-9]+)"[^>]*>([\s\S]*?)</ul>""", RegexOption.IGNORE_CASE)
            .findAll(html).toList()
        val playBase = if (html.contains("gimytv.io", ignoreCase = true)) {
            "https://gimytv.io/".toHttpUrl()
        } else {
            base
        }

        val sourceLines = mutableListOf<VodSourceLine>()
        ulBlocks.forEachIndexed { idx, ulMatch ->
            val sid = ulMatch.groupValues[1]
            val lineName = tabNames.getOrNull(idx) ?: "Gimy 線路 ${idx + 1}"
            val eps = mutableListOf<VodEpisode>()
            val seen = HashSet<String>()
            val linkRegex = Regex("""<a\b[^>]*href="(/eps/[^"]+\.html)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
            for (m in linkRegex.findAll(ulMatch.groupValues[2])) {
                val playUrl = resolveUrl(playBase, m.groupValues[1]) ?: continue
                if (!seen.add(playUrl)) continue
                val epTitle = cleanText(m.groupValues[2])
                if (epTitle.isEmpty()) continue
                val epNum = Regex("""-([0-9]+)\.html""").find(playUrl)?.groupValues?.get(1)?.toLongOrNull()
                eps.add(
                    VodEpisode(
                        title = epTitle,
                        playUrl = playUrl,
                        orderNumber = extractOrderNumber(epTitle, epNum ?: (eps.size + 1).toLong()),
                        sid = sid,
                    )
                )
            }
            if (eps.isNotEmpty()) {
                // gimytw 預設倒序，統一整理成正序方便使用者與倒序按鈕切換
                val ascending = eps.sortedBy { it.orderNumber }
                sourceLines.add(VodSourceLine(name = lineName, sid = sid, episodes = ascending))
            }
        }

        return VodDetail(
            site = VodSite.GIMY_TV,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = poster,
            remark = fallbackItem.remark,
            synopsis = synopsis,
            sourceLines = sourceLines,
        )
    }

    // ==================== 4. aigm.tv (Gimy 愛劇迷) ====================

    private val aigmCardRegex = Regex(
        """<a\b(?=[^>]*\sclass\s*=\s*["']vc__pic["'])[^>]*\shref\s*=\s*["'](/play/[^"']+)["'][^>]*>([\s\S]*?)</a>\s*<div\s+class\s*=\s*["']vc__info["']>\s*<a\s+class\s*=\s*["']vc__title["'][^>]*>([\s\S]*?)</a>([\s\S]*?)</div>""",
        RegexOption.IGNORE_CASE,
    )

    private fun parseAigmCatalog(html: String, pageUrl: String): SitePageResult {
        val base = parseBaseUrl(pageUrl, VodSite.AIGM_TV)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        for (match in aigmCardRegex.findAll(html)) {
            val detailUrl = resolveUrl(base, match.groupValues[1]) ?: continue
            val picBlock = match.groupValues[2]
            val title = cleanText(match.groupValues[3])
            if (title.isEmpty() || !seen.add(detailUrl)) continue

            val rawPoster = twImgSrcRegex.find(picBlock)?.groupValues?.get(1).orEmpty()
            val posterUrl = resolveUrl(base, rawPoster).orEmpty()
            val remark = cleanText(aigmScoreRegex.find(picBlock)?.groupValues?.get(1).orEmpty())
            var region = cleanText(aigmSubRegex.find(match.groupValues[4])?.groupValues?.get(1).orEmpty())
            var itemYear = ""
            var itemStats = stats(match.value, remark)
            // 解析緊隨卡片後的 vc__pop 浮層，取得真實上映年份、地區與更新日期
            val tailStart = match.range.last + 1
            if (tailStart < html.length) {
                val tailRaw = html.substring(tailStart, minOf(html.length, tailStart + 1200))
                val popBlock = tailRaw.substringBefore("class=\"vc__box\"").substringBefore("class=\"vc__pic\"")
                if (popBlock.contains("vc__d-tags") || popBlock.contains("vc__d-row")) {
                    val tags = aigmPopTagRegex.findAll(
                        aigmPopTagsBlockRegex.find(popBlock)?.groupValues?.get(1).orEmpty()
                    ).map { cleanText(it.groupValues[1]) }.filter { it.isNotEmpty() }.toList()
                    for (tag in tags) {
                        if (itemYear.isEmpty() && exactYear4Regex.matches(tag)) {
                            itemYear = tag
                        } else if (VodRules.country(tag) != null && VodRules.country(region) == null) {
                            region = tag
                        }
                    }
                    if (itemStats.updated == null) {
                        val popUpdated = aigmPopUpdatedRegex.find(popBlock)?.groupValues?.get(1)?.let(VodRules::dateKey)
                        if (popUpdated != null) itemStats = itemStats.copy(updated = popUpdated)
                    }
                }
            }

            items.add(
                VodItem(
                    site = VodSite.AIGM_TV,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    stats = itemStats,
                    remark = remark,
                    regionTag = region,
                    year = itemYear,
                )
            )
        }

        // 若版面為手機或簡化樣板，退回以 vc__pic 區塊逐筆抓取
        if (items.isEmpty()) {
            val picOnlyRegex = Regex("""<a\b[^>]*class="[^"]*\bvc__pic\b[^"]*"[^>]*href="(/play/[^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
            for (m in picOnlyRegex.findAll(html)) {
                val detailUrl = resolveUrl(base, m.groupValues[1]) ?: continue
                if (!seen.add(detailUrl)) continue
                val picBlock = m.groupValues[2]
                val title = cleanText(commonAltRegex.find(picBlock)?.groupValues?.get(2).orEmpty())
                if (title.isEmpty()) continue
                val rawPoster = twImgSrcRegex.find(picBlock)?.groupValues?.get(1).orEmpty()
                val remark = cleanText(aigmScoreRegex.find(picBlock)?.groupValues?.get(1).orEmpty())
                items.add(
                    VodItem(
                        site = VodSite.AIGM_TV,
                        title = title,
                        detailUrl = detailUrl,
                        posterUrl = resolveUrl(base, rawPoster).orEmpty(),
                        remark = remark,
                        stats = stats(picBlock, remark),
                    )
                )
            }
        }

        val nextHref = nextPageCommonRegex.find(html)?.groupValues?.get(1)
        val nextUrl = nextHref?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    private fun parseAigmDetail(html: String, fallbackItem: VodItem): VodDetail {
        val base = parseBaseUrl(fallbackItem.detailUrl, VodSite.AIGM_TV)
        val title = cleanText(
            Regex("""<div\s+class="vi__title[^"]*">[\s\S]*?<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
        ).ifEmpty { fallbackItem.title }

        val poster = Regex("""<div\s+class="vi__pic">[\s\S]*?<img\b[^>]*src="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)
            ?.let { resolveUrl(base, it) }
            ?: fallbackItem.posterUrl

        val synopsis = cleanText(
            Regex("""<div\s+class="vi__story[^"]*">([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
        )

        val routeBlocks = Regex("""<div\s+class="episodes-route[^"]*">([\s\S]*?)</div>\s*</div>""", RegexOption.IGNORE_CASE)
            .findAll(html).toList()

        val sourceLines = mutableListOf<VodSourceLine>()
        val epRegex = Regex("""<a\b[^>]*class="[^"]*\bep\b[^"]*"[^>]*href="(/play/[^"]+)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)

        if (routeBlocks.isNotEmpty()) {
            routeBlocks.forEachIndexed { idx, block ->
                val eps = mutableListOf<VodEpisode>()
                val seen = HashSet<String>()
                for (m in epRegex.findAll(block.groupValues[1])) {
                    val playUrl = resolveUrl(base, m.groupValues[1]) ?: continue
                    if (!seen.add(playUrl)) continue
                    val epTitle = cleanText(m.groupValues[2])
                    if (epTitle.isEmpty()) continue
                    eps.add(
                        VodEpisode(
                            title = epTitle,
                            playUrl = playUrl,
                            orderNumber = extractOrderNumber(epTitle, (eps.size + 1).toLong()),
                            sid = "${idx + 1}",
                        )
                    )
                }
                if (eps.isNotEmpty()) {
                    sourceLines.add(VodSourceLine(name = "愛劇迷線路 ${idx + 1}", sid = "${idx + 1}", episodes = eps))
                }
            }
        } else {
            val eps = mutableListOf<VodEpisode>()
            val seen = HashSet<String>()
            for (m in epRegex.findAll(html)) {
                val playUrl = resolveUrl(base, m.groupValues[1]) ?: continue
                if (!seen.add(playUrl)) continue
                val epTitle = cleanText(m.groupValues[2])
                if (epTitle.isEmpty()) continue
                eps.add(
                    VodEpisode(
                        title = epTitle,
                        playUrl = playUrl,
                        orderNumber = extractOrderNumber(epTitle, (eps.size + 1).toLong()),
                        sid = "1",
                    )
                )
            }
            if (eps.isNotEmpty()) {
                sourceLines.add(VodSourceLine(name = "愛劇迷主線", sid = "1", episodes = eps))
            }
        }

        return VodDetail(
            site = VodSite.AIGM_TV,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = poster,
            remark = fallbackItem.remark,
            synopsis = synopsis,
            sourceLines = sourceLines,
        )
    }

    // ==================== 5. dramaq.xyz ====================

    private fun parseDramaqXyzCatalog(html: String, pageUrl: String): SitePageResult {
        val base = parseBaseUrl(pageUrl, VodSite.DRAMAQ_XYZ)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        val chunks = html.split(cardStart)
        for (i in 1 until chunks.size) {
            val chunk = chunks[i].take(1600)
            val hrefMatch = xyzCardHrefRegex.find(chunk) ?: continue
            val detailUrl = resolveUrl(base, hrefMatch.groupValues[1]) ?: continue

            val title = cleanText(
                xyzCardTitleRegex.find(chunk)?.groupValues?.get(1)
                    ?: commonAltRegex.find(chunk)?.groupValues?.get(2)
                    ?: ""
            )
            if (title.isEmpty() || !seen.add(detailUrl)) continue

            val rawImg = twImgSrcRegex.find(chunk)?.groupValues?.get(1).orEmpty()
            val posterUrl = resolveUrl(base, rawImg).orEmpty()

            val firstEp = xyzFirstEpRegex.find(chunk)?.groupValues?.get(1).orEmpty()
            val yearTag = cleanText(iconOtherRegex.find(chunk)?.groupValues?.get(1).orEmpty())
            val remark = cleanText(firstEp).ifEmpty { yearTag }
            val region = regionLabelFromXyzPath(hrefMatch.groupValues[1])
            val cleanYear = commonYear4Regex.find(yearTag)?.value.orEmpty()

            items.add(
                VodItem(
                    site = VodSite.DRAMAQ_XYZ,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    stats = stats(chunk),
                    remark = remark,
                    regionTag = region,
                    year = cleanYear,
                )
            )
        }

        val nextHref = nextPageCommonRegex.find(html)?.groupValues?.get(1)
        val nextUrl = nextHref?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    private fun parseDramaqXyzSearch(html: String, pageUrl: String): SitePageResult {
        val base = parseBaseUrl(pageUrl, VodSite.DRAMAQ_XYZ)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        val linkRegex = Regex(
            """<a\b[^>]*class="[^"]*\bdrama\b[^"]*"[^>]*href="(/(?:tw|kr|jp|cn|us|th|other)/([0-9]+)/)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE,
        )
        for (match in linkRegex.findAll(html)) {
            val path = match.groupValues[1]
            val showId = match.groupValues[2]
            val detailUrl = resolveUrl(base, path) ?: continue
            if (!seen.add(detailUrl)) continue

            val rawText = cleanText(match.groupValues[3])
            if (rawText.isEmpty()) continue
            val posterUrl = "https://dramaq.xyz/uploads/s/$showId.jpg"
            items.add(
                VodItem(
                    site = VodSite.DRAMAQ_XYZ,
                    title = rawText,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    remark = "",
                    regionTag = regionLabelFromXyzPath(path),
                )
            )
        }
        return SitePageResult(items = items, nextPageUrl = null)
    }

    private fun parseDramaqXyzDetail(html: String, fallbackItem: VodItem): VodDetail {
        val base = parseBaseUrl(fallbackItem.detailUrl, VodSite.DRAMAQ_XYZ)
        val title = cleanText(
            Regex("""<h1\b[^>]*class="title[^"]*"[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
        ).ifEmpty { fallbackItem.title }

        val pinfoBlock = Regex("""<div\s+class="pinfo[^"]*"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()

        val poster = Regex("""<img\b[^>]*src="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(pinfoBlock)?.groupValues?.get(1)
            ?.let { resolveUrl(base, it) }
            ?: fallbackItem.posterUrl

        val introBlock = Regex("""<div\s+class="intro[^"]*"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        val synopsis = listOf(cleanText(pinfoBlock), cleanText(introBlock))
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")

        val epsSection = Regex("""<div\s+class="eps[^"]*"\s+id="all-eps"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)
            ?: html

        val showPath = base.encodedPath.trimEnd('/')
        val episodes = mutableListOf<VodEpisode>()
        val seen = HashSet<String>()

        val epLinkRegex = Regex("""<a\b[^>]*href="([^"]+\.html)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        for (match in epLinkRegex.findAll(epsSection)) {
            val resolved = resolveUrl(base, match.groupValues[1]) ?: continue
            val path = runCatching { resolved.toHttpUrl().encodedPath }.getOrDefault("")
            if (!path.startsWith("$showPath/")) continue
            if (!seen.add(resolved)) continue

            val epTitle = cleanText(match.groupValues[2])
            if (epTitle.isEmpty()) continue
            val numFromUrl = Regex("""ep([0-9]+)\.html""", RegexOption.IGNORE_CASE)
                .find(path)?.groupValues?.get(1)?.toLongOrNull()
            episodes.add(
                VodEpisode(
                    title = epTitle,
                    playUrl = resolved,
                    orderNumber = extractOrderNumber(epTitle, numFromUrl ?: (episodes.size + 1).toLong()),
                )
            )
        }

        val lines = if (episodes.isNotEmpty()) {
            listOf(VodSourceLine(name = "多片源播放（進播放頁切換）", sid = "0", episodes = episodes))
        } else {
            emptyList()
        }

        return VodDetail(
            site = VodSite.DRAMAQ_XYZ,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = poster,
            remark = fallbackItem.remark,
            synopsis = synopsis,
            sourceLines = lines,
        )
    }

    // ==================== 6. dramasq.io ====================

    private fun parseDramasqIoCatalog(html: String, pageUrl: String): SitePageResult {
        val base = parseBaseUrl(pageUrl, VodSite.DRAMASQ_IO)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        val chunks = html.split(cardStart)
        for (i in 1 until chunks.size) {
            val chunk = chunks[i].take(1400)
            val hrefMatch = dsqIoCardHrefRegex.find(chunk) ?: continue
            val detailPath = hrefMatch.groupValues[1]
            val showId = hrefMatch.groupValues[2]
            val detailUrl = resolveUrl(base, detailPath) ?: continue

            val rawTitle = dsqIoTitleRegex.find(chunk)?.groupValues?.get(1)
                ?: dsqIoTxtTitleRegex.find(chunk)?.groupValues?.get(1)
                ?: commonAltRegex.find(chunk)?.groupValues?.get(2)
                ?: ""
            var title = cleanText(rawTitle)
            if (title.isEmpty() || !seen.add(detailUrl)) continue

            var yearFromTitle = ""
            val yearSuffix = dsqIoYearSuffixRegex.find(title)
            if (yearSuffix != null) {
                yearFromTitle = yearSuffix.groupValues[1]
                title = title.removeSuffix(yearSuffix.value).trim()
            }

            val rawImg = twImgSrcRegex.find(chunk)?.groupValues?.get(1).orEmpty()
            val posterUrl = resolveUrl(base, rawImg).orEmpty()
                .ifEmpty { "https://dramasq.io/ssimg/$showId.jpg" }

            val yearTag = cleanText(iconOtherRegex.find(chunk)?.groupValues?.get(1).orEmpty())
                .ifEmpty { yearFromTitle }
            val genreTag = cleanText(dsqIoContentSpanRegex.find(chunk)?.groupValues?.get(1).orEmpty())
            val remark = yearTag.ifEmpty { genreTag }
            val cleanYear = commonYear4Regex.find(yearTag)?.value.orEmpty()

            items.add(
                VodItem(
                    site = VodSite.DRAMASQ_IO,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    stats = stats(chunk),
                    remark = remark,
                    regionTag = genreTag,
                    year = cleanYear,
                )
            )
        }

        val nextHref = nextPageCommonRegex.find(html)?.groupValues?.get(1)
        val nextUrl = nextHref?.let { resolveUrl(base, it) }?.takeIf { it != pageUrl }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    private fun parseDramasqIoSearch(html: String, pageUrl: String): SitePageResult {
        val base = parseBaseUrl(pageUrl, VodSite.DRAMASQ_IO)
        val items = mutableListOf<VodItem>()
        val seen = HashSet<String>()

        val linkRegex = Regex(
            """<a\b[^>]*class="[^"]*\bdrama\b[^"]*"[^>]*href="(/detail/([0-9]+)\.html)"[^>]*>([\s\S]*?)</a>""",
            RegexOption.IGNORE_CASE,
        )
        for (match in linkRegex.findAll(html)) {
            val detailUrl = resolveUrl(base, match.groupValues[1]) ?: continue
            val showId = match.groupValues[2]
            if (!seen.add(detailUrl)) continue

            val fullText = cleanText(match.groupValues[3])
            if (fullText.isEmpty()) continue
            val epSplit = Regex("""\s+(第[0-9]+集|EP[0-9]+|全[0-9]+集|更新至.*)$""", RegexOption.IGNORE_CASE).find(fullText)
            val title = if (epSplit != null) fullText.substring(0, epSplit.range.first).trim() else fullText
            val remark = epSplit?.groupValues?.get(1)?.trim().orEmpty()

            items.add(
                VodItem(
                    site = VodSite.DRAMASQ_IO,
                    title = title.ifEmpty { fullText },
                    detailUrl = detailUrl,
                    posterUrl = "https://dramasq.io/ssimg/$showId.jpg",
                    remark = remark,
                )
            )
        }
        return SitePageResult(items = items, nextPageUrl = null)
    }

    private fun parseDramasqIoDetail(html: String, fallbackItem: VodItem): VodDetail {
        val base = parseBaseUrl(fallbackItem.detailUrl, VodSite.DRAMASQ_IO)
        val title = cleanText(
            Regex("""<h1[^>]*>([\s\S]*?)</h1>""", RegexOption.IGNORE_CASE)
                .find(html)?.groupValues?.get(1).orEmpty()
        ).ifEmpty { fallbackItem.title }

        val pinfoBlock = Regex("""<div\s+class="pinfo[^"]*"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        val poster = Regex("""<img\b[^>]*src="([^"]+)"""", RegexOption.IGNORE_CASE)
            .find(pinfoBlock)?.groupValues?.get(1)
            ?.let { resolveUrl(base, it) }
            ?: fallbackItem.posterUrl

        val introBlock = Regex("""<div\s+class="intro[^"]*"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1).orEmpty()
        val cleanPinfo = cleanText(pinfoBlock).substringAfter("：", cleanText(pinfoBlock)).trim()
        val synopsis = listOf(cleanPinfo, cleanText(introBlock))
            .filter { it.isNotEmpty() }
            .joinToString("\n\n")

        val epsSection = Regex("""<div\s+class="eps"[^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
            .find(html)?.groupValues?.get(1)
            ?: html

        val episodes = mutableListOf<VodEpisode>()
        val seen = HashSet<String>()
        val epLinkRegex = Regex("""<a\b[^>]*href="(/vodplay/[0-9]+/[^"]+\.html)"[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
        for (match in epLinkRegex.findAll(epsSection)) {
            val resolved = resolveUrl(base, match.groupValues[1]) ?: continue
            if (!seen.add(resolved)) continue
            val epTitle = cleanText(match.groupValues[2])
            if (epTitle.isEmpty()) continue
            val numFromUrl = Regex("""ep([0-9]+)\.html""", RegexOption.IGNORE_CASE)
                .find(resolved)?.groupValues?.get(1)?.toLongOrNull()
            episodes.add(
                VodEpisode(
                    title = epTitle,
                    playUrl = resolved,
                    orderNumber = extractOrderNumber(epTitle, numFromUrl ?: (episodes.size + 1).toLong()),
                )
            )
        }

        // dramasq.io 預設倒序，統一整理為正序以配合正/倒序按鈕
        val ascending = episodes.sortedBy { it.orderNumber }
        val lines = if (ascending.isNotEmpty()) {
            listOf(VodSourceLine(name = "多片源播放（進播放頁切換）", sid = "0", episodes = ascending))
        } else {
            emptyList()
        }

        return VodDetail(
            site = VodSite.DRAMASQ_IO,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = poster,
            remark = fallbackItem.remark,
            synopsis = synopsis,
            sourceLines = lines,
        )
    }

    // ==================== 共用工具 ====================

    /**
     * 將 Android WebView TLS 憑證相容度高且起播穩定的線路排前；IK雲放後面但保留手動切換。
     */
    internal fun sourceLinePriority(name: String): Int = when {
        name.contains("m3u8", ignoreCase = true) -> 0
        name.contains("LZYun", ignoreCase = true) || name.contains("量子") -> 1
        name.contains("飛雲") || name.contains("FYun", ignoreCase = true) -> 2
        name.contains("極速") -> 3
        name.contains("L雲") -> 4
        name.contains("WYun", ignoreCase = true) || name.contains("無極") -> 5
        name.contains("光速") || name.contains("GYun", ignoreCase = true) -> 6
        name.contains("豪華") || name.contains("OK", ignoreCase = true) -> 7
        name.contains("飛快") || name.contains("藍光") || name.contains("非凡") -> 8
        name.contains("優質") || name.contains("索尼") -> 9
        name.contains("XYun", ignoreCase = true) || name.contains("大洋") || name.contains("矽谷") -> 10
        name.contains("亞太") || name.contains("亞東") || name.contains("閃電") -> 12
        name.contains("南亞") -> 18
        name.contains("速播") -> 40
        name.contains("IK", ignoreCase = true) -> 90
        else -> 25
    }

    private fun regionLabelFromXyzPath(path: String): String = when {
        path.startsWith("/tw/") -> "台劇"
        path.startsWith("/kr/") -> "韓劇"
        path.startsWith("/jp/") -> "日劇"
        path.startsWith("/cn/") -> "陸劇"
        path.startsWith("/us/") -> "美劇"
        else -> ""
    }

    private fun friendlySourceCode(code: String): String = when (code.lowercase()) {
        "hnzy" -> "紅牛雲"
        "mdzy" -> "魔都雲"
        "sdzy", "sdzy2" -> "閃電雲"
        "xlzy" -> "新浪雲"
        "ikzy", "ikyun" -> "IK雲"
        "ffzy" -> "非凡雲"
        "lzzy" -> "量子雲"
        "bfzy" -> "暴風雲"
        "gszy" -> "光速雲"
        "wjzy" -> "無極雲"
        else -> code.uppercase()
    }

    private fun parseBaseUrl(rawUrl: String, site: VodSite): HttpUrl =
        rawUrl.toHttpUrlOrNull() ?: site.baseUrl.toHttpUrl()

    private val cardStart = Regex("""<div\b[^>]*\sclass\s*=\s*["']\s*card\s*["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val commonAltRegex = Regex("""\salt\s*=\s*(["'])(.*?)\1""", RegexOption.IGNORE_CASE)
    private val commonHrefRegex = Regex("""href\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
    private val commonChangeSidRegex = Regex("""changeSid\s*\(\s*['"]([^'"]+)['"]\s*\)""", RegexOption.IGNORE_CASE)
    private val commonHashSidRegex = Regex("""#sid=([0-9]+)""")
    private val commonUrlEpNumRegex = Regex("""-([0-9]+)\.html""")
    private val commonYear4Regex = Regex("""(?<!\d)(19|20)\d{2}(?!\d)""")
    private val exactYear4Regex = Regex("""^(?:19|20)\d{2}$""")
    private val commonDigitsRegex = Regex("""[0-9]+""")
    private val commonWhitespaceRegex = Regex("""\s+""")
    private val twUploadDateRegex = Regex("""itemprop\s*=\s*["'](?:dateModified|uploadDate)["'][^>]*content\s*=\s*["']((?:19|20)\d{2}-\d{2}-\d{2})""", RegexOption.IGNORE_CASE)
    private val gimyYearFromUrlRegex = Regex("""/voddetail2/((?:19|20)\d{2})\d+\.html""", RegexOption.IGNORE_CASE)
    private val gimyNoteRegex = Regex("""<span\b[^>]*class="[^"]*\bnote\b[^"]*"[^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
    private val aigmScoreRegex = Regex("""<span\s+class="vc__score">([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
    private val aigmSubRegex = Regex("""<div\s+class="vc__sub">([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val aigmPopTagsBlockRegex = Regex("""<div\s+class\s*=\s*["']vc__d-tags["'][^>]*>([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val aigmPopTagRegex = Regex("""<span[^>]*>([\s\S]*?)</span>""", RegexOption.IGNORE_CASE)
    private val aigmPopUpdatedRegex = Regex("""更新\s*[:：]?\s*(?:</em>)?\s*((?:19|20)\d{2}[-./年]\d{1,2}[-./月]\d{1,2})""")
    private val xyzCardHrefRegex = Regex("""<a\b[^>]*\shref\s*=\s*["'](/(?:tw|kr|jp|cn|us|th|other)/[0-9]+/)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val xyzCardTitleRegex = Regex("""<div\s+class="title">([^<]+)</div>""", RegexOption.IGNORE_CASE)
    private val xyzFirstEpRegex = Regex("""<a\s+href="/(?:tw|kr|jp|cn|us|th|other)/[0-9]+/[^"]+\.html"[^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
    private val iconOtherRegex = Regex("""<span\s+class="icon-other">([^<]+)</span>""", RegexOption.IGNORE_CASE)
    private val dsqIoCardHrefRegex = Regex("""<a\b[^>]*\shref\s*=\s*["'](/detail/([0-9]+)\.html)["'][^>]*>""", RegexOption.IGNORE_CASE)
    private val dsqIoTitleRegex = Regex("""<div\s+class="title">([\s\S]*?)</div>""", RegexOption.IGNORE_CASE)
    private val dsqIoTxtTitleRegex = Regex("""<div\s+class="title\s+txttitle"[^>]*>\s*<a[^>]*>([\s\S]*?)</a>""", RegexOption.IGNORE_CASE)
    private val dsqIoYearSuffixRegex = Regex("""\((\d{4})\)$""")
    private val dsqIoContentSpanRegex = Regex("""<span\s+class="content">([^<]+)</span>""", RegexOption.IGNORE_CASE)

    private fun extractOrderNumber(title: String, fallback: Long): Long {
        VodRules.dateKey(title)?.let { return it.toLong() }
        val m = commonDigitsRegex.find(title)
        return m?.value?.toLongOrNull() ?: fallback
    }

    private fun resolveUrl(base: HttpUrl, raw: String): String? {
        val cleaned = raw.trim().replace("&amp;", "&")
        if (cleaned.isEmpty() || cleaned.startsWith("javascript:", ignoreCase = true)) return null
        return base.resolve(cleaned)?.toString()
    }

    @Suppress("DEPRECATION")
    fun cleanText(rawHtml: String): String {
        if (rawHtml.isBlank()) return ""
        if ('<' !in rawHtml && '&' !in rawHtml) {
            return rawHtml.replace('\uFFFC', ' ').replace('\u00A0', ' ').replace(commonWhitespaceRegex, " ").trim()
        }
        val decoded = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            Html.fromHtml(rawHtml, Html.FROM_HTML_MODE_LEGACY).toString()
        } else {
            Html.fromHtml(rawHtml).toString()
        }
        return decoded
            .replace('\uFFFC', ' ')
            .replace('\u00A0', ' ')
            .replace(commonWhitespaceRegex, " ")
            .trim()
    }
}
