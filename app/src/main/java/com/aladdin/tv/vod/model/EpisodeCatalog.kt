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
                val lineKeys = hashSetOf<String>()
                for (ep in lines[idx].episodes) {
                    if (ep.playUrl.isBlank()) continue
                    val key = VodRules.episodeKey(ep.title).ifBlank { ep.playUrl }
                    // Do not collapse ambiguous, identically titled entries on the same line.
                    if (key in seen || !urls.add(ep.playUrl)) continue
                    lineKeys.add(key)
                    rows.add(Entry(detail, idx, ep))
                }
                seen.addAll(lineKeys)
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
        return entries.singleOrNull { VodRules.episodeKey(it.episode.title) == key }
    }

    val firstPlayable get() = episodes.firstOrNull { !VodRules.isExtra(it.title) }

    fun fallback(title: String, tried: Set<String>): Entry? {
        if (VodRules.isExtra(title) || VodRules.episodeOrder(title) == null) return null
        val key = VodRules.episodeKey(title)
        for (detail in details) {
            if (detail.detailUrl in tried) continue
            detail.sourceLines.forEachIndexed { index, line ->
                val match = line.episodes.singleOrNull {
                    it.playUrl.isNotBlank() && VodRules.episodeKey(it.title) == key
                }
                if (match != null) return Entry(detail, index, match)
            }
        }
        return null
    }
}
