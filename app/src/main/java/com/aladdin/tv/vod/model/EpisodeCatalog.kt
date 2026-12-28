package com.aladdin.tv.vod.model

/** The preferred line wins overlaps. Each missing episode keeps its real site and line. */
internal class EpisodeCatalog(
    primary: VodDetail,
    preferred: Int,
    others: List<VodDetail> = emptyList(),
) {
    data class Entry(val detail: VodDetail, val lineIndex: Int, val episode: VodEpisode)
    private val details = listOf(primary) + others
    private val entries: List<Entry>
    val episodes: List<VodEpisode>
    private val byUrl: Map<String, Entry>

    init {
        val rows = mutableListOf<Entry>()
        val seen = hashSetOf<String>()
        val urls = hashSetOf<String>()
        for (detail in details) {
            val lines = detail.sourceLines
            val indices = lines.indices.sortedBy { if (detail === primary && it == preferred) 0 else 1 }
            for (idx in indices) {
                val lineEntries = LinkedHashMap<String, Int>()
                for (ep in lines[idx].episodes) {
                    if (ep.playUrl.isBlank()) continue
                    val key = VodRules.episodeKey(ep.title).ifBlank { ep.playUrl }
                    if (key in seen || !urls.add(ep.playUrl)) continue
                    val existingRowIdx = lineEntries[key]
                    if (existingRowIdx != null &&
                        VodRules.sameEpisodeVariant(rows[existingRowIdx].episode.title, ep.title)
                    ) {
                        // 同線路出現同一集的量詞別名（如 第10集／第10期）或畫質變體時擇優保留一筆
                        val prevEp = rows[existingRowIdx].episode
                        val newRank = VodRules.qualityRank(ep.title)
                        val prevRank = VodRules.qualityRank(prevEp.title)
                        val preferNew = newRank > prevRank ||
                            (newRank == prevRank && prevEp.title.endsWith("期") && ep.title.endsWith("集"))
                        if (preferNew) {
                            rows[existingRowIdx] = Entry(detail, idx, ep)
                        }
                        continue
                    }
                    if (!lineEntries.containsKey(key)) lineEntries[key] = rows.size
                    rows.add(Entry(detail, idx, ep))
                }
                seen.addAll(lineEntries.keys)
            }
        }
        // Sort within the same kind of slot. Movies and unnumbered specials retain their positions.
        val order = rows.associate { it.episode.playUrl to VodRules.episodeOrder(it.episode.title) }
        val sorted = rows.filter { order[it.episode.playUrl] != null }
            .groupBy { order.getValue(it.episode.playUrl)!!.dated }
            .mapValues { (_, group) ->
                group.sortedWith(compareBy<Entry> { order.getValue(it.episode.playUrl)!!.season }
                    .thenBy { order.getValue(it.episode.playUrl)!!.index }
                    .thenBy { VodRules.isExtra(it.episode.title) }).iterator()
            }
        entries = rows.map { row ->
            order[row.episode.playUrl]?.let { sorted.getValue(it.dated).next() } ?: row
        }
        episodes = entries.map { it.episode }
        byUrl = entries.associateBy { it.episode.playUrl }
    }

    fun find(url: String, title: String): Entry? {
        byUrl[url]?.let { return it }
        if (title.isBlank()) return null
        val key = VodRules.episodeKey(title)
        val matched = VodRules.matchEpisodeInLine(episodes, title, key) ?: return null
        return byUrl[matched.playUrl]
    }

    val firstPlayable get() = episodes.firstOrNull { !VodRules.isExtra(it.title) }

    fun findInDetail(detail: VodDetail, title: String, singleFeature: Boolean = false): Entry? {
        if (VodRules.isExtra(title)) return null
        val key = VodRules.episodeKey(title)
        val hasOrder = VodRules.episodeOrder(title) != null
        detail.sourceLines.forEachIndexed { index, line ->
            val match = VodRules.matchEpisodeInLine(line.episodes, title, key)
            if (match != null && !VodRules.isExtra(match.title)) {
                return Entry(detail, index, match)
            }
            // 電影或單集無編號作品（如 HD／正片／全集），允許對應備援線路的唯一正片
            if (!hasOrder && singleFeature) {
                val singlePlayable = line.episodes
                    .filter { it.playUrl.isNotBlank() && !VodRules.isExtra(it.title) }
                    .singleOrNull()
                if (singlePlayable != null && VodRules.episodeOrder(singlePlayable.title) == null) {
                    return Entry(detail, index, singlePlayable)
                }
            }
        }
        return null
    }

    fun fallback(title: String, tried: Set<String>): Entry? {
        if (VodRules.isExtra(title)) return null
        val singleFeature = VodRules.episodeOrder(title) == null &&
            episodes.filter { !VodRules.isExtra(it.title) }.all { VodRules.episodeOrder(it.title) == null } &&
            details.filter { it.detailUrl in tried }.ifEmpty { details }.any { detail ->
                detail.sourceLines.any { line ->
                    line.episodes.count { it.playUrl.isNotBlank() && !VodRules.isExtra(it.title) } == 1
                }
            }
        for (detail in details) {
            if (detail.detailUrl in tried) continue
            findInDetail(detail, title, singleFeature = singleFeature)?.let { return it }
        }
        return null
    }
}
