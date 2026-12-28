package com.aladdin.tv.vod.model

enum class PlaybackCommand {
    PLAY, PAUSE, TOGGLE;

    fun targetPlaying(playing: Boolean): Boolean = when (this) {
        PLAY -> true
        PAUSE -> false
        TOGGLE -> !playing
    }
}

object VodRules {
    fun adjacentEpisode(episodes: List<VodEpisode>, current: VodEpisode, direction: Int): VodEpisode? {
        if (direction != 1 && direction != -1) return null
        val unique = episodes.filter { it.playUrl.isNotBlank() }.distinctBy { it.playUrl }
        val index = unique.indexOfFirst { it.playUrl == current.playUrl }
        if (index < 0) return null
        val adjacent = generateSequence(index + direction) { it + direction }.takeWhile { it in unique.indices }
        return adjacent.map { unique[it] }.firstOrNull { !isExtra(it.title) }
    }

    fun historyPosition(position: Int, duration: Int, ended: Boolean): Int =
        if (ended || (duration > 60 && position >= duration - 15)) 0 else position.coerceAtLeast(0)

    const val EARLIER = "更早年份"
    fun years(top: Int) = (top downTo top - 4).map { it.toString() } + EARLIER

    fun olderYears(top: Int): List<List<Int>> =
        (top - 5 downTo 1950).groupBy { it / 10 }.values.toList()

    fun indexOfCard(items: List<VodItem>, url: String): Int = items.indexOfFirst {
        it.detailUrl == url || it.alternateSources.any { alt -> alt.detailUrl == url }
    }

    fun preferredSource(sources: List<VodPlaySource>, episode: VodEpisode, line: VodSourceLine?): Int {
        val sid = episode.sid.ifBlank { line?.sid.orEmpty() }
        val exact = sources.indexOfFirst { it.playUrl == episode.playUrl && sid.isNotBlank() && it.cookieSid == sid }
        if (exact >= 0) return exact
        val named = sources.indexOfFirst { it.playUrl == episode.playUrl && it.label == line?.name }
        if (named >= 0) return named
        return sources.indexOfFirst { it.playUrl == episode.playUrl }.coerceAtLeast(0)
    }

    fun resumeTarget(lines: List<VodSourceLine>, url: String, title: String, sid: String = ""): Pair<Int, VodEpisode>? {
        if (sid.isNotBlank() && url.isNotBlank()) {
            lines.forEachIndexed { index, line ->
                line.episodes.firstOrNull { it.playUrl == url && it.sid.ifBlank { line.sid } == sid }
                    ?.let { return index to it }
            }
        }
        lines.forEachIndexed { index, line ->
            line.episodes.firstOrNull { url.isNotBlank() && it.playUrl == url }?.let { return index to it }
        }
        if (title.isBlank()) return null
        val key = episodeKey(title)
        lines.forEachIndexed { index, line ->
            val episode = matchEpisodeInLine(line.episodes, title, key)
            if (episode != null) return index to episode
        }
        return null
    }

    internal fun qualityRank(title: String): Int {
        val raw = title.lowercase()
        return when {
            Regex("""(?<!\d)8k|4320p""").containsMatchIn(raw) -> 4320
            Regex("""(?<!\d)4k|2160p|uhd""").containsMatchIn(raw) -> 2160
            Regex("""1440p|2k""").containsMatchIn(raw) -> 1440
            Regex("""1080[pi]|fhd|藍光|蓝光""").containsMatchIn(raw) -> 1080
            Regex("""720[pi]|超清""").containsMatchIn(raw) -> 720
            Regex("""hd|高清""").containsMatchIn(raw) -> 600
            Regex("""480[pi]|sd""").containsMatchIn(raw) -> 480
            Regex("""360[pi]""").containsMatchIn(raw) -> 360
            else -> 0
        }
    }

    /**
     * 在單一線路中尋找對應集數：
     * - 標題完全相同且唯一時直接命中；完全相同但重複出現視為語意不明回傳 null。
     * - 正規化 key 命中多筆時，僅於屬於可區分畫質變體（如 1080P／720P）時擇優挑選最高畫質，避免整條線路被跳過。
     */
    internal fun matchEpisodeInLine(episodes: List<VodEpisode>, title: String, key: String = episodeKey(title)): VodEpisode? {
        val playable = episodes.filter { it.playUrl.isNotBlank() }
        val exact = playable.filter { it.title == title }
        if (exact.size == 1) return exact[0]
        if (exact.size > 1) return null
        val byKey = playable.filter { episodeKey(it.title) == key }
        if (byKey.size == 1) return byKey[0]
        if (byKey.size > 1) {
            val ranked = byKey.map { it to qualityRank(it.title) }
            if (ranked.map { it.second }.distinct().size == byKey.size) {
                return ranked.maxBy { it.second }.first
            }
            val firstTitle = byKey[0].title
            if (byKey.map { it.title }.distinct().size == byKey.size &&
                byKey.drop(1).all { sameEpisodeVariant(firstTitle, it.title) }
            ) {
                return byKey.maxWith(compareBy<VodEpisode> { qualityRank(it.title) }.thenBy { if (it.title.endsWith("集")) 1 else 0 })
            }
        }
        return null
    }

    internal fun countUniqueEpisodes(episodes: List<VodEpisode>): Int {
        val seenKeys = LinkedHashMap<String, String>()
        var count = 0
        for (ep in episodes) {
            if (ep.playUrl.isBlank()) continue
            val key = episodeKey(ep.title).ifBlank { ep.playUrl }
            val existingTitle = seenKeys[key]
            if (existingTitle != null && sameEpisodeVariant(existingTitle, ep.title)) continue
            if (!seenKeys.containsKey(key)) seenKeys[key] = ep.title
            count++
        }
        return count
    }

    fun alternates(url: String, group: List<VodItem>, saved: List<VodItem> = emptyList()) =
        (group + saved).filterNot { it.detailUrl == url }.distinctBy { it.detailUrl }
            .map { it.copy(alternateSources = emptyList()) }

    fun latestHistory(history: List<VodWatchHistoryItem>, url: String, group: List<VodItem>): VodWatchHistoryItem? {
        val urls = group.mapTo(mutableSetOf(url)) { it.detailUrl }
        return history.asSequence().filter { it.detailUrl in urls }.maxByOrNull { it.updatedAt }
    }

    fun rangeLabel(total: Int, start: Int, end: Int, descending: Boolean): String =
        if (descending) "${total - start + 1}–${total - end + 1}" else "$start–$end"

    private val finished = Regex("完結|完结|已完播|全集|全\\s*\\d+\\s*[集話话]")
    fun cardRemark(item: VodItem): String {
        val text = if (item.alternateSources.isEmpty()) item.remark.trim() else {
            val labels = (listOf(item) + item.alternateSources).map { it.remark.trim() }
            labels.filter { "集" in it && "預告" !in it && "预告" !in it }
                .maxByOrNull { progress(it)?.takeIf { n -> n in 1..9999 } ?: 0 }
                ?.takeIf { (progress(it) ?: 0) in 1..9999 }
                ?: labels.firstOrNull { it.isNotBlank() }.orEmpty()
        }
        if (text.startsWith("更新更新至")) return text.removePrefix("更新")
        if (text.startsWith("上次") || text.startsWith("新集數")) return text
        val count = progress(text)?.takeIf { it in 1..9999 }
        return when {
            finished.containsMatchIn(text) && count != null -> "全" + count + "集 · 已完結"
            finished.containsMatchIn(text) -> "已完結"
            else -> text.ifBlank { item.regionTag }
        }
    }

    private val date = Regex("""(?<!\d)((?:19|20)\d{2})[-./年]?(\d{1,2})[-./月]?(\d{1,2})日?(?!\d)""")
    private val number = Regex("""\d+""")
    private val parts = Regex("""[上中下]$|[上中下](?=[集篇）)])|前篇|後篇|后篇|預告|预告|花絮|特別篇|特别篇|加更|番外|精華|精华""")

    fun dateKey(text: String): Int? {
        val (y, m, d) = date.find(text)?.destructured ?: return null
        if (m.toInt() !in 1..12 || d.toInt() !in 1..31) return null
        return y.toInt() * 10000 + m.toInt() * 100 + d.toInt()
    }

    private val episodeCount = Regex("""(?:更新至|更新到|全|第|EP)\s*0*(\d{1,5})\s*(?:集|期|話|话|$)""", RegexOption.IGNORE_CASE)
    fun progress(label: String): Int? = dateKey(label) ?: episodeCount.find(label)?.groupValues?.get(1)?.toIntOrNull()

    private val quality = Regex("""(?i)(?:2160|1440|1080|720|480|360)[pi]|(?<!\d)[48]k|uhd|fhd|hd|sd|藍光|蓝光|超清|高清""")
    private val season = Regex("""(?:s|第)(\d+)(?:e|季第?)(\d+)""")
    private val extra = Regex("""預告|预告|花絮|番外|特別篇|特别篇|加更|精華|精华|trailer|preview""", RegexOption.IGNORE_CASE)
    fun isExtra(title: String) = extra.containsMatchIn(title)
    private fun cleanEpisode(title: String): String {
        val raw = title.lowercase().filterNot { it.isWhitespace() }
        return quality.replace(raw, "").trim('(', ')', '[', ']', '【', '】', '-', '_').ifBlank { raw }
    }

    data class EpisodeOrder(val season: Int, val index: Int, val dated: Boolean)
    fun episodeOrder(title: String): EpisodeOrder? {
        val clean = cleanEpisode(title)
        dateKey(clean)?.let { return EpisodeOrder(0, it, true) }
        season.find(clean)?.let {
            return EpisodeOrder(it.groupValues[1].toIntOrNull() ?: return null,
                it.groupValues[2].toIntOrNull() ?: return null, false)
        }
        if (quality.matches(clean)) return null
        val index = number.find(clean)?.value?.toIntOrNull() ?: return null
        return EpisodeOrder(0, index, false)
    }

    fun gap(a: VodEpisode, b: VodEpisode): Boolean {
        val left = episodeOrder(a.title) ?: return false
        val right = episodeOrder(b.title) ?: return false
        return !left.dated && !right.dated && left.season == right.season &&
            kotlin.math.abs(right.index - left.index) > 1
    }

    private val episodeClassifier = Regex("""第|ep|集|期|話|话""", RegexOption.IGNORE_CASE)
    private val movieSingleLabels = Regex(
        """^(?:更新至?|正片|完整版|未刪減版?|未删减版?|搶先版?|抢先版?|cam|ts|tc|hd|bd|fhd|uhd|4k|1080[pi]?|720[pi]?|超清|藍光|蓝光|高清|中字|中文字幕|國語|国语|粵語|粤语|雙語|双语|原聲|原声|版)+$""",
        RegexOption.IGNORE_CASE,
    )
    private val movieCompactTrim = Regex("""[\s()\[\]【】·\-_]+""")
    private val movieLangTags = mapOf(
        "國語" to "guoyu", "国语" to "guoyu",
        "粵語" to "yueyu", "粤语" to "yueyu",
        "原聲" to "yuansheng", "原声" to "yuansheng",
    )

    internal fun isMovieSingleLabel(title: String): Boolean {
        val compact = title.lowercase().replace(movieCompactTrim, "")
        if (compact.isEmpty()) return false
        return movieSingleLabels.matches(compact)
    }

    private fun movieCanonicalKey(title: String): String {
        val lang = movieLangTags.entries.firstOrNull { title.contains(it.key) }?.value
        return if (lang != null) "__movie__:$lang" else "__movie__"
    }

    /**
     * 判斷同一線路內兩筆相同 episodeKey 的標題是否為同一集的不同寫法
     * （例如「第10集」與「第10期」、不同畫質標籤，或電影單集「正片」／「HD」／「HD中字」）。
     */
    internal fun sameEpisodeVariant(first: String, second: String): Boolean {
        if (isExtra(first) != isExtra(second)) return false
        if (isMovieSingleLabel(first) && isMovieSingleLabel(second)) {
            return movieCanonicalKey(first) == movieCanonicalKey(second)
        }
        val orderA = episodeOrder(first) ?: return false
        val orderB = episodeOrder(second) ?: return false
        if (orderA != orderB) return false
        val normA = episodeClassifier.replace(cleanEpisode(first), "")
        val normB = episodeClassifier.replace(cleanEpisode(second), "")
        return normA == normB
    }

    fun episodeKey(title: String): String {
        if (!isExtra(title) && isMovieSingleLabel(title)) {
            return movieCanonicalKey(title)
        }
        val clean = cleanEpisode(title)
        val day = dateKey(clean)
        val numbers = number.findAll(if (day == null) clean else date.replaceFirst(clean, ""))
            .joinToString(".") { it.value.trimStart('0').ifEmpty { "0" } }
        if (day == null && numbers.isEmpty()) return clean
        val suffix = parts.findAll(clean).joinToString { it.value }
        return "$day:$numbers:$suffix" + if (isExtra(clean)) ":extra" else ""
    }

    fun compatible(a: VodItem, b: VodItem): Boolean = conflict(a, b) == null

    // Called within a normalized title group. Keep distinct detail URLs as playable choices.
    internal fun conflict(a: VodItem, b: VodItem): String? {
        val yearA = a.year.toIntOrNull()?.takeIf { it in 1800..2199 }
        val yearB = b.year.toIntOrNull()?.takeIf { it in 1800..2199 }
        if (yearA != null && yearB != null) {
            val diff = kotlin.math.abs(yearA - yearB)
            // 跨站允許跨年檔期 1 年標註差異；同站或相差 2 年以上視為不同版本／重拍
            if (diff >= 2 || (diff == 1 && a.site == b.site)) return "year"
        }
        val left = country(a.regionTag)
        val right = country(b.regionTag)
        if (left != null && right != null && left != right) return "region"
        if (a.site != b.site) return null
        if (a.detailUrl == b.detailUrl) return "duplicate-url"
        if (yearA != null && yearA == yearB) return null
        if (a.posterUrl.isNotBlank() && a.posterUrl == b.posterUrl) return null
        val episode = progress(a.remark)
        if (episode != null && episode in 1..9999 && episode == progress(b.remark)) return null
        return "same-site-insufficient-evidence"
    }

    private val countries = Regex("台灣|韓國|日本|香港|大陸|美國")
    fun country(tag: String) = countries.find(
        tag.replace('臺','台').replace("台湾","台灣").replace("韩国","韓國")
            .replace("台劇", "台灣").replace("日劇", "日本").replace("韓劇", "韓國")
    )?.value
}

data class VodStats(
    val updated: Int? = null,
    val released: Int? = null,
    val views: Long? = null,
    val rating: Double? = null,
)

enum class VodSort(val label: String) {
    UPDATED("最近更新"), RELEASED("最新上映"), VIEWS("熱門排行"), RATING("評分最高"), ORIGINAL("來源順序");

    fun sort(items: List<VodItem>): List<VodItem> = when (this) {
        UPDATED -> items.sortedByDescending { it.stats.updated ?: VodRules.dateKey(it.remark) }
        RELEASED -> items.sortedWith(
            compareByDescending<VodItem> { it.stats.released ?: it.year.toIntOrNull()?.times(10000) }
                .thenByDescending { it.stats.updated ?: VodRules.dateKey(it.remark) }
        )
        VIEWS -> items.sortedByDescending { it.stats.views }
        RATING -> items.sortedByDescending { it.stats.rating }
        ORIGINAL -> items
    }
}

/** A retry budget belongs to one playback request, including its reprepare. */
class BufferGuard {
    enum class Action { WAIT, RETRY, FALLBACK }
    private var since: Long? = null
    private var retried = false
    private var stableSince: Long? = null
    private var previousMs: Long? = null

    fun observe(nowMs: Long, positionMs: Long, active: Boolean, buffering: Boolean): Action {
        val previous = previousMs
        previousMs = if (active) positionMs else null
        val progressing = active && previous != null && positionMs > previous
        if (progressing && !buffering) {
            val start = stableSince ?: nowMs.also { stableSince = it }
            if (nowMs - start >= 60_000L) retried = false
        } else stableSince = null
        return sample(nowMs, active && (buffering || previous == positionMs))
    }

    fun sample(nowMs: Long, buffering: Boolean): Action {
        if (!buffering) {
            since = null
            return Action.WAIT
        }
        val start = since ?: nowMs.also { since = it }
        if (nowMs - start < 10_000L) return Action.WAIT
        since = null
        return requestRetry()
    }

    fun interrupt() {
        since = null
        previousMs = null
        stableSince = null
    }

    fun requestRetry(): Action {
        interrupt()
        if (retried) return Action.FALLBACK
        retried = true
        return Action.RETRY
    }
}
