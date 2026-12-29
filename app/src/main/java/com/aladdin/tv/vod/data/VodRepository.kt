package com.aladdin.tv.vod.data

import com.aladdin.tv.vod.model.VodSort
import com.aladdin.tv.vod.model.VodRules
import android.content.Context
import com.aladdin.tv.vod.model.VodCacheProfile
import com.aladdin.tv.vod.model.VodCacheTtlMode
import com.aladdin.tv.vod.model.VodCatalogPage
import com.aladdin.tv.vod.model.VodCategory
import com.aladdin.tv.vod.model.VodDetail
import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.VodFavoriteItem
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodPlaySource
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.model.VodSourceLine
import com.aladdin.tv.vod.model.VodThemeMode
import com.aladdin.tv.vod.model.VodTitle
import com.aladdin.tv.vod.model.VodUiMode
import com.aladdin.tv.vod.model.VodWatchHistoryItem
import com.aladdin.tv.vod.network.VodHttpClient
import com.aladdin.tv.vod.parser.MacCmsApiParser
import com.aladdin.tv.vod.parser.SitePageResult
import com.aladdin.tv.vod.parser.VodSiteParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class VodCachedCatalogSnapshot(
    val page: VodCatalogPage,
    val needsRevalidate: Boolean,
    val preparedItems: List<VodItem>? = null,
    val version: Long = 0L,
)

class VodRepository(
    context: Context,
    private val httpClient: VodHttpClient,
) {
    companion object {
        private const val MERGE_TAG = "VodMerge"
        private const val PREFS_NAME = "aladdin_vod_prefs"
        private const val THEME_MODE_KEY = "theme_mode_v1"
        private const val CACHE_PROFILE_KEY = "cache_profile_v1"
        private const val CACHE_TTL_KEY = "cache_ttl_mode_v1"
        private const val MAX_MEMORY_CATALOG_ENTRIES = 100
        // 單次分類／搜尋併發站點上限，避免 20 站同時發請求壓垮低階 TV Box
        private const val MAX_ACTIVE_SITES_PER_CATEGORY = 8
        private const val MAX_ACTIVE_SITES_PER_SEARCH = 10
        private const val MAX_CONCURRENT_URLS = 8
        private const val MIN_HEALTHY_SITES_BEFORE_FAILOVER = 6
        private const val INCOMPLETE_RETRY_COOLDOWN_MS = 15_000L

        fun readSavedThemeMode(context: Context): VodThemeMode {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return VodThemeMode.fromId(prefs.getString(THEME_MODE_KEY, VodThemeMode.DARK.id))
        }
    }

    private data class MemoryCatalogEntry(
        val page: VodCatalogPage,
        val cachedAtMs: Long,
        val incomplete: Boolean = false,
        val version: Long = 0L,
        val preparedBySort: ConcurrentHashMap<VodSort, List<VodItem>> = ConcurrentHashMap(),
    )

    private data class CachedPlaySources(
        val sources: List<VodPlaySource>,
        val cachedAtMs: Long,
    )

    val healthMonitor = VodSiteHealthMonitor(context)

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val userDataLock = Any()
    private var favoritesCache: List<VodFavoriteItem>? = null
    private var watchHistoryCache: List<VodWatchHistoryItem>? = null
    private val catalogCacheLock = Any()
    private val catalogMemoryCache = ConcurrentHashMap<String, MemoryCatalogEntry>()
    private val cacheGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val entryVersionSeq = java.util.concurrent.atomic.AtomicLong(0L)
    private val dynamicPlaySourceCache = ConcurrentHashMap<String, CachedPlaySources>()
    private val dynamicSourceTtlMs = TimeUnit.MINUTES.toMillis(15)
    private val historyKey = "watch_history_v1"
    private val favoritesKey = "favorites_v1"
    private val searchHistoryKey = "search_history_v1"
    private val uiModeKey = "ui_mode_v1"
    private val themeModeKey = THEME_MODE_KEY
    var sortMode: VodSort
        get() = VodSort.entries.find { it.name == prefs.getString("catalog_sort", null) } ?: VodSort.RELEASED
        set(value) { prefs.edit().putString("catalog_sort", value.name).apply() }

    fun enabledSites(): List<VodSite> {
        val excluded = prefs.getStringSet("excluded_sites", emptySet()).orEmpty()
        return VodSite.entries.filterNot { it.id in excluded }
    }

    fun setEnabledSites(sites: List<VodSite>) {
        require(sites.isNotEmpty())
        prefs.edit().putStringSet("excluded_sites", (VodSite.entries - sites.toSet()).map { it.id }.toSet()).apply()
        synchronized(catalogCacheLock) {
            cacheGeneration.incrementAndGet()
            catalogMemoryCache.clear()
        }
    }

    fun getCacheProfile(): VodCacheProfile =
        VodCacheProfile.fromId(prefs.getString(CACHE_PROFILE_KEY, VodCacheProfile.STANDARD.id))

    fun setCacheProfile(profile: VodCacheProfile) {
        prefs.edit().putString(CACHE_PROFILE_KEY, profile.id).apply()
    }

    fun getCacheTtlMode(): VodCacheTtlMode =
        VodCacheTtlMode.fromId(prefs.getString(CACHE_TTL_KEY, VodCacheTtlMode.STANDARD.id))

    fun setCacheTtlMode(mode: VodCacheTtlMode) {
        prefs.edit().putString(CACHE_TTL_KEY, mode.id).apply()
    }

    private fun catalogFreshMs(): Long = getCacheTtlMode().ttlMs

    private data class CategoryPlan(
        val primarySites: List<VodSite>,
        val backupSites: List<VodSite>,
        val primaryJobs: List<Pair<VodSite, String>>,
    )

    private fun planCategorySiteJobs(
        category: VodCategory,
        siteFilter: VodSite?,
        yearFilter: String?,
    ): CategoryPlan {
        val supported = if (siteFilter != null) {
            listOf(siteFilter)
        } else {
            enabledSites().filter { VodSiteParser.categoryUrls(it, category, yearFilter).isNotEmpty() }
        }
        if (supported.isEmpty()) return CategoryPlan(emptyList(), emptyList(), emptyList())
        val (primary, backup) = selectActiveSites(
            candidates = supported,
            maxCount = MAX_ACTIVE_SITES_PER_CATEGORY,
            forceAll = siteFilter != null,
        )
        val jobs = primary.flatMap { site ->
            VodSiteParser.categoryUrls(site, category, yearFilter).map { url -> site to url }
        }
        return CategoryPlan(primary, backup, jobs)
    }
    private val maxHistoryCount = 100
    private val maxFavoritesCount = 300
    private val maxSearchHistoryCount = 10

    fun clearMemoryCache() {
        synchronized(catalogCacheLock) {
            cacheGeneration.incrementAndGet()
            catalogMemoryCache.clear()
        }
        dynamicPlaySourceCache.clear()
    }

    /**
     * 優先從記憶體或磁碟快取立即組出分類清單（不發送網路請求），
     * 讓開啟 App 與切換分類時可秒開畫面，再依 needsRevalidate 決定是否於背景靜默更新。
     */
    suspend fun loadCachedCategorySnapshot(
        category: VodCategory,
        siteFilter: VodSite?,
        yearFilter: String? = null,
    ): VodCachedCatalogSnapshot? = withContext(Dispatchers.IO) {
        val cacheKey = buildCatalogCacheKey(category, siteFilter, yearFilter)
        val genAtStart = cacheGeneration.get()
        val mem = catalogMemoryCache[cacheKey]
        if (mem != null && mem.page.items.isNotEmpty()) {
            val age = System.currentTimeMillis() - mem.cachedAtMs
            val shouldRetryIncomplete = mem.incomplete &&
                age >= INCOMPLETE_RETRY_COOLDOWN_MS &&
                healthMonitor.isDeviceOnline()
            return@withContext VodCachedCatalogSnapshot(
                page = mem.page,
                needsRevalidate = shouldRetryIncomplete || age >= catalogFreshMs(),
                preparedItems = mem.preparedBySort[sortMode],
                version = mem.version,
            )
        }

        val siteJobs = planCategorySiteJobs(category, siteFilter, yearFilter).primaryJobs
        if (siteJobs.isEmpty()) return@withContext null

        val orderMap = buildSiteOrderMap(siteJobs)
        var anyMissingOrStale = false
        val loadedEntries = coroutineScope {
            siteJobs.map { (site, url) ->
                async(Dispatchers.IO) {
                    val cached = httpClient.readCachedHtml(url)
                    if (cached == null) {
                        return@async null to (!healthMonitor.isInCooldown(site))
                    }
                    val stale = !cached.isFresh && !healthMonitor.isInCooldown(site)
                    val parsedRaw = runCatching {
                        VodSiteParser.parseCatalog(site, cached.html, url)
                    }.getOrNull() ?: return@async null to stale
                    val parsed = applyClientSideYearFilter(site, parsedRaw, yearFilter, category)
                    Triple(site, parsed, null as IOException?) to stale
                }
            }.awaitAll()
        }
        val results = ArrayList<Triple<VodSite, SitePageResult, IOException?>>(loadedEntries.size)
        for ((entry, missingOrStale) in loadedEntries) {
            if (missingOrStale) anyMissingOrStale = true
            if (entry != null) results.add(entry)
        }

        if (results.isEmpty()) return@withContext null
        val page = catalogMerger.buildCatalogPage(results, orderMap, deduplicateTitles = siteFilter == null)
        if (page.items.isEmpty()) return@withContext null

        val version = putCatalogMemoryCache(
            cacheKey,
            page,
            incomplete = anyMissingOrStale,
            expectedGeneration = genAtStart,
            isWarmup = true,
        ) ?: 0L
        VodCachedCatalogSnapshot(
            page = page,
            needsRevalidate = anyMissingOrStale,
            preparedItems = null,
            version = version,
        )
    }

    suspend fun loadCategory(
        category: VodCategory,
        siteFilter: VodSite?,
        yearFilter: String? = null,
        forceRefresh: Boolean = false,
        onPartialResult: (suspend (VodCatalogPage) -> Unit)? = null,
    ): VodCatalogPage = withContext(Dispatchers.IO) {
        val genAtStart = cacheGeneration.get()
        if (forceRefresh && siteFilter == null) {
            healthMonitor.clearCooldowns()
        }
        val plan = planCategorySiteJobs(category, siteFilter, yearFilter)
        val primarySites = plan.primarySites
        val backupSites = plan.backupSites
        val primaryJobs = plan.primaryJobs
        if (primaryJobs.isEmpty()) {
            return@withContext VodCatalogPage(items = emptyList())
        }

        var page = fetchMultipleSites(
            siteUrls = primaryJobs,
            isSearch = false,
            forceRefresh = forceRefresh,
            deduplicateTitles = siteFilter == null,
            clientSideYearFilter = yearFilter,
            categoryFilter = category,
            onPartialResult = onPartialResult,
        )

        // 主力站點部分失效且仍有備援站時，自動從備援池遞補一輪維持片源穩定
        val succeededPrimaryCount = primarySites.size - page.failedSites.distinct().size
        if (siteFilter == null &&
            page.failedSites.isNotEmpty() &&
            succeededPrimaryCount < MIN_HEALTHY_SITES_BEFORE_FAILOVER &&
            backupSites.isNotEmpty()
        ) {
            val needCount = (MAX_ACTIVE_SITES_PER_CATEGORY - succeededPrimaryCount).coerceAtLeast(1)
            val failoverSites = backupSites.take(needCount)
            val failoverJobs = failoverSites.flatMap { site ->
                VodSiteParser.categoryUrls(site, category, yearFilter).map { url -> site to url }
            }
            if (failoverJobs.isNotEmpty()) {
                val extra = fetchMultipleSites(
                    siteUrls = failoverJobs,
                    isSearch = false,
                    forceRefresh = forceRefresh,
                    deduplicateTitles = true,
                    clientSideYearFilter = yearFilter,
                    categoryFilter = category,
                    onPartialResult = null,
                )
                if (extra.items.isNotEmpty()) {
                    val merged = catalogMerger.mergePages(page.items, extra.items, combine = true)
                    page = VodCatalogPage(
                        items = merged,
                        nextPageUrls = (page.nextPageUrls + extra.nextPageUrls).distinct(),
                        failedSites = (page.failedSites + extra.failedSites).distinct(),
                    )
                }
            }
        }

        if (page.items.isNotEmpty()) {
            putCatalogMemoryCache(
                buildCatalogCacheKey(category, siteFilter, yearFilter),
                page,
                incomplete = page.failedSites.isNotEmpty(),
                expectedGeneration = genAtStart,
                isWarmup = false,
            )
        }
        page
    }

    /**
     * 開啟 App 後低優先權背景預抓所有主分類至快取：
     * - 限流同時最多 3 條連線，避免佔滿 TV Box 頻寬與記憶體
     * - 前景瀏覽載入或進入播放頁時自動暫停讓出資源
     * - 已新鮮快取或熔斷冷卻中的站點直接跳過，零重複請求
     */
    suspend fun warmupAllCategories(
        shouldPause: () -> Boolean,
        prefetchPosterToDisk: ((url: String, referer: String) -> Unit)? = null,
        onYearObserved: ((Int) -> Unit)? = null,
        onProgress: ((done: Int, total: Int, categoryLabel: String) -> Unit)? = null,
    ) = withContext(Dispatchers.IO) {
        val categories = prioritizedWarmupCategories()
        val total = categories.size
        val semaphore = Semaphore(3)
        val posterQueue = mutableListOf<VodItem>()

        categories.forEachIndexed { idx, category ->
            while (shouldPause() || !healthMonitor.isDeviceOnline()) {
                delay(500)
            }
            val genAtCategoryStart = cacheGeneration.get()
            val siteJobs = planCategorySiteJobs(category, null, null).primaryJobs

            if (siteJobs.isNotEmpty()) {
                val resultsBag = java.util.Collections.synchronizedList(
                    ArrayList<Triple<VodSite, SitePageResult, IOException?>>(siteJobs.size)
                )
                var anyMissingOrStale = false
                val staleLock = Any()

                coroutineScope {
                    for ((site, url) in siteJobs) {
                        if (httpClient.isCacheFresh(url)) {
                            launch {
                                val cached = httpClient.readCachedHtml(url) ?: return@launch
                                val parsedRaw = runCatching {
                                    VodSiteParser.parseCatalog(site, cached.html, url)
                                }.getOrNull() ?: return@launch
                                val parsed = applyClientSideYearFilter(site, parsedRaw, null, category)
                                if (parsed.items.isNotEmpty()) {
                                    resultsBag.add(Triple(site, parsed, null))
                                }
                            }
                            continue
                        }
                        launch {
                            while (shouldPause() || !healthMonitor.isDeviceOnline()) {
                                delay(500)
                            }
                            semaphore.withPermit {
                                while (shouldPause() || !healthMonitor.isDeviceOnline()) {
                                    delay(500)
                                }
                                val startNs = System.nanoTime()
                                try {
                                    val fetched = httpClient.fetchHtmlWithMetaCancellable(
                                        urlString = url,
                                        forceRefresh = false,
                                        fallbackToStaleOnError = false,
                                        autoCache = false,
                                    )
                                    val parsedRaw = VodSiteParser.parseCatalog(site, fetched.html, url)
                                    val parsed = applyClientSideYearFilter(site, parsedRaw, null, category)
                                    if (!fetched.fromCache) {
                                        observeFavorites(parsedRaw.items)
                                        if (parsedRaw.items.isNotEmpty()) {
                                            httpClient.saveCachedHtml(url, fetched.html)
                                        }
                                        healthMonitor.recordCatalogResult(
                                            site = site,
                                            url = url,
                                            html = fetched.html,
                                            parsedItemCount = parsedRaw.items.size,
                                            latencyMs = fetched.latencyMs,
                                            strictEmptyCheck = true,
                                        )
                                    }
                                    if (parsed.items.isNotEmpty()) {
                                        resultsBag.add(Triple(site, parsed, null))
                                    } else {
                                        synchronized(staleLock) { anyMissingOrStale = true }
                                    }
                                } catch (error: IOException) {
                                    val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
                                        .coerceAtLeast(1L)
                                    healthMonitor.recordFetchFailure(site, url, error, latencyMs)
                                    synchronized(staleLock) { anyMissingOrStale = true }
                                }
                            }
                        }
                    }
                }
                // 直接使用本輪解析結果建頁，避免重複讀檔解析或把過期記憶體快取延壽寫回
                if (resultsBag.isNotEmpty()) {
                    val orderMap = buildSiteOrderMap(siteJobs)
                    val builtPage = catalogMerger.buildCatalogPage(
                        resultsBag.toList(),
                        orderMap,
                        deduplicateTitles = true,
                    )
                    if (builtPage.items.isNotEmpty()) {
                        val activeSort = sortMode
                        val sorted = activeSort.sort(builtPage.items)
                        val writtenVersion = putCatalogMemoryCache(
                            buildCatalogCacheKey(category, null, null),
                            builtPage,
                            incomplete = anyMissingOrStale,
                            expectedGeneration = genAtCategoryStart,
                            isWarmup = true,
                        )
                        if (writtenVersion != null) {
                            putPreparedCatalog(category, null, null, activeSort, sorted, expectedVersion = writtenVersion)
                        }
                        if (onYearObserved != null) {
                            val maxYr = builtPage.items.mapNotNull { it.year.toIntOrNull() }.maxOrNull()
                            if (maxYr != null) {
                                withContext(Dispatchers.Main) {
                                    onYearObserved(maxYr)
                                }
                            }
                        }
                        if (prefetchPosterToDisk != null) {
                            posterQueue.addAll(sorted.take(8).filter { it.posterUrl.isNotBlank() })
                        }
                    }
                }
            }

            if (onProgress != null) {
                withContext(Dispatchers.Main) {
                    onProgress(idx + 1, total, category.label)
                }
            }
        }
        healthMonitor.flushToDisk()
        // 固定 3 個工作協程循序消化海報佇列，每次執行 IO 前重新檢查暫停狀態（播放／載入優先）
        if (prefetchPosterToDisk != null && posterQueue.isNotEmpty()) {
            val uniquePosters = posterQueue.distinctBy { it.posterUrl }
            val posterChannel = Channel<VodItem>(capacity = Channel.UNLIMITED)
            uniquePosters.forEach { posterChannel.trySend(it) }
            posterChannel.close()
            coroutineScope {
                repeat(3) {
                    launch {
                        for (item in posterChannel) {
                            while (shouldPause() || !healthMonitor.isDeviceOnline()) {
                                delay(350)
                            }
                            prefetchPosterToDisk(item.posterUrl, item.site.baseUrl + "/")
                        }
                    }
                }
            }
        }
    }

    /**
     * 主動全站健康與 HTML 改版檢測：繞過快取與熔斷，對 8 個站點即時探測連線、HTTP 狀態與解析筆數。
     */
    suspend fun runFullSiteHealthCheck(
        onSiteChecked: ((VodSiteHealthRecord) -> Unit)? = null,
    ): List<VodSiteHealthRecord> = withContext(Dispatchers.IO) {
        healthMonitor.clearCooldowns()
        coroutineScope {
            for (site in VodSite.entries) {
                launch {
                    val probeUrl = pickProbeUrl(site) ?: return@launch
                    val startNs = System.nanoTime()
                    try {
                        val fetched = httpClient.fetchHtmlWithMeta(
                            urlString = probeUrl,
                            forceRefresh = true,
                            fallbackToStaleOnError = false,
                            autoCache = false,
                        )
                        val parsed = VodSiteParser.parseCatalog(site, fetched.html, probeUrl)
                        if (parsed.items.isNotEmpty()) {
                            httpClient.saveCachedHtml(probeUrl, fetched.html)
                        }
                        healthMonitor.recordCatalogResult(
                            site = site,
                            url = probeUrl,
                            html = fetched.html,
                            parsedItemCount = parsed.items.size,
                            latencyMs = fetched.latencyMs,
                            strictEmptyCheck = true,
                        )
                    } catch (error: IOException) {
                        val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs)
                            .coerceAtLeast(1L)
                        healthMonitor.recordFetchFailure(site, probeUrl, error, latencyMs)
                    }
                    if (onSiteChecked != null) {
                        val record = healthMonitor.getRecord(site)
                        withContext(Dispatchers.Main) {
                            onSiteChecked(record)
                        }
                    }
                }
            }
        }
        healthMonitor.getAllRecords()
    }

    private fun pickProbeUrl(site: VodSite): String? {
        VodSiteParser.categoryUrl(site, VodCategory.TW_DRAMA, null)?.let { return it }
        for (cat in VodCategory.entries) {
            VodSiteParser.categoryUrl(site, cat, null)?.let { return it }
        }
        return null
    }

    private fun prioritizedWarmupCategories(): List<VodCategory> {
        val priority = listOf(
            VodCategory.TW_DRAMA,
            VodCategory.ALL_MOVIE,
            VodCategory.TW_VARIETY,
            VodCategory.JP_ANIME,
            VodCategory.KR_DRAMA,
            VodCategory.JP_DRAMA,
            VodCategory.ALL_VARIETY,
            VodCategory.ALL_ANIME,
        )
        return (priority + VodCategory.entries).distinct()
    }

    private fun buildCatalogCacheKey(category: VodCategory, siteFilter: VodSite?, yearFilter: String?): String =
        "${category.id}|${siteFilter?.id ?: "all"}|${yearFilter ?: "all"}"

    private fun putCatalogMemoryCache(
        key: String,
        page: VodCatalogPage,
        incomplete: Boolean = false,
        expectedGeneration: Long = cacheGeneration.get(),
        isWarmup: Boolean = false,
    ): Long? = synchronized(catalogCacheLock) {
        if (cacheGeneration.get() != expectedGeneration) return@synchronized null
        val now = System.currentTimeMillis()
        val existing = catalogMemoryCache[key]
        // 背景預熱或舊磁碟快照不得覆蓋較新且完整的前景結果
        if (isWarmup && existing != null && !existing.incomplete && (now - existing.cachedAtMs) < catalogFreshMs()) {
            return@synchronized null
        }
        if (catalogMemoryCache.size >= MAX_MEMORY_CATALOG_ENTRIES && !catalogMemoryCache.containsKey(key)) {
            val oldestKey = catalogMemoryCache.entries.minByOrNull { it.value.cachedAtMs }?.key
            if (oldestKey != null) catalogMemoryCache.remove(oldestKey)
        }
        val version = entryVersionSeq.incrementAndGet()
        catalogMemoryCache[key] = MemoryCatalogEntry(
            page = page,
            cachedAtMs = now,
            incomplete = incomplete,
            version = version,
        )
        version
    }

    fun getCatalogCacheVersion(category: VodCategory, siteFilter: VodSite?, yearFilter: String?): Long =
        synchronized(catalogCacheLock) {
            catalogMemoryCache[buildCatalogCacheKey(category, siteFilter, yearFilter)]?.version ?: 0L
        }

    fun hasIncompleteCategoryCache(category: VodCategory, siteFilter: VodSite?, yearFilter: String?): Boolean {
        val entry = catalogMemoryCache[buildCatalogCacheKey(category, siteFilter, yearFilter)] ?: return false
        return entry.incomplete
    }

    fun putPreparedCatalog(
        category: VodCategory,
        siteFilter: VodSite?,
        yearFilter: String?,
        sort: VodSort,
        items: List<VodItem>,
        expectedVersion: Long? = null,
    ) {
        val key = buildCatalogCacheKey(category, siteFilter, yearFilter)
        synchronized(catalogCacheLock) {
            val entry = catalogMemoryCache[key] ?: return
            if (expectedVersion != null && entry.version != expectedVersion) return
            entry.preparedBySort[sort] = items
        }
    }

    private fun selectActiveSites(
        candidates: List<VodSite>,
        maxCount: Int,
        forceAll: Boolean = false,
    ): Pair<List<VodSite>, List<VodSite>> {
        if (forceAll) return candidates to emptyList()
        val healthyOrUnknown = candidates.filterNot { healthMonitor.isInCooldown(it) }
        val pool = healthyOrUnknown.ifEmpty { candidates }
        // 排序前先快照健康紀錄，避免併發探測修改 ConcurrentHashMap 觸發 TimSort 契約例外
        val records = pool.associateWith { healthMonitor.getRecord(it) }
        val ranked = pool.sortedWith(
            compareBy<VodSite> {
                when (records[it]?.status) {
                    VodSiteHealthStatus.HEALTHY -> 0
                    VodSiteHealthStatus.UNKNOWN -> 1
                    else -> 2
                }
            }.thenBy {
                val rec = records[it]
                if (rec != null && rec.status == VodSiteHealthStatus.HEALTHY && rec.latencyMs > 0) rec.latencyMs else Long.MAX_VALUE
            }
        )
        return if (ranked.size <= maxCount) ranked to emptyList()
        else ranked.take(maxCount) to ranked.drop(maxCount)
    }

    private fun applyClientSideYearFilter(
        site: VodSite,
        parsedRaw: SitePageResult,
        yearFilter: String?,
        category: VodCategory? = null,
    ): SitePageResult {
        var items = parsedRaw.items
        val categoryRegion = when (category) {
            VodCategory.TW_DRAMA, VodCategory.TW_MOVIE, VodCategory.TW_VARIETY -> "台灣"
            VodCategory.KR_DRAMA, VodCategory.KR_VARIETY -> "韓國"
            VodCategory.JP_DRAMA, VodCategory.JP_VARIETY, VodCategory.JP_ANIME -> "日本"
            else -> null
        }
        if (site.isMacCmsApi && category != null) {
            items = items.filter { MacCmsApiParser.matchesCategoryArea(category, it.regionTag) }
        }
        // 上游資源站（含 MacCMS API 與愛劇迷等網頁站）常將台／韓／日專屬分類內的作品誤標為「大陸」，
        // 於單一地區分類內統一對齊分類地區，避免與其他站點觸發 region 衝突導致同名／同海報分裂；
        // 綜合與多地區分類（categoryRegion == null）維持嚴格地區衝突檢查。
        if (categoryRegion != null) {
            items = items.map { item ->
                if (VodRules.country(item.regionTag) != categoryRegion) item.copy(regionTag = categoryRegion) else item
            }
        }
        if (!yearFilter.isNullOrBlank()) {
            items = if (site == VodSite.DRAMASQ_IO || site == VodSite.DRAMAQ_XYZ || site.isMacCmsApi) {
                items.filter { it.year == yearFilter }
            } else {
                items.filter { it.year.isBlank() || it.year == yearFilter }
                    .map { if (it.year.isBlank()) it.copy(year = yearFilter) else it }
            }
        }
        return if (items === parsedRaw.items) parsedRaw else parsedRaw.copy(items = items)
    }

    suspend fun loadMore(
        nextPageUrls: List<Pair<VodSite, String>>,
        isSearch: Boolean = false,
        deduplicateTitles: Boolean = false,
        yearFilter: String? = null,
        categoryFilter: VodCategory? = null,
        searchKeyword: String? = null,
    ): VodCatalogPage = withContext(Dispatchers.IO) {
        if (nextPageUrls.isEmpty()) return@withContext VodCatalogPage(items = emptyList())
        fetchMultipleSites(
            siteUrls = nextPageUrls,
            retainFailedCursors = true,
            isSearch = isSearch,
            forceRefresh = false,
            deduplicateTitles = deduplicateTitles,
            clientSideYearFilter = yearFilter,
            categoryFilter = if (isSearch) null else categoryFilter,
            searchKeyword = if (isSearch) searchKeyword else null,
            onPartialResult = null,
        )
    }

    suspend fun search(
        keyword: String,
        siteFilter: VodSite?,
        forceRefresh: Boolean = false,
        onPartialResult: (suspend (VodCatalogPage) -> Unit)? = null,
    ): VodCatalogPage = withContext(Dispatchers.IO) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return@withContext VodCatalogPage(items = emptyList())

        val (primarySites, backupSites) = if (siteFilter != null) {
            listOf(siteFilter) to emptyList()
        } else {
            val searchable = enabledSites().filter { it.supportsSearch && VodSiteParser.searchUrl(it, trimmed) != null }
            // 搜尋主力池優先保留健康且具直連 m3u8 的 MacCMS API 站，減少落回慢速網頁站
            val (rankedAll, _) = selectActiveSites(searchable, searchable.size)
            val prioritized = rankedAll.sortedBy { site ->
                val cooldown = if (healthMonitor.isInCooldown(site)) 2 else 0
                val apiBonus = if (site.isMacCmsApi) 0 else 1
                cooldown + apiBonus
            }
            if (prioritized.size <= MAX_ACTIVE_SITES_PER_SEARCH) prioritized to emptyList()
            else prioritized.take(MAX_ACTIVE_SITES_PER_SEARCH) to prioritized.drop(MAX_ACTIVE_SITES_PER_SEARCH)
        }
        val siteJobs = primarySites.mapNotNull { site ->
            val url = VodSiteParser.searchUrl(site, trimmed) ?: return@mapNotNull null
            site to url
        }
        if (siteJobs.isEmpty()) return@withContext VodCatalogPage(items = emptyList())
        var page = fetchMultipleSites(
            siteUrls = siteJobs,
            isSearch = true,
            forceRefresh = forceRefresh,
            deduplicateTitles = siteFilter == null,
            clientSideYearFilter = null,
            searchKeyword = trimmed,
            onPartialResult = onPartialResult,
        )
        // 首批 10 站搜尋無結果或命中過少（< 3 部）時，自動補查備援池找回其餘片源並合併
        if (siteFilter == null && page.items.size < 3 && backupSites.isNotEmpty()) {
            val backupJobs = backupSites.mapNotNull { site ->
                val url = VodSiteParser.searchUrl(site, trimmed) ?: return@mapNotNull null
                site to url
            }
            if (backupJobs.isNotEmpty()) {
                val primaryItems = page.items
                val primaryNextPages = page.nextPageUrls
                val primaryFailedSites = page.failedSites
                // 備援站分批回傳時先與主站結果合併，避免主站原有卡片短暫消失或焦點跳動
                val backupPartial: (suspend (VodCatalogPage) -> Unit)? = if (onPartialResult == null) {
                    null
                } else {
                    { backupSnap ->
                        val mergedItems = if (primaryItems.isEmpty()) {
                            backupSnap.items
                        } else {
                            catalogMerger.mergePages(primaryItems, backupSnap.items, combine = true)
                        }
                        onPartialResult(
                            backupSnap.copy(
                                items = mergedItems,
                                nextPageUrls = (primaryNextPages + backupSnap.nextPageUrls).distinct(),
                                failedSites = (primaryFailedSites + backupSnap.failedSites).distinct(),
                            )
                        )
                    }
                }
                val extra = fetchMultipleSites(
                    siteUrls = backupJobs,
                    isSearch = true,
                    forceRefresh = forceRefresh,
                    deduplicateTitles = true,
                    clientSideYearFilter = null,
                    searchKeyword = trimmed,
                    onPartialResult = backupPartial,
                )
                page = VodCatalogPage(
                    items = if (primaryItems.isEmpty()) extra.items
                    else catalogMerger.mergePages(primaryItems, extra.items, combine = true),
                    nextPageUrls = (primaryNextPages + extra.nextPageUrls).distinct(),
                    failedSites = (primaryFailedSites + extra.failedSites).distinct(),
                )
            }
        }
        page
    }

    internal fun rankSourceLines(site: VodSite, lines: List<VodSourceLine>): List<VodSourceLine> {
        if (lines.size <= 1) return lines
        return lines.withIndex()
            .sortedWith(
                compareBy<IndexedValue<VodSourceLine>> { (_, line) ->
                    val score = healthMonitor.lineScoreAdjustment(site, line.name)
                    val isDirectM3u8 = site.isMacCmsApi &&
                        line.episodes.any { it.playUrl.contains(".m3u8", ignoreCase = true) }
                    // 直連 .m3u8 預設優先，但若實測連續失敗（評分 <= -50）則降權至其他可用線路之後
                    when {
                        score <= -50 -> 2
                        isDirectM3u8 -> 0
                        else -> 1
                    }
                }.thenByDescending { (_, line) ->
                    healthMonitor.lineScoreAdjustment(site, line.name)
                }.thenBy { (_, line) ->
                    VodSiteParser.sourceLinePriority(line.name)
                }.thenBy { it.index }
            )
            .map { it.value }
    }

    suspend fun loadCachedDetailSnapshot(item: VodItem): Pair<VodDetail, Boolean>? = withContext(Dispatchers.IO) {
        val cached = httpClient.readCachedHtml(item.detailUrl) ?: return@withContext null
        val parsed = runCatching { VodSiteParser.parseDetail(item.site, cached.html, item) }.getOrNull()
            ?: return@withContext null
        if (parsed.sourceLines.isEmpty()) return@withContext null
        val ranked = parsed.copy(sourceLines = rankSourceLines(parsed.site, parsed.sourceLines))
        ranked to !cached.isFresh
    }

    suspend fun loadDetail(item: VodItem, forceRefresh: Boolean = false): VodDetail = withContext(Dispatchers.IO) {
        val fetched = httpClient.fetchHtmlWithMetaCancellable(
            urlString = item.detailUrl,
            forceRefresh = forceRefresh,
            fallbackToStaleOnError = !forceRefresh,
            autoCache = false,
        )
        val parsed = VodSiteParser.parseDetail(item.site, fetched.html, item)
        if (!fetched.fromCache) {
            if (parsed.sourceLines.isNotEmpty()) {
                httpClient.saveCachedHtml(item.detailUrl, fetched.html)
            } else if (!forceRefresh) {
                loadCachedDetailSnapshot(item)?.first?.let { return@withContext it }
            }
        }
        if (parsed.sourceLines.size <= 1) parsed
        else parsed.copy(sourceLines = rankSourceLines(parsed.site, parsed.sourceLines))
    }

    fun buildPlaySourcesFromDetail(
        detail: VodDetail,
        selectedLineIndex: Int,
        selectedEpisode: VodEpisode,
    ): List<VodPlaySource> {
        if (detail.site == VodSite.DRAMAQ_XYZ || detail.site == VodSite.DRAMASQ_IO) {
            return listOf(
                VodPlaySource(
                    id = "${detail.site.id}_default",
                    label = "載入片源中…",
                    playUrl = selectedEpisode.playUrl,
                )
            )
        }

        val normalizedTarget = VodRules.episodeKey(selectedEpisode.title)
        val usesCookieSid = detail.site == VodSite.DRAMASQ_TR ||
            detail.site == VodSite.DRAMASQ_NET ||
            detail.site == VodSite.CHINAQ_NET

        val result = mutableListOf<VodPlaySource>()
        detail.sourceLines.forEachIndexed { idx, line ->
            val matched = if (idx == selectedLineIndex) {
                selectedEpisode
            } else {
                VodRules.matchEpisodeInLine(line.episodes, selectedEpisode.title, normalizedTarget)
            }
            if (matched != null) {
                val directUrl = if (detail.site.isMacCmsApi && matched.playUrl.contains(".m3u8", ignoreCase = true)) {
                    matched.playUrl
                } else {
                    ""
                }
                result.add(
                    VodPlaySource(
                        id = "${detail.site.id}_${line.sid}_$idx",
                        label = line.name,
                        playUrl = matched.playUrl,
                        cookieSid = if (usesCookieSid) matched.sid.ifEmpty { line.sid } else "",
                        directStreamUrl = directUrl,
                    )
                )
            }
        }
        return result.ifEmpty {
            listOf(
                VodPlaySource(
                    id = "fallback",
                    label = detail.sourceLines.getOrNull(selectedLineIndex)?.name ?: "預設來源",
                    playUrl = selectedEpisode.playUrl,
                    cookieSid = if (usesCookieSid) selectedEpisode.sid else "",
                )
            )
        }
    }

    suspend fun loadDynamicPlaySources(site: VodSite, playUrl: String): List<VodPlaySource> =
        withContext(Dispatchers.IO) {
            val cacheKey = "${site.id}|$playUrl"
            dynamicPlaySourceCache[cacheKey]?.let { cached ->
                if (System.currentTimeMillis() - cached.cachedAtMs < dynamicSourceTtlMs && cached.sources.isNotEmpty()) {
                    return@withContext cached.sources
                }
            }
            val loaded = when (site) {
                VodSite.DRAMAQ_XYZ -> {
                    val apiUrl = VodSiteParser.dramaqXyzPlaysApiUrl(playUrl) ?: return@withContext emptyList()
                    val json = runCatching { httpClient.fetchHtml(apiUrl, forceRefresh = true) }.getOrNull()
                        ?: return@withContext emptyList()
                    VodSiteParser.parseDramaqXyzPlays(json, playUrl)
                }

                VodSite.DRAMASQ_IO -> {
                    val apiUrl = VodSiteParser.dramasqIoPlaysApiUrl(playUrl) ?: return@withContext emptyList()
                    val json = runCatching { httpClient.fetchHtml(apiUrl, forceRefresh = true) }.getOrNull()
                        ?: return@withContext emptyList()
                    VodSiteParser.parseDramasqIoPlays(json, playUrl)
                }

                else -> emptyList()
            }
            if (loaded.isNotEmpty()) {
                if (dynamicPlaySourceCache.size >= 24) {
                    dynamicPlaySourceCache.entries.minByOrNull { it.value.cachedAtMs }?.key?.let {
                        dynamicPlaySourceCache.remove(it)
                    }
                }
                dynamicPlaySourceCache[cacheKey] = CachedPlaySources(loaded, System.currentTimeMillis())
            }
            loaded
        }

    /**
     * 播放目前集數成功後，背景預先解析下一集動態片源，讓自動連播或手動切下一集秒速起播。
     */
    suspend fun prefetchNextEpisodeSources(site: VodSite, nextPlayUrl: String) {
        if (site != VodSite.DRAMAQ_XYZ && site != VodSite.DRAMASQ_IO) return
        if (!healthMonitor.isDeviceOnline()) return
        runCatching { loadDynamicPlaySources(site, nextPlayUrl) }
    }

    // ==================== 我的收藏 ====================

    private fun encodeAlternates(items: List<VodItem>) = JSONArray().apply {
        items.forEach { item ->
            put(JSONObject().put("site", item.site.id).put("url", item.detailUrl)
                .put("title", item.title).put("poster", item.posterUrl).put("remark", item.remark))
        }
    }

    private fun decodeAlternates(obj: JSONObject): List<VodItem> {
        val array = obj.optJSONArray("alternates") ?: return emptyList()
        return buildList {
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val site = VodSite.fromId(item.optString("site")) ?: continue
                val url = item.optString("url")
                if (url.isNotBlank()) add(VodItem(site, item.optString("title"), url,
                    item.optString("poster"), item.optString("remark")))
            }
        }
    }

    fun updateSavedGroup(group: List<VodItem>) = synchronized(userDataLock) {
        if (group.size < 2) return@synchronized
        val urls = group.map { it.detailUrl }.toSet()
        val favorites = getFavorites()
        val updated = favorites.map { favorite ->
            if (favorite.detailUrl !in urls) favorite
            else favorite.copy(alternateSources = VodRules.alternates(favorite.detailUrl, group, favorite.alternateSources))
        }
        if (updated != favorites) saveFavoritesLocked(updated)
        val history = getWatchHistory()
        val latest = history.filter { it.detailUrl in urls }.maxByOrNull { it.updatedAt } ?: return@synchronized
        val merged = history.filter { it.detailUrl !in urls || it === latest }.map {
            if (it !== latest) it else it.copy(alternateSources = VodRules.alternates(it.detailUrl, group, it.alternateSources))
        }
        if (merged != history) saveWatchHistoryListLocked(merged)
    }

    fun getFavorites(): List<VodFavoriteItem> = synchronized(userDataLock) {
        favoritesCache?.let { return it }
        val raw = prefs.getString(favoritesKey, null)
        val loaded = if (raw.isNullOrEmpty()) {
            emptyList()
        } else {
            val array = runCatching { JSONArray(raw) }.getOrNull()
            if (array == null) {
                emptyList()
            } else {
                val items = ArrayList<VodFavoriteItem>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val detailUrl = obj.optString("detailUrl", "")
                    if (detailUrl.isEmpty()) continue
                    items.add(
                        VodFavoriteItem(
                            siteId = obj.optString("siteId", ""),
                            showTitle = obj.optString("showTitle", ""),
                            detailUrl = detailUrl,
                            posterUrl = obj.optString("posterUrl", ""),
                            alternateSources = decodeAlternates(obj),
                            remark = obj.optString("remark", ""),
                            savedAt = obj.optLong("savedAt", 0L),
                        )
                    )
                }
                items.sortedByDescending { it.savedAt }
            }
        }
        favoritesCache = loaded
        loaded
    }

    private fun observeFavorites(items: List<VodItem>) {
        if (items.isEmpty()) return
        val favorites = getFavorites().associateBy { it.detailUrl }
        if (favorites.isEmpty()) return
        synchronized(userDataLock) {
            for (item in items) {
                val saved = favorites[item.detailUrl] ?: continue
                val next = VodRules.progress(item.remark) ?: continue
                val key = "latest_" + item.detailUrl
                val old = prefs.getInt(key, VodRules.progress(saved.remark) ?: 0)
                if (next > old) {
                    val changes = prefs.edit().putInt(key, next).putString("remark_" + item.detailUrl, item.remark)
                    if (old > 0) changes.putBoolean("new_" + item.detailUrl, true)
                    changes.apply()
                }
            }
        }
    }

    fun favoriteLabel(url: String, fallback: String): String {
        val label = prefs.getString("remark_" + url, fallback).orEmpty()
        return if (prefs.getBoolean("new_" + url, false)) "新集數 · $label" else label
    }

    fun markFavoriteRead(url: String) {
        if (prefs.contains("new_" + url)) prefs.edit().remove("new_" + url).apply()
    }

    fun removeFavorite(detailUrl: String): Boolean = synchronized(userDataLock) {
        val current = getFavorites().toMutableList()
        val removed = current.removeAll { it.detailUrl == detailUrl }
        if (removed) {
            prefs.edit().remove("new_" + detailUrl).remove("remark_" + detailUrl)
                .remove("latest_" + detailUrl).apply()
            saveFavoritesLocked(current)
        }
        removed
    }

    fun isFavorite(detailUrl: String): Boolean =
        getFavorites().any { it.detailUrl == detailUrl }

    fun toggleFavorite(detail: VodDetail, group: List<VodItem> = emptyList()): Boolean = synchronized(userDataLock) {
        val current = getFavorites().toMutableList()
        val existingIdx = current.indexOfFirst { it.detailUrl == detail.detailUrl }
        val nowFavorite: Boolean
        if (existingIdx >= 0) {
            current.removeAt(existingIdx)
            prefs.edit().remove("new_" + detail.detailUrl).remove("remark_" + detail.detailUrl)
                .remove("latest_" + detail.detailUrl).apply()
            nowFavorite = false
        } else {
            current.add(
                0,
                VodFavoriteItem(
                    siteId = detail.site.id,
                    showTitle = detail.title,
                    detailUrl = detail.detailUrl,
                    posterUrl = detail.posterUrl,
                    remark = detail.remark,
                    savedAt = System.currentTimeMillis(),
                    alternateSources = VodRules.alternates(detail.detailUrl, group),
                )
            )
            nowFavorite = true
        }
        saveFavoritesLocked(current.take(maxFavoritesCount))
        nowFavorite
    }

    private fun saveFavoritesLocked(list: List<VodFavoriteItem>) {
        favoritesCache = list
        val array = JSONArray()
        for (item in list) {
            array.put(
                JSONObject().apply {
                    put("siteId", item.siteId)
                    put("showTitle", item.showTitle)
                    put("detailUrl", item.detailUrl)
                    put("posterUrl", item.posterUrl)
                    put("alternates", encodeAlternates(item.alternateSources))
                    put("remark", item.remark)
                    put("savedAt", item.savedAt)
                }
            )
        }
        prefs.edit().putString(favoritesKey, array.toString()).apply()
    }

    // ==================== 觀看紀錄與續播進度 ====================

    fun getWatchHistory(): List<VodWatchHistoryItem> = synchronized(userDataLock) {
        watchHistoryCache?.let { return it }
        val raw = prefs.getString(historyKey, null)
        val loaded = if (raw.isNullOrEmpty()) {
            emptyList()
        } else {
            val array = runCatching { JSONArray(raw) }.getOrNull()
            if (array == null) {
                emptyList()
            } else {
                val items = ArrayList<VodWatchHistoryItem>(array.length())
                for (i in 0 until array.length()) {
                    val obj = array.optJSONObject(i) ?: continue
                    val detailUrl = obj.optString("detailUrl", "")
                    val playUrl = obj.optString("playUrl", "")
                    if (detailUrl.isEmpty() || playUrl.isEmpty()) continue
                    items.add(
                        VodWatchHistoryItem(
                            siteId = obj.optString("siteId", ""),
                            showTitle = obj.optString("showTitle", ""),
                            detailUrl = detailUrl,
                            posterUrl = obj.optString("posterUrl", ""),
                            alternateSources = decodeAlternates(obj),
                            episodeTitle = obj.optString("episodeTitle", ""),
                            playUrl = playUrl,
                            sourceName = obj.optString("sourceName", ""),
                            cookieSid = obj.optString("cookieSid", ""),
                            updatedAt = obj.optLong("updatedAt", 0L),
                            positionSec = obj.optInt("positionSec", 0).coerceAtLeast(0),
                            durationSec = obj.optInt("durationSec", 0).coerceAtLeast(0),
                        )
                    )
                }
                items.sortedByDescending { it.updatedAt }
            }
        }
        watchHistoryCache = loaded
        loaded
    }

    fun recordWatchHistory(entry: VodWatchHistoryItem) = synchronized(userDataLock) {
        val existingList = getWatchHistory()
        val prevSameEp = existingList.firstOrNull {
            it.detailUrl == entry.detailUrl && it.playUrl == entry.playUrl
        }
        val merged = if (prevSameEp == null) entry else entry.copy(
            positionSec = entry.positionSec.takeIf { it > 0 } ?: prevSameEp.positionSec,
            durationSec = entry.durationSec.takeIf { it > 0 } ?: prevSameEp.durationSec,
        )
        val current = existingList
            .filterNot { old -> old.detailUrl == entry.detailUrl || entry.alternateSources.any { it.detailUrl == old.detailUrl } }
            .toMutableList()
        current.add(0, merged)
        saveWatchHistoryListLocked(current.take(maxHistoryCount))
    }

    fun updateWatchProgress(detailUrl: String, playUrl: String, positionSec: Int, durationSec: Int, ended: Boolean = false) {
        if (detailUrl.isBlank() || playUrl.isBlank() || (!ended && positionSec < 5)) return
        synchronized(userDataLock) {
            val list = getWatchHistory().toMutableList()
            val idx = list.indexOfFirst { it.detailUrl == detailUrl && it.playUrl == playUrl }
            if (idx < 0) return
            // 接近片尾（剩餘 <= 15 秒）視為本集已播畢，歸零避免下次重複續播片尾
            val old = list[idx]
            val effectivePos = VodRules.historyPosition(positionSec, durationSec.takeIf { it > 0 } ?: old.durationSec, ended)
            if (old.positionSec == effectivePos && old.durationSec == durationSec) return
            list[idx] = old.copy(
                positionSec = effectivePos,
                durationSec = durationSec.coerceAtLeast(old.durationSec),
                updatedAt = System.currentTimeMillis(),
            )
            saveWatchHistoryListLocked(list)
        }
    }

    private fun saveWatchHistoryListLocked(list: List<VodWatchHistoryItem>) {
        watchHistoryCache = list
        val array = JSONArray()
        for (item in list) {
            array.put(
                JSONObject().apply {
                    put("siteId", item.siteId)
                    put("showTitle", item.showTitle)
                    put("detailUrl", item.detailUrl)
                    put("posterUrl", item.posterUrl)
                    put("alternates", encodeAlternates(item.alternateSources))
                    put("episodeTitle", item.episodeTitle)
                    put("playUrl", item.playUrl)
                    put("sourceName", item.sourceName)
                    put("cookieSid", item.cookieSid)
                    put("updatedAt", item.updatedAt)
                    put("positionSec", item.positionSec)
                    put("durationSec", item.durationSec)
                }
            )
        }
        prefs.edit().putString(historyKey, array.toString()).apply()
    }

    fun removeWatchHistory(detailUrl: String): Boolean = synchronized(userDataLock) {
        val current = getWatchHistory().toMutableList()
        val removed = current.removeAll { it.detailUrl == detailUrl }
        if (removed) saveWatchHistoryListLocked(current)
        removed
    }

    fun clearWatchHistory() = synchronized(userDataLock) {
        watchHistoryCache = emptyList()
        prefs.edit().remove(historyKey).apply()
    }

    fun findHistoryForShow(detailUrl: String): VodWatchHistoryItem? =
        getWatchHistory().firstOrNull { it.detailUrl == detailUrl }

    // ==================== 收藏與紀錄 JSON 備份／還原（跨手機與電視盒同步） ====================

    fun exportUserDataJson(): String {
        val root = JSONObject()
        root.put("format", "aladdin_vod_backup")
        root.put("version", 1)
        root.put("exportedAt", System.currentTimeMillis())

        val favArr = JSONArray()
        for (f in getFavorites()) {
            favArr.put(
                JSONObject().apply {
                    put("siteId", f.siteId)
                    put("showTitle", f.showTitle)
                    put("detailUrl", f.detailUrl)
                    put("posterUrl", f.posterUrl)
                    put("alternates", encodeAlternates(f.alternateSources))
                    put("remark", f.remark)
                    put("savedAt", f.savedAt)
                }
            )
        }
        root.put("favorites", favArr)

        val histArr = JSONArray()
        for (h in getWatchHistory()) {
            histArr.put(
                JSONObject().apply {
                    put("siteId", h.siteId)
                    put("showTitle", h.showTitle)
                    put("detailUrl", h.detailUrl)
                    put("posterUrl", h.posterUrl)
                    put("alternates", encodeAlternates(h.alternateSources))
                    put("episodeTitle", h.episodeTitle)
                    put("playUrl", h.playUrl)
                    put("sourceName", h.sourceName)
                    put("cookieSid", h.cookieSid)
                    put("updatedAt", h.updatedAt)
                    put("positionSec", h.positionSec)
                    put("durationSec", h.durationSec)
                }
            )
        }
        root.put("watchHistory", histArr)

        val searchArr = JSONArray()
        getSearchHistory().forEach { searchArr.put(it) }
        root.put("searchHistory", searchArr)
        return root.toString(2)
    }

    /**
     * 合併匯入備份 JSON，回傳 (匯入/合併後收藏數, 觀看紀錄數)；格式錯誤回傳 null。
     */
    fun importUserDataJson(rawJson: String): Pair<Int, Int>? {
        val root = runCatching { JSONObject(rawJson.trim()) }.getOrNull() ?: return null
        if (root.optString("format", "") != "aladdin_vod_backup") return null

        val finalFavs = synchronized(userDataLock) {
            val mergedFavs = LinkedHashMap<String, VodFavoriteItem>()
            getFavorites().forEach { mergedFavs[it.detailUrl] = it }
            val favArr = root.optJSONArray("favorites")
            if (favArr != null) {
                for (i in 0 until favArr.length()) {
                    val obj = favArr.optJSONObject(i) ?: continue
                    val detailUrl = obj.optString("detailUrl", "").trim()
                    val title = obj.optString("showTitle", "").trim()
                    val siteId = obj.optString("siteId", "").trim()
                    if (detailUrl.isEmpty() || title.isEmpty() || VodSite.fromId(siteId) == null) continue
                    val incoming = VodFavoriteItem(
                        siteId = siteId,
                        showTitle = title,
                        detailUrl = detailUrl,
                        posterUrl = obj.optString("posterUrl", ""),
                        alternateSources = decodeAlternates(obj),
                        remark = obj.optString("remark", ""),
                        savedAt = obj.optLong("savedAt", System.currentTimeMillis()),
                    )
                    val existing = mergedFavs[detailUrl]
                    if (existing == null) {
                        mergedFavs[detailUrl] = incoming
                    } else {
                        val mergedAlts = VodRules.alternates(detailUrl, incoming.alternateSources, existing.alternateSources)
                        val base = if (incoming.savedAt > existing.savedAt) incoming else existing
                        mergedFavs[detailUrl] = base.copy(alternateSources = mergedAlts)
                    }
                }
            }
            mergedFavs.values.sortedByDescending { it.savedAt }.take(maxFavoritesCount).also {
                saveFavoritesLocked(it)
            }
        }

        val finalHist = synchronized(userDataLock) {
            val mergedHist = LinkedHashMap<String, VodWatchHistoryItem>()
            getWatchHistory().forEach { mergedHist[it.detailUrl] = it }
            val histArr = root.optJSONArray("watchHistory")
            if (histArr != null) {
                for (i in 0 until histArr.length()) {
                    val obj = histArr.optJSONObject(i) ?: continue
                    val detailUrl = obj.optString("detailUrl", "").trim()
                    val playUrl = obj.optString("playUrl", "").trim()
                    val siteId = obj.optString("siteId", "").trim()
                    if (detailUrl.isEmpty() || playUrl.isEmpty() || VodSite.fromId(siteId) == null) continue
                    val incoming = VodWatchHistoryItem(
                        siteId = siteId,
                        showTitle = obj.optString("showTitle", ""),
                        detailUrl = detailUrl,
                        posterUrl = obj.optString("posterUrl", ""),
                        alternateSources = decodeAlternates(obj),
                        episodeTitle = obj.optString("episodeTitle", ""),
                        playUrl = playUrl,
                        sourceName = obj.optString("sourceName", ""),
                        cookieSid = obj.optString("cookieSid", ""),
                        updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
                        positionSec = obj.optInt("positionSec", 0).coerceAtLeast(0),
                        durationSec = obj.optInt("durationSec", 0).coerceAtLeast(0),
                    )
                    val existing = mergedHist[detailUrl]
                    if (existing == null) {
                        mergedHist[detailUrl] = incoming
                    } else {
                        val mergedAlts = VodRules.alternates(detailUrl, incoming.alternateSources, existing.alternateSources)
                        val base = if (incoming.updatedAt > existing.updatedAt) incoming else existing
                        mergedHist[detailUrl] = base.copy(alternateSources = mergedAlts)
                    }
                }
            }
            mergedHist.values.sortedByDescending { it.updatedAt }.take(maxHistoryCount).also {
                saveWatchHistoryListLocked(it)
            }
        }

        val searchArr = root.optJSONArray("searchHistory")
        if (searchArr != null) {
            val mergedSearch = LinkedHashSet<String>()
            getSearchHistory().forEach { mergedSearch.add(it) }
            for (i in 0 until searchArr.length()) {
                val kw = searchArr.optString(i, "").trim()
                if (kw.isNotEmpty()) mergedSearch.add(kw)
            }
            val outSearch = JSONArray()
            mergedSearch.take(maxSearchHistoryCount).forEach { outSearch.put(it) }
            prefs.edit().putString(searchHistoryKey, outSearch.toString()).apply()
        }

        return finalFavs.size to finalHist.size
    }

    // ==================== 搜尋紀錄（減少 TV 遙控器重複打字） ====================

    fun getSearchHistory(): List<String> {
        val raw = prefs.getString(searchHistoryKey, null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        val result = mutableListOf<String>()
        for (i in 0 until array.length()) {
            val kw = array.optString(i, "").trim()
            if (kw.isNotEmpty()) result.add(kw)
        }
        return result
    }

    fun recordSearchKeyword(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        val updated = getSearchHistory()
            .filterNot { it.equals(trimmed, ignoreCase = true) }
            .toMutableList()
        updated.add(0, trimmed)
        val array = JSONArray()
        updated.take(maxSearchHistoryCount).forEach { array.put(it) }
        prefs.edit().putString(searchHistoryKey, array.toString()).apply()
    }

    fun clearSearchHistory() {
        prefs.edit().remove(searchHistoryKey).apply()
    }

    fun getUiMode(): VodUiMode = VodUiMode.fromId(prefs.getString(uiModeKey, VodUiMode.AUTO.id))

    fun setUiMode(mode: VodUiMode) {
        prefs.edit().putString(uiModeKey, mode.id).apply()
    }

    fun getThemeMode(): VodThemeMode = VodThemeMode.fromId(prefs.getString(themeModeKey, VodThemeMode.DARK.id))

    fun setThemeMode(mode: VodThemeMode) {
        prefs.edit().putString(themeModeKey, mode.id).apply()
    }

    fun getPlaybackSpeedIndex(maxIndex: Int): Int =
        prefs.getInt("playback_speed_idx_v1", 0).coerceIn(0, maxIndex.coerceAtLeast(0))

    fun setPlaybackSpeedIndex(index: Int) {
        prefs.edit().putInt("playback_speed_idx_v1", index.coerceAtLeast(0)).apply()
    }

    fun getFillScreen(): Boolean = prefs.getBoolean("fill_screen_v1", false)

    fun setFillScreen(fill: Boolean) {
        prefs.edit().putBoolean("fill_screen_v1", fill).apply()
    }

    fun getLastCategory(): VodCategory {
        val id = prefs.getString("last_category_v1", null)
        return VodCategory.entries.firstOrNull { it.id == id } ?: VodCategory.TW_DRAMA
    }

    fun setLastCategory(category: VodCategory) {
        prefs.edit().putString("last_category_v1", category.id).apply()
    }

    // ==================== 內部工具：漸進式併發抓取與智慧同名聚合 ====================

    private suspend fun fetchMultipleSites(
        siteUrls: List<Pair<VodSite, String>>,
        retainFailedCursors: Boolean = false,
        isSearch: Boolean,
        forceRefresh: Boolean,
        deduplicateTitles: Boolean,
        clientSideYearFilter: String?,
        categoryFilter: VodCategory? = null,
        searchKeyword: String? = null,
        onPartialResult: (suspend (VodCatalogPage) -> Unit)?,
    ): VodCatalogPage = coroutineScope {
        val channel = Channel<Pair<Triple<VodSite, SitePageResult, IOException?>, Boolean>>(siteUrls.size)
        val orderMap = buildSiteOrderMap(siteUrls)
        // 限制實際併發 URL 數，避免單站多地區網址導致併發暴增
        val urlLimiter = Semaphore(MAX_CONCURRENT_URLS)

        for ((site, url) in siteUrls) {
            launch {
                val outcome = urlLimiter.withPermit {
                    val startNs = System.nanoTime()
                    try {
                        val fetched = httpClient.fetchHtmlWithMetaCancellable(
                            urlString = url,
                            forceRefresh = forceRefresh,
                            fallbackToStaleOnError = !forceRefresh,
                            autoCache = false,
                        )
                    var parsedRaw = if (isSearch) {
                        VodSiteParser.parseSearch(site, fetched.html, url)
                    } else {
                        VodSiteParser.parseCatalog(site, fetched.html, url)
                    }
                    var usedStaleFallback = fetched.isStaleFallback
                    if (fetched.isStaleFallback) {
                        // 斷線／逾時以過期磁碟快取救援時仍須紀錄站點失敗，避免記憶體快取誤判完整並延遲恢復
                        healthMonitor.recordFetchFailure(
                            site = site,
                            url = url,
                            error = fetched.fallbackError ?: IOException("過期快取救援"),
                            latencyMs = fetched.latencyMs,
                        )
                    } else if (!fetched.fromCache) {
                        observeFavorites(parsedRaw.items)
                        healthMonitor.recordCatalogResult(
                            site = site,
                            url = url,
                            html = fetched.html,
                            parsedItemCount = parsedRaw.items.size,
                            latencyMs = fetched.latencyMs,
                            strictEmptyCheck = !isSearch && clientSideYearFilter.isNullOrBlank(),
                        )
                        if (parsedRaw.items.isNotEmpty()) {
                            httpClient.saveCachedHtml(url, fetched.html)
                        } else if (!isSearch && !forceRefresh) {
                            // 遠端回傳異常空頁或驗證頁時不覆蓋快取，並優先沿用既有的有效磁碟快取
                            httpClient.readCachedHtml(url)?.let { stale ->
                                val staleParsed = VodSiteParser.parseCatalog(site, stale.html, url)
                                if (staleParsed.items.isNotEmpty()) {
                                    parsedRaw = staleParsed
                                    usedStaleFallback = true
                                }
                            }
                        }
                    }
                    // dramasq.io / dramaq.xyz 採全列表單頁附帶年份標籤；MacCMS API 則於用戶端過濾地區與年份；搜尋過濾無關雜訊
                    val parsed = if (!isSearch) {
                        applyClientSideYearFilter(site, parsedRaw, clientSideYearFilter, categoryFilter)
                    } else if (!searchKeyword.isNullOrBlank()) {
                        parsedRaw.copy(items = parsedRaw.items.filter { VodTitle.matchesSearchKeyword(it, searchKeyword) })
                    } else {
                        parsedRaw
                    }
                    val suspect = parsedRaw.items.isEmpty() && ((!isSearch && clientSideYearFilter.isNullOrBlank()) ||
                        healthMonitor.isCloudflareChallenge(fetched.html))
                    Triple(site, parsed, if (suspect) IOException("分類頁未解析到影片") else null) to usedStaleFallback
                    } catch (error: IOException) {
                        val latencyMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNs).coerceAtLeast(1L)
                        healthMonitor.recordFetchFailure(site, url, error, latencyMs)
                        Triple(site, SitePageResult(emptyList(), null), error) to false
                    }
                }
                val (res, staleFallback) = outcome
                // Keep the exact failed request, including separate cursors for the same site.
                val payload = if (retainFailedCursors && res.third != null)
                    Triple(site, SitePageResult(emptyList(), url), res.third) else res
                channel.send(payload to staleFallback)
            }
        }

        val completedResults = ArrayList<Triple<VodSite, SitePageResult, IOException?>>(siteUrls.size)
        val staleSites = linkedSetOf<VodSite>()
        var lastEmitMs = 0L

        fun buildWithStale(entries: List<Triple<VodSite, SitePageResult, IOException?>>): VodCatalogPage {
            val built = catalogMerger.buildCatalogPage(entries, orderMap, deduplicateTitles)
            return if (staleSites.isEmpty()) built
            else built.copy(failedSites = (built.failedSites + staleSites).distinct())
        }

        repeat(siteUrls.size) { index ->
            val (entry, staleFallback) = channel.receive()
            completedResults.add(entry)
            if (staleFallback) staleSites.add(entry.first)
            val isLast = index == siteUrls.lastIndex
            if (onPartialResult != null && !isLast) {
                val now = System.currentTimeMillis()
                val hasItems = completedResults.any { it.third == null && it.second.items.isNotEmpty() }
                if (hasItems && (lastEmitMs == 0L || now - lastEmitMs >= 300L)) {
                    lastEmitMs = now
                    val snapshot = buildWithStale(completedResults)
                    if (snapshot.items.isNotEmpty()) {
                        withContext(Dispatchers.Main) {
                            onPartialResult(snapshot)
                        }
                    }
                }
            }
        }
        channel.close()

        buildWithStale(completedResults)
    }

    private fun buildSiteOrderMap(siteUrls: List<Pair<VodSite, String>>): Map<VodSite, Int> {
        val sites = siteUrls.map { it.first }.distinct()
        val records = sites.associateWith { healthMonitor.getRecord(it) }
        return sites.sortedWith(compareBy<VodSite> {
            when (records.getValue(it).status) {
                VodSiteHealthStatus.HEALTHY -> 0
                VodSiteHealthStatus.UNKNOWN -> 1
                else -> 2
            }
        }.thenBy { records.getValue(it).latencyMs.takeIf { ms -> ms > 0 } ?: Long.MAX_VALUE })
            .withIndex().associate { it.value to it.index }
    }

    private fun itemScore(item: VodItem): Int {
        var score = 0
        if (item.posterUrl.isNotBlank()) score += 10
        if (item.remark.contains("集") || item.remark.contains("EP", ignoreCase = true) || item.remark.contains("期")) {
            score += 4
        } else if (item.remark.isNotBlank()) {
            score += 2
        }
        // 基準站點穩定權重（MacCMS JSON API 因直連原生 ExoPlayer 且含真實年份給予優先權重）
        score += when (item.site) {
            VodSite.LZI_API, VodSite.SUONI_API, VodSite.BFZY_API, VodSite.FFZY_API -> 6
            VodSite.TW_DRAMAQ -> 6
            VodSite.DRAMASQ_NET -> 5
            VodSite.DRAMASQ_IO -> 5
            VodSite.GUANGSU_API, VodSite.JSZY_API, VodSite.WUJIN_API, VodSite.MDZY_API -> 5
            VodSite.GIMY_TV, VodSite.GIMY_AI_TW -> 4
            VodSite.HONGNIU_API, VodSite.IKUN_API -> 4
            VodSite.AIGM_TV, VodSite.DRAMASQ_TR, VodSite.XIAOYA_777 -> 3
            VodSite.DRAMAQ_XYZ, VodSite.CHINAQ_NET -> 2
        }
        // 動態結合實測延遲與健康狀態，讓目前網路環境下最快且正常的站點自動浮升為主入口
        val health = healthMonitor.getRecord(item.site)
        score += when (health.status) {
            VodSiteHealthStatus.HEALTHY -> when {
                health.latencyMs in 1..400 -> 4
                health.latencyMs in 401..900 -> 2
                health.latencyMs > 1800 -> -2
                else -> 0
            }

            VodSiteHealthStatus.UNKNOWN -> 0
            else -> -8
        }
        return score
    }

    internal val catalogMerger = VodCatalogMerger(::itemScore).apply {
        if (android.util.Log.isLoggable(MERGE_TAG, android.util.Log.DEBUG)) {
            onSplit = { android.util.Log.d(MERGE_TAG, it) }
        }
    }
}
