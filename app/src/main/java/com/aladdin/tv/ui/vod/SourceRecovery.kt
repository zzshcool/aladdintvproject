package com.aladdin.tv.ui.vod

import com.aladdin.tv.vod.model.VodPlaySource

/** An explicit selection starts a new round. Automatic switches only consume it. */
internal class SourceRecovery {
    private data class Route(val page: String, val sid: String, val stream: String)
    private fun VodPlaySource.route() = Route(playUrl, cookieSid, directStreamUrl)

    var sources: List<VodPlaySource> = emptyList()
        private set
    var index = 0
        private set
    var exhausted = false
        private set
    private val tried = mutableSetOf<Route>()
    private var generation = 0L
    private data class Line(val site: String, val label: String, val sid: String)
    private val results = LinkedHashMap<Line, ArrayDeque<Boolean>>()
    private var site = ""
    private var outcome: Boolean? = null
    private fun VodPlaySource.line() = Line(site, label, cookieSid)

    fun record(success: Boolean) {
        if (exhausted || outcome == success) return
        val key = sources.getOrNull(index)?.line() ?: return
        val history = results.getOrPut(key) { ArrayDeque() }
        if (results.size > 128) results.remove(results.keys.first())
        // A stall after startup replaces that attempt's success, not a second sample.
        if (outcome != null && history.isNotEmpty()) history.removeLast()
        history.addLast(success)
        if (history.size > 12) history.removeFirst()
        outcome = success
    }

    private fun score(source: VodPlaySource): Double {
        val history = results[source.line()] ?: return 0.5
        return (1.0 + history.count { it }) / (2 + history.size)
    }

    fun start(list: List<VodPlaySource>, selected: Int, siteId: String = "") {
        require(selected in list.indices)
        site = siteId
        sources = list.toList()
        select(selected, automatic = false)
    }

    fun select(selected: Int, automatic: Boolean) {
        val route = sources[selected].route()
        if (!automatic) tried.clear()
        tried.add(route)
        index = selected
        outcome = null
        exhausted = false
    }

    fun nextIndex(): Int? = sources.indices.asSequence()
        .filter { sources[it].route() !in tried }
        .maxByOrNull { score(sources[it]) }

    fun shouldTryWeb(stalled: Boolean, alreadyTriedWeb: Boolean): Boolean =
        !exhausted && !alreadyTriedWeb && (!stalled || nextIndex() == null)

    fun fail() {
        exhausted = true
        invalidate()
    }

    fun invalidate() { generation++ }

    fun beginAttempt(): Long {
        invalidate()
        return generation
    }

    fun accepts(attempt: Long) = generation == attempt && !exhausted

    fun resumePosition(observed: Int, saved: Int): Int =
        if (observed > 0) observed else saved.coerceAtLeast(0)
}
