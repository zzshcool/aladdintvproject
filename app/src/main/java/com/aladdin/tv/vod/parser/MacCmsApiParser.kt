package com.aladdin.tv.vod.parser

import com.aladdin.tv.vod.model.VodCategory
import com.aladdin.tv.vod.model.VodDetail
import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodRules
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.model.VodSourceLine
import com.aladdin.tv.vod.model.VodStats
import com.aladdin.tv.vod.model.VodTitle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URLEncoder

/**
 * 蘋果 CMS V10 標準 JSON API 共用解析器：
 * - 透過 `?ac=detail&t={typeId}&pg={page}` 取得含年份、地區、更新時間與片源的完整列表
 * - 透過 `?ac=detail&ids={vodId}` 取得詳情並優先挑選 `.m3u8` 直連線路供原生 ExoPlayer 硬解
 */
object MacCmsApiParser {

    private data class TypeMap(
        val apiPath: String = "/api.php/provide/vod/",
        val twDrama: Int? = null,
        val krDrama: Int? = null,
        val jpDrama: Int? = null,
        val allMovie: Int? = null,
        val allVariety: Int? = null,
        val twVariety: Int? = null,
        val jkVariety: Int? = null,
        val allAnime: Int? = null,
        val jkAnime: Int? = null,
    )

    // 以下分類 ID 皆於 2026-12-27 實測各站 `?ac=list&pg=1` 取得
    private val siteMaps: Map<VodSite, TypeMap> = mapOf(
        VodSite.SUONI_API to TypeMap(
            twDrama = 18, krDrama = 15, jpDrama = 16,
            allMovie = 1,
            allVariety = 3, twVariety = 27, jkVariety = 26,
            allAnime = 4, jkAnime = 30,
        ),
        VodSite.LZI_API to TypeMap(
            twDrama = 21, krDrama = 15, jpDrama = 22,
            allMovie = 1,
            allVariety = 3, twVariety = 26, jkVariety = 27,
            allAnime = 4, jkAnime = 30,
        ),
        VodSite.BFZY_API to TypeMap(
            twDrama = 35, krDrama = 34, jpDrama = 36,
            allMovie = 20,
            allAnime = 39, jkAnime = 41,
        ),
        VodSite.FFZY_API to TypeMap(
            twDrama = 21, krDrama = 15, jpDrama = 22,
            allMovie = 1,
            allVariety = 3, twVariety = 26, jkVariety = 27,
            allAnime = 4, jkAnime = 30,
        ),
        VodSite.GUANGSU_API to TypeMap(
            twDrama = 22, krDrama = 16, jpDrama = 21,
            allMovie = 1,
            allVariety = 3,
            allAnime = 4,
        ),
        VodSite.JSZY_API to TypeMap(
            twDrama = 28, krDrama = 5, jpDrama = 6,
            allMovie = 2,
            allVariety = 27, jkVariety = 31,
            allAnime = 17, jkAnime = 25,
        ),
        VodSite.WUJIN_API to TypeMap(
            twDrama = 15, krDrama = 22, jpDrama = 23,
            allMovie = 1,
            allVariety = 3, twVariety = 27, jkVariety = 26,
            allAnime = 4,
        ),
        VodSite.MDZY_API to TypeMap(
            allMovie = 7,
            allVariety = 9,
            allAnime = 2, jkAnime = 2,
        ),
        VodSite.HONGNIU_API to TypeMap(
            twDrama = 16, krDrama = 18, jpDrama = 14,
            allMovie = 1,
            allVariety = 3,
            allAnime = 4,
        ),
        VodSite.IKUN_API to TypeMap(
            twDrama = 27, krDrama = 25,
            allMovie = 1,
            allVariety = 3,
            allAnime = 4,
        ),
    )

    private val htmlTagRegex = Regex("""<[^>]+>""")
    private val exactYear4Regex = Regex("""(?<!\d)((?:19|20)\d{2})(?!\d)""")
    private val aliasSplitRegex = Regex("""[,，、/／;；|｜]""")
    private val aliasGenericRegex = Regex("""^(?:\d+|台劇|台剧|韓劇|韩剧|日劇|日剧|陸劇|陆剧|港劇|港剧|美劇|美剧|泰劇|泰剧|電影|电影|綜藝|综艺|動漫|动漫|動畫|动画|已完結|已完结|更新中)$""")
    private val twAreaRegex = Regex("""台|臺""")
    private val jpAreaRegex = Regex("""日""")
    private val krAreaRegex = Regex("""韩|韓""")
    private val westernAreaRegex = Regex(
        """美國|美国|英國|英国|法國|法国|德國|德国|義大利|意大利|歐美|欧美|歐洲|欧洲|加拿大|澳洲|澳大利亞|澳大利亚|西班牙|俄羅斯|俄罗斯|荷蘭|荷兰|瑞典|瑞士|丹麥|丹麦|挪威|芬蘭|芬兰|波蘭|波兰|奧地利|奥地利|比利時|比利时|葡萄牙|愛爾蘭|爱尔兰|新西蘭|新西兰|紐西蘭|纽西兰|捷克|匈牙利|希臘|希腊|冰島|冰岛|墨西哥|巴西|阿根廷"""
    )

    fun categoryUrl(site: VodSite, category: VodCategory): String? {
        val map = siteMaps[site] ?: return null
        val typeId = when (category) {
            VodCategory.TW_DRAMA -> map.twDrama
            VodCategory.KR_DRAMA -> map.krDrama
            VodCategory.JP_DRAMA -> map.jpDrama
            VodCategory.ALL_MOVIE,
            VodCategory.TW_MOVIE,
            VodCategory.JP_KR_MOVIE,
            VodCategory.WESTERN_MOVIE,
            -> map.allMovie
            VodCategory.TW_VARIETY -> map.twVariety
            VodCategory.KR_VARIETY -> map.jkVariety
            VodCategory.JP_VARIETY -> map.jkVariety
            VodCategory.ALL_VARIETY -> map.allVariety
            VodCategory.JP_ANIME -> map.jkAnime
            VodCategory.ALL_ANIME -> map.allAnime
        } ?: return null
        return "${site.baseUrl}${map.apiPath}?ac=detail&t=$typeId&pg=1"
    }

    fun searchUrl(site: VodSite, keyword: String): String? {
        val map = siteMaps[site] ?: return null
        // 多數 MacCMS API 僅以簡體索引，先轉簡體避免繁體搜尋回傳 0 筆（如非凡／光速／極速）
        val normalized = VodTitle.toSimplifiedSearch(keyword.trim())
        val encoded = URLEncoder.encode(normalized, "UTF-8").replace("+", "%20")
        return "${site.baseUrl}${map.apiPath}?ac=detail&wd=$encoded"
    }

    fun parseCatalog(site: VodSite, jsonText: String, pageUrl: String): SitePageResult {
        val root = runCatching { JSONObject(jsonText) }.getOrNull() ?: return SitePageResult(emptyList())
        val array = root.optJSONArray("list") ?: return SitePageResult(emptyList())
        val items = ArrayList<VodItem>(array.length())
        val seen = HashSet<String>()
        val apiBase = "${site.baseUrl}${siteMaps[site]?.apiPath ?: "/api.php/provide/vod/"}"

        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val vodId = obj.optString("vod_id", "").trim()
            val title = obj.optString("vod_name", "").trim()
            if (vodId.isEmpty() || title.isEmpty()) continue
            val detailUrl = "$apiBase?ac=detail&ids=$vodId"
            if (!seen.add(detailUrl)) continue

            val posterUrl = obj.optString("vod_pic", "").trim()
            val remark = obj.optString("vod_remarks", "").trim()
            val area = obj.optString("vod_area", "").trim()
            val rawYear = obj.optString("vod_year", "").trim()
            val year = exactYear4Regex.find(rawYear)?.groupValues?.get(1).orEmpty()
            val aliases = obj.optString("vod_sub", "")
                .split(aliasSplitRegex)
                .map { it.trim() }
                .filter { it.length >= 2 && it != title && !aliasGenericRegex.matches(it) }
                .distinct()
                .take(6)
            val updated = VodRules.dateKey(obj.optString("vod_time", ""))
            val stats = VodStats(
                updated = updated,
                released = year.toIntOrNull()?.times(10000),
            )
            items.add(
                VodItem(
                    site = site,
                    title = title,
                    detailUrl = detailUrl,
                    posterUrl = posterUrl,
                    remark = remark,
                    regionTag = area,
                    year = year,
                    stats = stats,
                    aliases = aliases,
                )
            )
        }

        val currentPage = root.optInt("page", 1).coerceAtLeast(1)
        val pageCount = root.optInt("pagecount", 1).coerceAtLeast(1)
        val nextUrl = if (currentPage < pageCount) {
            pageUrl.toHttpUrlOrNull()?.newBuilder()
                ?.setQueryParameter("pg", (currentPage + 1).toString())
                ?.build()?.toString()
        } else {
            null
        }
        return SitePageResult(items = items, nextPageUrl = nextUrl)
    }

    fun parseDetail(site: VodSite, jsonText: String, fallbackItem: VodItem): VodDetail {
        val root = runCatching { JSONObject(jsonText) }.getOrNull()
        val obj = root?.optJSONArray("list")?.optJSONObject(0)
        if (obj == null) {
            return VodDetail(
                site = site,
                title = fallbackItem.title,
                detailUrl = fallbackItem.detailUrl,
                posterUrl = fallbackItem.posterUrl,
                remark = fallbackItem.remark,
                synopsis = "",
                sourceLines = emptyList(),
            )
        }

        val title = obj.optString("vod_name", "").trim().ifEmpty { fallbackItem.title }
        val poster = obj.optString("vod_pic", "").trim().ifEmpty { fallbackItem.posterUrl }
        val remark = obj.optString("vod_remarks", "").trim().ifEmpty { fallbackItem.remark }
        val rawContent = obj.optString("vod_content", "").trim()
        val synopsis = rawContent.replace(htmlTagRegex, " ").replace(Regex("""\s+"""), " ").trim()

        val fromParts = obj.optString("vod_play_from", "").split("$$$")
        val urlGroups = obj.optString("vod_play_url", "").split("$$$")
        val m3u8Lines = mutableListOf<VodSourceLine>()
        val otherLines = mutableListOf<VodSourceLine>()

        for (g in urlGroups.indices) {
            val fromLabel = fromParts.getOrNull(g)?.trim().orEmpty().ifEmpty { "線路 ${g + 1}" }
            val rawGroup = urlGroups[g].trim()
            if (rawGroup.isEmpty()) continue

            val eps = mutableListOf<VodEpisode>()
            val seenUrl = HashSet<String>()
            for ((idx, entry) in rawGroup.split('#').withIndex()) {
                val trimmed = entry.trim()
                if (trimmed.isEmpty()) continue
                val parts = trimmed.split('$', limit = 2)
                val epTitle: String
                val playUrl: String
                if (parts.size == 2) {
                    epTitle = parts[0].trim().ifEmpty { "第${idx + 1}集" }
                    playUrl = parts[1].trim()
                } else {
                    epTitle = if (rawGroup.contains('#')) "第${idx + 1}集" else "正片"
                    playUrl = parts[0].trim()
                }
                if (!playUrl.startsWith("http://") && !playUrl.startsWith("https://")) continue
                if (!seenUrl.add(playUrl)) continue
                eps.add(
                    VodEpisode(
                        title = epTitle,
                        playUrl = playUrl,
                        orderNumber = (idx + 1).toLong(),
                        sid = "${g + 1}",
                    )
                )
            }
            if (eps.isEmpty()) continue
            val isM3u8 = fromLabel.contains("m3u8", ignoreCase = true) ||
                eps.first().playUrl.contains(".m3u8", ignoreCase = true)
            val lineName = "${site.shortName} · $fromLabel"
            val line = VodSourceLine(name = lineName, sid = "${g + 1}", episodes = eps)
            if (isM3u8) m3u8Lines.add(line) else otherLines.add(line)
        }

        // 優先排列 M3U8 直連線路，同時保留其他可播線路避免 M3U8 缺集時遺失集數
        val orderedLines = m3u8Lines + otherLines
        return VodDetail(
            site = site,
            title = title,
            detailUrl = fallbackItem.detailUrl,
            posterUrl = poster,
            remark = remark,
            synopsis = synopsis,
            sourceLines = orderedLines,
        )
    }

    /**
     * MacCMS API 列表不支援直接以 URL 傳遞地區參數，於用戶端依 `vod_area` 精準過濾。
     */
    fun matchesCategoryArea(category: VodCategory, area: String): Boolean {
        if (category != VodCategory.TW_MOVIE &&
            category != VodCategory.JP_KR_MOVIE &&
            category != VodCategory.WESTERN_MOVIE &&
            category != VodCategory.KR_VARIETY &&
            category != VodCategory.JP_VARIETY &&
            category != VodCategory.JP_ANIME
        ) {
            return true
        }
        val clean = area.trim()
        if (clean.isEmpty()) return false
        return when (category) {
            VodCategory.TW_MOVIE -> twAreaRegex.containsMatchIn(clean)
            VodCategory.JP_KR_MOVIE -> jpAreaRegex.containsMatchIn(clean) || krAreaRegex.containsMatchIn(clean)
            VodCategory.WESTERN_MOVIE -> westernAreaRegex.containsMatchIn(clean)
            VodCategory.KR_VARIETY -> krAreaRegex.containsMatchIn(clean)
            VodCategory.JP_VARIETY, VodCategory.JP_ANIME -> jpAreaRegex.containsMatchIn(clean)
            else -> true
        }
    }
}
