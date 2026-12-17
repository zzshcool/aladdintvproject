package com.aladdin.tv.vod.model

/** The preferred line wins overlaps. Each missing episode keeps its real site and line. */
internal class EpisodeCatalog(
    primary: VodDetail,
    preferred: Int,
    others: List<VodDetail> = emptyList(),
) {
    data class Entry(val detail: VodDetail, val lineIndex: Int, val episode: VodEpisode)
    private val entries: List<Entry>
    val episodes: List<VodEpisode>
    private val byUrl: Map<String, Entry>

    init {
        val rows = mutableListOf<Entry>()
        val seen = hashSetOf<String>()
        val urls = hashSetOf<String>()
        for (detail in listOf(primary) + others) {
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
        // Preserve the site's order for a single list, movies and date-based programmes.
        val numbered = rows.filter { number(it.episode) != null }
        entries = if (numbered.isEmpty() || rows.all {
                it.detail === rows.first().detail && it.lineIndex == rows.first().lineIndex
            }) rows else {
            val sorted = numbered.sortedBy { number(it.episode) }.iterator()
            rows.map { if (number(it.episode) == null) it else sorted.next() }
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

    companion object {
        private val digits = Regex("""\d+""")
        private fun number(ep: VodEpisode): Long? {
            if (VodRules.dateKey(ep.title) != null) return null
            return digits.find(ep.title)?.value?.toLongOrNull()
        }
    }
}
