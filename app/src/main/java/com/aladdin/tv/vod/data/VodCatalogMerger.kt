package com.aladdin.tv.vod.data

import com.aladdin.tv.vod.model.PosterHash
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
        val unique = (current + more).flatMap { card ->
            if (card.seriesMembers.isNotEmpty()) {
                card.seriesMembers.flatMap { m -> listOf(m) + m.alternateSources }
            } else {
                listOf(card) + card.alternateSources
            }
        }
            .distinctBy { it.detailUrl }
            .map {
                if (it.alternateSources.isEmpty() && it.seriesMembers.isEmpty()) it
                else it.copy(alternateSources = emptyList(), seriesMembers = emptyList())
            }
        return if (combine) deduplicateAcrossSites(unique) else unique
    }

    private class TitleMeta(
        val key: String,
        val markers: List<String>,
        val digits: List<String>,
    )

    private inner class TitleMetaCache(initialCapacity: Int) {
        private val cache = HashMap<Triple<VodSite, String, String>, TitleMeta>(initialCapacity)

        fun metaOf(item: VodItem): TitleMeta {
            val cacheKey = Triple(item.site, item.title, item.year)
            cache[cacheKey]?.let { return it }
            val key = VodTitle.identify(item).key
            return buildAndPut(cacheKey, key)
        }

        fun put(item: VodItem, key: String): TitleMeta =
            buildAndPut(Triple(item.site, item.title, item.year), key)

        private fun buildAndPut(cacheKey: Triple<VodSite, String, String>, key: String): TitleMeta {
            val meta = TitleMeta(
                key = key,
                markers = editionMarkers.findAll(key).map { it.value }.toList(),
                digits = digitTokens.findAll(key).map { it.value }.toList(),
            )
            cache[cacheKey] = meta
            return meta
        }
    }

    private fun deduplicateAcrossSites(items: List<VodItem>): List<VodItem> {
        val grouped = LinkedHashMap<String, MutableList<MutableList<VodItem>>>()
        val seriesBuckets = LinkedHashMap<String, MutableList<VodItem>>()
        val seriesOrderKey = LinkedHashMap<String, String>()
        // 主鍵與別名鍵索引：aliasKey -> 既有 grouped 主鍵
        val keyIndex = HashMap<String, String>()
        // 僅在無海報雜湊時作為嚴格後備索引：(year, country, episode) -> 既有正規化 key 清單
        val fuzzyIndex = HashMap<Triple<String, String, Int>, MutableList<String>>()
        // 批內片名正規化鍵與特徵快取（含 site、title、year），避免比對迴圈重跑 Regex
        val metaCache = TitleMetaCache(items.size * 2)

        fun registerAliases(bucketKey: String, primaryKey: String, aliasKeys: List<String>) {
            if (!keyIndex.containsKey(primaryKey)) keyIndex[primaryKey] = bucketKey
            for (ak in aliasKeys) {
                if (!keyIndex.containsKey(ak)) keyIndex[ak] = bucketKey
            }
        }

        for (original in items) {
            val collection = VodTitle.seriesCollectionTitle(original.title)
            if (collection != null) {
                val markerKey = "__series__:$collection"
                if (markerKey !in seriesBuckets) {
                    seriesBuckets[markerKey] = mutableListOf()
                    seriesOrderKey[markerKey] = collection
                    grouped[markerKey] = mutableListOf()
                }
                seriesBuckets.getValue(markerKey).add(original)
                continue
            }

            val identity = VodTitle.identify(original)
            val year = original.year.ifBlank { identity.year }
            val region = original.regionTag.ifBlank { identity.region }
            val item = if (year == original.year && region == original.regionTag) original
                else original.copy(year = year, regionTag = region)
            val key = identity.key
            val itemMeta = metaCache.put(item, key)
            if (key.isEmpty()) {
                grouped[item.detailUrl] = mutableListOf(mutableListOf(item))
            } else {
                val aliasKeys = buildList {
                    for (alias in item.aliases) {
                        val ak = VodTitle.aliasKey(alias)
                        if (ak.isNotEmpty() && ak != key) add(ak)
                    }
                    val stripped = VodTitle.strippedSubtitleKey(item.title)
                    if (stripped.isNotEmpty() && stripped != key) add(stripped)
                }.distinct()
                val buckets = grouped[key]
                val targetGroup = buckets?.firstOrNull { canMerge(it, item) }
                if (targetGroup != null) {
                    targetGroup.add(item)
                    registerAliases(key, key, aliasKeys)
                    continue
                }
                // 別名比對：以 MacCMS vod_sub 等原名／別名匹配既有群組（仍須通過相容與版次檢查）
                val aliasHitKey = if (buckets == null) {
                    (listOf(key) + aliasKeys).firstNotNullOfOrNull { k ->
                        keyIndex[k]?.takeIf { mapped -> mapped != key && grouped.containsKey(mapped) }
                    }
                } else null
                if (aliasHitKey != null) {
                    val aliasGroup = grouped[aliasHitKey]?.firstOrNull { group ->
                        canMerge(group, item) && group.any { metaCache.metaOf(it).markers == itemMeta.markers }
                    }
                    if (aliasGroup != null) {
                        aliasGroup.add(item)
                        registerAliases(aliasHitKey, key, aliasKeys)
                        continue
                    }
                }
                val fuzzyKey = fuzzyIndexKey(item, key)
                if (buckets == null && fuzzyKey != null) {
                    val matchedBucket = fuzzyIndex[fuzzyKey]
                        ?.asSequence()
                        ?.mapNotNull { candidateKey -> grouped[candidateKey] }
                        ?.flatten()
                        ?.firstOrNull { group -> group.any { fuzzyCompatible(it, item, metaCache.metaOf(it), itemMeta) } && canMerge(group, item) }
                    if (matchedBucket != null) {
                        matchedBucket.add(item)
                        continue
                    }
                }
                if (buckets != null) {
                    onSplit?.let { report ->
                        for (group in buckets) {
                            val other = group.first { !VodRules.compatible(it, item) }
                            report("key=$key reason=${VodRules.conflict(other, item)} sites=${other.site}/${item.site} " +
                                "years=${other.year}/${item.year} regions=${other.regionTag}/${item.regionTag}")
                        }
                    }
                    buckets.add(mutableListOf(item))
                    registerAliases(key, key, aliasKeys)
                } else {
                    grouped[key] = mutableListOf(mutableListOf(item))
                    registerAliases(key, key, aliasKeys)
                    if (fuzzyKey != null) {
                        val keys = fuzzyIndex.getOrPut(fuzzyKey) { mutableListOf() }
                        if (key !in keys) keys.add(key)
                    }
                }
            }
        }

        val output = ArrayList<VodItem>(grouped.size)
        for ((key, buckets) in grouped) {
            val seriesItems = seriesBuckets[key]
            if (seriesItems != null) {
                combineSeriesCollection(seriesOrderKey.getValue(key), seriesItems)?.let { output.add(it) }
            } else {
                buckets.forEach { output.add(combineGroup(it)) }
            }
        }
        return output
    }

    private fun combineSeriesCollection(collectionTitle: String, rawItems: List<VodItem>): VodItem? {
        if (rawItems.isEmpty()) return null
        // 同單元多來源依單元名分組，各保留最佳主來源並將同單元其他來源存進 alternateSources
        val byUnit = LinkedHashMap<String, MutableList<VodItem>>()
        for (it in rawItems) {
            val unitKey = VodTitle.identify(it).key.ifEmpty { it.detailUrl }
            byUnit.getOrPut(unitKey) { mutableListOf() }.add(it)
        }
        val units = byUnit.values.map { group ->
            val best = group.maxByOrNull { itemScore(it) } ?: group[0]
            val unitAlts = group.filter { it.detailUrl != best.detailUrl }
                .distinctBy { it.detailUrl }
                .map { it.copy(alternateSources = emptyList(), seriesMembers = emptyList()) }
            best.copy(alternateSources = unitAlts, seriesMembers = emptyList())
        }
        val primary = units.first()
        val alts = units.drop(1)
        val bestPoster = primary.posterUrl.ifBlank {
            alts.firstOrNull { it.posterUrl.isNotBlank() }?.posterUrl.orEmpty()
        }
        val bestYear = units.mapNotNull { it.year.toIntOrNull()?.takeIf { y -> y in 1800..2199 } }
            .maxOrNull()?.toString().orEmpty()
        return primary.copy(
            title = collectionTitle,
            posterUrl = bestPoster,
            year = bestYear,
            remark = if (units.size > 1) "共 ${units.size} 個單元" else primary.remark,
            alternateSources = alts,
            seriesMembers = units,
            stats = primary.stats.copy(
                updated = units.mapNotNull { it.stats.updated }.maxOrNull(),
                released = units.mapNotNull { it.stats.released }.maxOrNull(),
            ),
        )
    }

    private val editionMarkers = Regex("""第\d+[季部]|电影|剧场版|特别篇|番外|外传|前传|续集|\d+$""")
    private val digitTokens = Regex("""\d+""")

    private fun fuzzyIndexKey(item: VodItem, key: String): Triple<String, String, Int>? {
        if (key.length < 5) return null
        val year = item.year.takeIf { it.toIntOrNull() in 1800..2199 } ?: return null
        val country = VodRules.country(item.regionTag) ?: return null
        val episode = VodRules.progress(VodRules.cardRemark(item))?.takeIf { it in 1..9999 } ?: return null
        return Triple(year, country, episode)
    }

    private fun sharedUniqueCharCount(a: String, b: String): Int {
        var count = 0
        for (i in a.indices) {
            val ch = a[i]
            // 僅計算 a 中首次出現且存在於 b 的字元，零 Set 配置
            if (a.indexOf(ch) == i && b.indexOf(ch) >= 0) {
                count++
            }
        }
        return count
    }

    private fun fuzzyCompatible(first: VodItem, second: VodItem, metaA: TitleMeta, metaB: TitleMeta): Boolean {
        if (first.site == second.site) return false
        val keyA = metaA.key
        val keyB = metaB.key
        if (keyA.length < 5 || keyB.length < 5 || kotlin.math.abs(keyA.length - keyB.length) > 1) return false
        if (metaA.markers != metaB.markers || metaA.digits != metaB.digits) return false
        val shared = sharedUniqueCharCount(keyA, keyB)
        if (shared < 4 || shared < minOf(keyA.length, keyB.length) - 1) return false
        return editDistanceWithin(keyA, keyB, 2)
    }

    private fun editDistanceWithin(a: String, b: String, limit: Int): Boolean {
        val m = a.length
        val n = b.length
        if (kotlin.math.abs(m - n) > limit) return false
        var prev = IntArray(n + 1) { it }
        var curr = IntArray(n + 1)
        for (i in 1..m) {
            curr[0] = i
            var rowMin = curr[0]
            for (j in 1..n) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(prev[j] + 1, curr[j - 1] + 1, prev[j - 1] + cost)
                if (curr[j] < rowMin) rowMin = curr[j]
            }
            if (rowMin > limit) return false
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[n] <= limit
    }

    private fun posterCompatible(
        first: VodItem,
        second: VodItem,
        distance: Int,
        metaA: TitleMeta,
        metaB: TitleMeta,
        thumbnailLookup: ((String) -> ByteArray?)? = null,
    ): Boolean {
        val keyA = metaA.key
        val keyB = metaB.key
        if (keyA.isBlank() || keyB.isBlank()) return false
        if (metaA.markers != metaB.markers) return false
        val left = listOf(first) + first.alternateSources
        val right = listOf(second) + second.alternateSources
        // A matching poster can corroborate two URLs from one site, never a remake or region conflict.
        if (left.any { x -> right.any { y ->
            when (VodRules.conflict(x, y)) {
                null -> false
                "same-site-insufficient-evidence" -> keyA != keyB
                else -> true
            }
        } }) return false

        fun nccAtLeast(threshold: Double): Boolean {
            if (thumbnailLookup == null) return false
            val ta = first.posterUrl.takeIf { it.isNotBlank() }?.let(thumbnailLookup) ?: return false
            val tb = second.posterUrl.takeIf { it.isNotBlank() }?.let(thumbnailLookup) ?: return false
            return PosterHash.ncc(ta, tb) >= threshold
        }

        val shared = sharedUniqueCharCount(keyA, keyB)
        val minLen = minOf(keyA.length, keyB.length)
        val titleSimilar = keyA == keyB ||
            (shared >= 2 && shared * 2 >= minLen) ||
            (minLen >= 4 && (keyA.contains(keyB) || keyB.contains(keyA)))

        val episode = VodRules.progress(VodRules.cardRemark(first))?.takeIf { it in 1..9999 }
        val otherEpisode = VodRules.progress(VodRules.cardRemark(second))?.takeIf { it in 1..9999 }

        if (episode != null && otherEpisode != null) {
            if (keyA == keyB) {
                if (kotlin.math.abs(episode - otherEpisode) <= 1) {
                    return distance <= 3 || nccAtLeast(0.92)
                }
                // 同片名且無年份／地區衝突時，若縮圖高度一致仍允許合併集數落後數集的慢站
                return distance <= 3 && nccAtLeast(0.95)
            }
            if (episode != otherEpisode) {
                // A mirror can trail by one episode. Require the same year and a single spelling change.
                val validMirror = kotlin.math.abs(episode - otherEpisode) == 1 &&
                    first.year.toIntOrNull() in 1800..2199 && first.year == second.year &&
                    keyA.length >= 5 && keyA.length == keyB.length &&
                    keyA.indices.count { keyA[it] != keyB[it] } == 1
                return validMirror && (distance <= 3 || nccAtLeast(0.92))
            }
            if (titleSimilar) {
                return distance <= 3 || nccAtLeast(0.92)
            }
            val region = VodRules.country(first.regionTag) ?: return false
            if (episode < 4 || first.year.toIntOrNull() !in 1800..2199 ||
                first.year != second.year || region != VodRules.country(second.regionTag)
            ) return false
            // 完全無關譯名：dHash <= 1 直接放行；2..3 須 NCC >= 0.92；微裁切 4..8 須 NCC >= 0.95
            if (distance <= 1) return true
            if (distance <= 3) return nccAtLeast(0.92)
            return nccAtLeast(0.95)
        }

        // 任一方非數字集數（如電影 HD中字／正片、已完結、日期型綜藝）：必須有縮圖 NCC 像素二次驗證才放行
        if (thumbnailLookup == null) return false
        if (titleSimilar) {
            return distance <= 6 && nccAtLeast(0.94)
        }
        val sameYear = first.year.toIntOrNull() in 1800..2199 && first.year == second.year
        return (sameYear && distance <= 4 && nccAtLeast(0.96)) ||
            (distance <= 2 && nccAtLeast(0.97))
    }

    fun mergePosters(
        cards: List<VodItem>,
        lookup: (String) -> Long?,
        thumbnailLookup: ((String) -> ByteArray?)? = null,
    ): List<VodItem> {
        // 放寬 dHash 召回至 <= 8（搭配 posterCompatible 的嚴格 NCC 驗證），解決跨站微裁切海報距離 4..6 漏併問題
        val maxDist = if (thumbnailLookup != null) 8 else 3
        val result = ArrayList<VodItem>(cards.size)
        val resultHashes = ArrayList<Long?>(cards.size)
        val metaCache = TitleMetaCache(cards.size * 2)
        for (card in cards) {
            // 系列單元合輯不可透過海報指紋誤併入單一作品
            if (card.seriesMembers.isNotEmpty()) {
                result.add(card)
                resultHashes.add(null)
                continue
            }
            val hash = card.posterUrl.takeIf { it.isNotBlank() }?.let(lookup)
            if (hash == null) {
                result.add(card)
                resultHashes.add(null)
                continue
            }
            var matchedPos = -1
            var ambiguous = false
            for (idx in resultHashes.indices) {
                val other = resultHashes[idx] ?: continue
                val dist = (hash xor other).countOneBits()
                if (dist > maxDist) continue
                val target = result[idx]
                if (posterCompatible(target, card, dist, metaCache.metaOf(target), metaCache.metaOf(card), thumbnailLookup)) {
                    if (matchedPos >= 0) {
                        ambiguous = true
                        break
                    }
                    matchedPos = idx
                }
            }
            if (matchedPos < 0 || ambiguous) {
                result.add(card)
                resultHashes.add(hash)
            } else {
                val first = result[matchedPos]
                val sources = (listOf(first) + first.alternateSources + card + card.alternateSources)
                    .distinctBy { it.detailUrl }.map { it.copy(alternateSources = emptyList()) }
                result[matchedPos] = combineGroup(sources, keepFirst = true)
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
                val bestYear = primary.year.ifBlank {
                    group.mapNotNull { it.year.toIntOrNull()?.takeIf { y -> y in 1800..2199 } }
                        .maxOrNull()?.toString().orEmpty()
                }
                // 同組內有繁體片名時優先作為顯示標題，避免簡體 API 站蓋過繁體片名
                val bestTitle = if (VodTitle.hasTraditionalChars(primary.title)) {
                    primary.title
                } else {
                    group.firstOrNull { VodTitle.hasTraditionalChars(it.title) }?.title ?: primary.title
                }
                primary.copy(
                    title = bestTitle,
                    posterUrl = bestPoster,
                    year = bestYear,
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
