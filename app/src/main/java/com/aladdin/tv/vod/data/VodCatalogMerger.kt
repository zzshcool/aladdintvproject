package com.aladdin.tv.vod.data

import com.aladdin.tv.vod.model.VodCatalogPage
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodRules
import com.aladdin.tv.vod.model.VodTitle
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.parser.SitePageResult
import java.io.IOException

internal class VodCatalogMerger(private val itemScore: (VodItem) -> Int) {
    internal var onSplit: ((String) -> Unit)? = null
    fun buildCatalogPage(
        results: List<Triple<VodSite, SitePageResult, IOException?>>,
        orderMap: Map<VodSite, Int>,
        deduplicateTitles: Boolean,
    ): VodCatalogPage {
        val ordered = results.sortedBy { orderMap[it.first] ?: Int.MAX_VALUE }
        val groupedBySite = LinkedHashMap<VodSite, MutableList<Triple<VodSite, SitePageResult, IOException?>>>()
        for (entry in ordered) {
            groupedBySite.getOrPut(entry.first) { mutableListOf() }.add(entry)
        }

        val failedSites = mutableListOf<VodSite>()
        val nextPages = linkedSetOf<Pair<VodSite, String>>()
        val buckets = mutableListOf<List<VodItem>>()

        for ((site, siteEntries) in groupedBySite) {
            if (siteEntries.any { it.third != null }) failedSites.add(site)
            for ((_, result, error) in siteEntries) {
                if (error != null) result.nextPageUrl?.let { nextPages.add(site to it) }
            }
            val succeeded = siteEntries.filter { it.third == null }
                .sortedBy { it.second.nextPageUrl ?: it.second.items.firstOrNull()?.detailUrl.orEmpty() }
            if (succeeded.isEmpty()) {
                continue
            }
            val mergedItems = LinkedHashMap<String, VodItem>()
            for ((_, parsed, _) in succeeded) {
                for (item in parsed.items) {
                    if (!mergedItems.containsKey(item.detailUrl)) {
                        mergedItems[item.detailUrl] = item
                    }
                }
                if (!parsed.nextPageUrl.isNullOrBlank()) {
                    nextPages.add(site to parsed.nextPageUrl)
                }
            }
            if (mergedItems.isNotEmpty()) {
                buckets.add(mergedItems.values.toList())
            }
        }

        val interleaved = interleaveLists(buckets)
        val finalItems = if (deduplicateTitles) {
            deduplicateAcrossSites(interleaved)
        } else {
            interleaved
        }
        return VodCatalogPage(
            items = finalItems,
            nextPageUrls = nextPages.toList(),
            failedSites = failedSites,
        )
    }

    /**
     * 將不同站點的同名作品歸併為單張主卡，其餘站點收錄至 alternateSources，
     * 進入詳情頁即可一鍵切換站點，免去重複刷屏與重複搜尋。
     * 跨站同名時，缺漏的年份或地區不視為衝突。
     */
    fun mergePages(current: List<VodItem>, more: List<VodItem>, combine: Boolean): List<VodItem> {
        val unique = (current + more).flatMap { listOf(it) + it.alternateSources }
            .distinctBy { it.detailUrl }
            .map { if (it.alternateSources.isEmpty()) it else it.copy(alternateSources = emptyList()) }
        return if (combine) deduplicateAcrossSites(unique) else unique
    }

    private fun deduplicateAcrossSites(items: List<VodItem>): List<VodItem> {
        val grouped = LinkedHashMap<String, MutableList<MutableList<VodItem>>>()
        for (original in items) {
            val identity = VodTitle.identify(original)
            val year = original.year.ifBlank { identity.year }
            val region = original.regionTag.ifBlank { identity.region }
            val item = if (year == original.year && region == original.regionTag) original
                else original.copy(year = year, regionTag = region)
            val key = identity.key
            if (key.isEmpty()) {
                grouped[item.detailUrl] = mutableListOf(mutableListOf(item))
            } else {
                val buckets = grouped.getOrPut(key) { mutableListOf() }
                val targetGroup = buckets.firstOrNull { canMerge(it, item) }
                if (targetGroup != null) {
                    targetGroup.add(item)
                } else {
                    onSplit?.let { report ->
                        for (group in buckets) {
                            val other = group.first { !VodRules.compatible(it, item) }
                            report("key=$key reason=${VodRules.conflict(other, item)} sites=${other.site}/${item.site} " +
                                "years=${other.year}/${item.year} regions=${other.regionTag}/${item.regionTag}")
                        }
                    }
                    buckets.add(mutableListOf(item))
                }
            }
        }

        return grouped.values.flatten().map { group -> combineGroup(group) }
    }

    private val editionMarkers = Regex("""第\d+[季部]|电影|剧场版|特别篇|番外|外传|前传|续集|\d+$""")

    private fun posterCompatible(first: VodItem, second: VodItem, distance: Int): Boolean {
        val a = VodTitle.identify(first).key
        val b = VodTitle.identify(second).key
        if (a.isBlank() || b.isBlank()) return false
        if (editionMarkers.findAll(a).map { it.value }.toList() !=
            editionMarkers.findAll(b).map { it.value }.toList()) return false
        val left = listOf(first) + first.alternateSources
        val right = listOf(second) + second.alternateSources
        // A matching poster can corroborate two URLs from one site, never a remake or region conflict.
        if (left.any { x -> right.any { y ->
            when (VodRules.conflict(x, y)) {
                null -> false
                "same-site-insufficient-evidence" -> a != b
                else -> true
            }
        } }) return false
        val episode = VodRules.progress(VodRules.cardRemark(first)) ?: return false
        val otherEpisode = VodRules.progress(VodRules.cardRemark(second)) ?: return false
        if (episode !in 1..9999 || otherEpisode !in 1..9999) return false
        if (a == b) return kotlin.math.abs(episode - otherEpisode) <= 1
        if (episode != otherEpisode) {
            // A mirror can trail by one episode. Require the same year and a single spelling change.
            return kotlin.math.abs(episode - otherEpisode) == 1 &&
                first.year.toIntOrNull() in 1800..2199 && first.year == second.year &&
                a.length >= 5 && a.length == b.length &&
                a.indices.count { a[it] != b[it] } == 1
        }
        val shared = a.toSet().intersect(b.toSet()).size
        if (shared >= 2 && shared * 2 >= minOf(a.length, b.length)) return true
        // 完全無關譯名需近乎相同海報（漢明距離 <= 1）且已播較多集數，降低誤併風險
        val region = VodRules.country(first.regionTag) ?: return false
        return distance <= 1 && episode >= 4 && first.year.toIntOrNull() in 1800..2199 &&
            first.year == second.year && region == VodRules.country(second.regionTag)
    }

    fun mergePosters(cards: List<VodItem>, lookup: (String) -> Long?): List<VodItem> {
        // At distance <= 3 at least one of the four 16-bit bands must match.
        val index = HashMap<Int, MutableList<Pair<Int, Long>>>()
        val result = ArrayList<VodItem>(cards.size)
        for (card in cards) {
            val hash = card.posterUrl.takeIf { it.isNotBlank() }?.let(lookup)
            if (hash == null) {
                result.add(card)
                continue
            }
            val bands = IntArray(4) { (it shl 16) or ((hash ushr (16 * it)).toInt() and 65535) }
            val candidates = LinkedHashMap<Int, Int>()
            for (band in bands) index[band]?.forEach { (pos, other) ->
                val dist = (hash xor other).countOneBits()
                if (dist <= 3) {
                    val prev = candidates[pos]
                    if (prev == null || dist < prev) candidates[pos] = dist
                }
            }
            val pos = candidates.entries.singleOrNull { (idx, dist) -> posterCompatible(result[idx], card, dist) }?.key
            if (pos == null) {
                for (band in bands) index.getOrPut(band) { mutableListOf() }.add(result.size to hash)
                result.add(card)
            } else {
                val first = result[pos]
                val sources = (listOf(first) + first.alternateSources + card + card.alternateSources)
                    .distinctBy { it.detailUrl }.map { it.copy(alternateSources = emptyList()) }
                result[pos] = combineGroup(sources, keepFirst = true)
            }
        }
        return if (cards.size == result.size) cards else result
    }

    private fun combineGroup(group: List<VodItem>, keepFirst: Boolean = false): VodItem {
        return run {
            if (group.size == 1) {
                group[0]
            } else {
                val primary = if (keepFirst) group[0] else group.maxByOrNull { itemScore(it) } ?: group[0]
                val alts = group.filter { it.detailUrl != primary.detailUrl }
                val bestPoster = primary.posterUrl.ifBlank {
                    alts.firstOrNull { it.posterUrl.isNotBlank() }?.posterUrl.orEmpty()
                }
                primary.copy(
                    posterUrl = bestPoster,
                    alternateSources = alts,
                    stats = primary.stats.copy(
                        updated = group.mapNotNull { it.stats.updated }.maxOrNull(),
                        released = group.mapNotNull { it.stats.released }.minOrNull(),
                        views = group.mapNotNull { it.stats.views }.maxOrNull(),
                        rating = primary.stats.rating ?: alts.firstNotNullOfOrNull { it.stats.rating },
                    ),
                )
            }
        }
    }

    private fun canMerge(group: List<VodItem>, candidate: VodItem): Boolean =
        group.all { VodRules.compatible(it, candidate) }

    private fun interleaveLists(lists: List<List<VodItem>>): List<VodItem> {
        if (lists.size <= 1) return lists.firstOrNull().orEmpty()
        val output = mutableListOf<VodItem>()
        val maxLen = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until maxLen) {
            for (list in lists) {
                if (i < list.size) {
                    output.add(list[i])
                }
            }
        }
        return output
    }
}
