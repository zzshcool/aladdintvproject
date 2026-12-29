package com.aladdin.tv.ui.vod

import android.view.View
import com.aladdin.tv.R
import com.aladdin.tv.databinding.ActivityVodBrowserBinding
import com.aladdin.tv.vod.data.VodRepository
import com.aladdin.tv.vod.model.VodCategory
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.network.VodImageLoader
import com.aladdin.tv.vod.ui.VodPosterAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

internal data class CatalogFilter(
    val site: VodSite?,
    val year: String?,
    val siteCount: Int,
    val search: Boolean,
    val category: VodCategory? = null,
    val keyword: String? = null,
) {
    val yearFilter get() = if (search) null else year
    val combine get() = site == null

    fun isContextSwitchFrom(prev: CatalogFilter?): Boolean = prev == null ||
        prev.search != search ||
        prev.category != category ||
        prev.site != site ||
        prev.year != year ||
        (search && prev.keyword != keyword)

    // Equal filters can belong to different searches, including repeated queries.
    fun requireCurrent(active: CatalogFilter?) {
        if (this !== active) throw CancellationException("Catalog replaced")
    }
}

internal class CatalogLoader(
    private val lifecycleScope: CoroutineScope,
    private val binding: ActivityVodBrowserBinding,
    private val repository: VodRepository,
    private val imageLoader: VodImageLoader,
    private val catalogAdapter: VodPosterAdapter,
    private val notifyInitialCatalogReady: () -> Unit,
    private val refreshYearOptionsIfNeeded: (Int) -> Unit,
    private val showBrowseMessage: (String, Boolean) -> Unit,
) {
    private val context get() = binding.root.context
    private var catalogJob: Job? = null
    private var loadMoreJob: Job? = null
    private var remergeJob: Job? = null
    private val remergeScheduled = java.util.concurrent.atomic.AtomicBoolean(false)
    private val remergePending = java.util.concurrent.atomic.AtomicBoolean(false)
    private var nextPageUrls: List<Pair<VodSite, String>> = emptyList()
    private var filter: CatalogFilter? = null
    private var pinTopPending = false
    private var hasLoadedMore = false
    private var pendingLoadMore = false
    private var currentCacheVersion = 0L
    private var activeLockToken = 0L
    private var lastAutoRevalidateAtMs = 0L
    private var autoRevalidateJob: Job? = null
    val loading get() = catalogJob?.isActive == true
    val isLoadingMore get() = loadMoreJob?.isActive == true
    val hasMore get() = nextPageUrls.isNotEmpty()
    val canContinueEmptySearch get() = filter?.search == true && hasMore && catalogAdapter.submitted.isEmpty()

    init {
        imageLoader.onFingerprintUpdated = {
            schedulePosterRemerge()
        }
    }

    fun releasePinTop() {
        pinTopPending = false
    }

    fun cancel() {
        catalogJob?.cancel()
        loadMoreJob?.cancel()
        remergeJob?.cancel()
        autoRevalidateJob?.cancel()
        remergeScheduled.set(false)
        remergePending.set(false)
        catalogJob = null
        loadMoreJob = null
        remergeJob = null
        autoRevalidateJob = null
        filter = null
        nextPageUrls = emptyList()
        pinTopPending = false
        hasLoadedMore = false
        pendingLoadMore = false
        currentCacheVersion = 0L
    }

    private fun finishCatalogLoad(request: CatalogFilter, page: com.aladdin.tv.vod.model.VodCatalogPage) {
        if (filter !== request) return
        nextPageUrls = page.nextPageUrls
        binding.btnLoadMore.visibility = View.GONE
        binding.tvBrowseStatus.text = buildBrowseCountText(catalogAdapter.currentCount(), page.failedSites)
        if (page.items.isEmpty() && catalogAdapter.isCommittedSameAs(catalogAdapter.submitted)) {
            catalogAdapter.unlockInteraction(activeLockToken)
        }
        if (pendingLoadMore) {
            pendingLoadMore = false
            if (nextPageUrls.isNotEmpty() && !isLoadingMore) {
                loadMoreCatalog(allowDuringCatalogFinish = true)
            }
        } else if (request.combine && (remergePending.compareAndSet(true, false) || catalogAdapter.currentCount() > 1)) {
            schedulePosterRemerge()
        }
    }

    private fun schedulePosterRemerge() {
        if (!remergeScheduled.compareAndSet(false, true)) {
            remergePending.set(true)
            return
        }
        remergeJob = lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            try {
                kotlinx.coroutines.delay(600L)
                val request = filter ?: return@launch
                if (!request.combine) return@launch
                if (loading || isLoadingMore) {
                    remergePending.set(true)
                    return@launch
                }
                val snapshot = catalogAdapter.submitted
                if (snapshot.size <= 1) return@launch
                val loadedMoreAtStart = hasLoadedMore
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    val deadline = android.os.SystemClock.elapsedRealtime() + 150L
                    for (card in snapshot) {
                        if (android.os.SystemClock.elapsedRealtime() >= deadline) break
                        imageLoader.restoreFingerprint(card.posterUrl)
                    }
                }
                val merged = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    repository.catalogMerger.mergePosters(snapshot, imageLoader::fingerprint, imageLoader::thumbnail)
                }
                // 提交前核對原清單參考與篩選條件，避免延後合併覆蓋翻頁後的新清單
                if (filter !== request || catalogAdapter.submitted !== snapshot || merged.size >= snapshot.size) return@launch
                val category = request.category
                if (!loadedMoreAtStart && category != null && !request.search) {
                    repository.putPreparedCatalog(
                        category,
                        request.site,
                        request.yearFilter,
                        repository.sortMode,
                        merged,
                        expectedVersion = currentCacheVersion.takeIf { it > 0L },
                    )
                }
                applyReadyCatalog(request, merged, pinTop = false)
                binding.tvBrowseStatus.text = buildBrowseCountText(merged.size, emptyList())
            } finally {
                remergeScheduled.set(false)
                if (remergePending.compareAndSet(true, false) && filter?.combine == true && !loading && !isLoadingMore) {
                    schedulePosterRemerge()
                }
            }
        }
    }

    private fun begin(request: CatalogFilter, scrollTopNow: Boolean = true) {
        val prev = filter
        val isContextSwitch = request.isContextSwitchFrom(prev)
        cancel()
        filter = request
        pinTopPending = true
        binding.btnLoadMore.setText(R.string.vod_load_more)
        binding.btnBrowseRetry.setText(R.string.vod_retry)
        binding.btnClearHistory.visibility = View.GONE
        binding.btnLoadMore.visibility = View.GONE
        // 分類／搜尋切換與是否立即捲動分離：跨語境切換一律鎖定舊卡，防止標題與點擊錯位
        if (isContextSwitch) {
            activeLockToken = catalogAdapter.lockInteractionUntilCommit()
        }
        if (scrollTopNow) {
            (binding.rvCatalog.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)
                ?.scrollToPositionWithOffset(0, 0)
                ?: binding.rvCatalog.scrollToPosition(0)
        }
    }

    private fun applyReadyCatalog(request: CatalogFilter, ready: List<VodItem>, pinTop: Boolean) {
        if (filter !== request) return
        val lockToken = activeLockToken
        catalogAdapter.submit(ready, expectedToken = lockToken) {
            if (pinTop && pinTopPending && filter === request) {
                (binding.rvCatalog.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)
                    ?.scrollToPositionWithOffset(0, 0)
            }
        }
    }

    private suspend fun submitCatalog(
        request: CatalogFilter,
        cards: List<VodItem>,
        previous: List<VodItem>? = null,
        cacheTarget: VodCategory? = null,
    ): List<VodItem> {
        val combine = request.combine
        val sort = if (!request.search) repository.sortMode else null
        // 在背景排序前先取得當前快取版本，避免排序期間快取被置換而將舊排序寫到新頁面上
        val snapshotCacheVersion = if (cacheTarget != null && previous == null && sort != null) {
            repository.getCatalogCacheVersion(cacheTarget, request.site, request.yearFilter)
        } else {
            0L
        }
        if (combine) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            // 僅讀取已建立的雜湊 sidecar，不在切頁當下解碼原圖
            val deadline = android.os.SystemClock.elapsedRealtime() + 20L
            for (card in cards) {
                if (android.os.SystemClock.elapsedRealtime() >= deadline) break
                imageLoader.restoreFingerprint(card.posterUrl)
            }
        }
        val ready = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val merger = repository.catalogMerger
            val items = if (previous == null) cards else merger.mergePages(previous, cards, combine)
            val grouped = if (combine) merger.mergePosters(items, imageLoader::fingerprint, imageLoader::thumbnail) else items
            sort?.sort(grouped) ?: grouped
        }
        currentCoroutineContext().ensureActive()
        request.requireCurrent(filter)
        if (cacheTarget != null && previous == null && sort != null && snapshotCacheVersion > 0L) {
            currentCacheVersion = snapshotCacheVersion
            repository.putPreparedCatalog(cacheTarget, request.site, request.yearFilter, sort, ready, expectedVersion = snapshotCacheVersion)
        }
        val shouldPinTop = previous == null && pinTopPending
        if (previous != null || ready != catalogAdapter.submitted || !catalogAdapter.isCommittedSameAs(ready)) {
            applyReadyCatalog(request, ready, shouldPinTop)
        } else {
            // 清單與實際已顯示內容皆相同（如單站重搜同關鍵字）時直接解除本請求的鎖
            catalogAdapter.unlockInteraction(activeLockToken)
            if (shouldPinTop) {
                (binding.rvCatalog.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)
                    ?.scrollToPositionWithOffset(0, 0)
            }
        }
        return ready
    }

    fun search(trimmed: String, request: CatalogFilter, forceRefresh: Boolean = false) {
        begin(request)
        showBrowseLoading("正在跨站搜尋「$trimmed」…")

        catalogJob = lifecycleScope.launch {
            try {
                val page = repository.search(trimmed, request.site, forceRefresh = forceRefresh) { partial ->
                    request.requireCurrent(filter)
                    submitCatalog(request, partial.items)
                    hideBrowseOverlay()
                    binding.tvBrowseStatus.text = context.getString(R.string.tv_loading, context.getString(R.string.tv_count, catalogAdapter.currentCount()))
                }
                submitCatalog(request, page.items)
                nextPageUrls = page.nextPageUrls
                page.items.mapNotNull { it.year.toIntOrNull() }.maxOrNull()?.let {
                    refreshYearOptionsIfNeeded(it)
                }
                if (page.items.isEmpty()) {
                    showEmptySearchState(trimmed, request, page)
                } else {
                    hideBrowseOverlay()
                }
                finishCatalogLoad(request, page)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                request.requireCurrent(filter)
                // 搜尋失敗時清空舊關鍵字卡片，避免新標題底下殘留舊結果或誤觸舊影片
                applyReadyCatalog(request, emptyList(), pinTop = true)
                binding.tvBrowseStatus.text = buildBrowseCountText(0, emptyList())
                showBrowseMessage(context.getString(R.string.vod_load_error), true)
            }
        }
    }

    fun category(selectedCategory: VodCategory, categoryTitle: String, forceRefresh: Boolean, request: CatalogFilter) {
        begin(request, scrollTopNow = false)
        catalogJob = lifecycleScope.launch {
            var hasRenderedCached = false
            try {
                // 1. 優先讀取記憶體／磁碟快取秒出畫面；已合併排序的結果直接提交，零重算
                if (!forceRefresh) {
                    val cached = repository.loadCachedCategorySnapshot(
                        category = selectedCategory,
                        siteFilter = request.site,
                        yearFilter = request.yearFilter,
                    )
                    if (cached != null && cached.page.items.isNotEmpty()) {
                        currentCacheVersion = cached.version
                        val prepared = cached.preparedItems
                        if (prepared != null && prepared.isNotEmpty()) {
                            applyReadyCatalog(request, prepared, pinTop = true)
                            schedulePosterRemerge()
                        } else {
                            submitCatalog(request, cached.page.items, cacheTarget = selectedCategory)
                        }
                        hasRenderedCached = true
                        nextPageUrls = cached.page.nextPageUrls
                        hideBrowseOverlay()
                        notifyInitialCatalogReady()
                        if (!cached.needsRevalidate) {
                            binding.tvBrowseStatus.text = buildBrowseCountText(
                                catalogAdapter.currentCount(),
                                cached.page.failedSites,
                            )
                            return@launch
                        }
                        binding.tvBrowseStatus.text = context.getString(R.string.tv_refresh, context.getString(R.string.tv_count, catalogAdapter.currentCount()))
                    }
                }

                if (!hasRenderedCached) {
                    (binding.rvCatalog.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)
                        ?.scrollToPositionWithOffset(0, 0)
                        ?: binding.rvCatalog.scrollToPosition(0)
                    showBrowseLoading(context.getString(R.string.vod_loading))
                }

                // 2. 已有快取時關閉 onPartialResult，避免背景更新過程中反覆整頁重刷閃動
                val onPartial: (suspend (com.aladdin.tv.vod.model.VodCatalogPage) -> Unit)? =
                    if (hasRenderedCached) null else { partial ->
                        request.requireCurrent(filter)
                        submitCatalog(request, partial.items)
                        hideBrowseOverlay()
                        notifyInitialCatalogReady()
                        binding.tvBrowseStatus.text = context.getString(R.string.tv_loading, context.getString(R.string.tv_count, catalogAdapter.currentCount()))
                    }
                val page = repository.loadCategory(
                    category = selectedCategory,
                    siteFilter = request.site,
                    yearFilter = request.yearFilter,
                    forceRefresh = forceRefresh,
                    onPartialResult = onPartial,
                )

                request.requireCurrent(filter)
                if (page.items.isEmpty() && hasRenderedCached) {
                    // 網路異常或全站暫時失敗時保留已顯示的舊快取，不洗白畫面
                    pendingLoadMore = false
                    binding.btnLoadMore.visibility = if (nextPageUrls.isNotEmpty()) View.VISIBLE else View.GONE
                    binding.btnLoadMore.setText(R.string.vod_load_more)
                    binding.tvBrowseStatus.text = buildBrowseCountText(catalogAdapter.currentCount(), page.failedSites)
                    return@launch
                }

                submitCatalog(request, page.items, cacheTarget = selectedCategory)
                nextPageUrls = page.nextPageUrls
                page.items.mapNotNull { it.year.toIntOrNull() }.maxOrNull()?.let {
                    refreshYearOptionsIfNeeded(it)
                }
                if (page.items.isEmpty()) {
                    val hint = if (request.siteCount == 0 || page.failedSites.isNotEmpty()) {
                        "目前暫時無法載入，請稍後重試。"
                    } else if (request.yearFilter != null) {
                        "目前找不到「$categoryTitle」作品，請切換其他年份或改選「全部」。"
                    } else {
                        context.getString(R.string.vod_empty_list)
                    }
                    showBrowseMessage(hint, page.failedSites.isNotEmpty())
                } else {
                    hideBrowseOverlay()
                }
                finishCatalogLoad(request, page)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                request.requireCurrent(filter)
                if (!hasRenderedCached) {
                    applyReadyCatalog(request, emptyList(), pinTop = true)
                    binding.tvBrowseStatus.text = buildBrowseCountText(0, emptyList())
                    showBrowseMessage(context.getString(R.string.vod_load_error), true)
                } else {
                    catalogAdapter.unlockInteraction(activeLockToken)
                }
            }
        }
    }

    fun loadMoreCatalog(allowDuringCatalogFinish: Boolean = false) {
        val request = filter ?: return
        if (!allowDuringCatalogFinish && catalogJob?.isActive == true) {
            pendingLoadMore = true
            binding.btnLoadMore.text = "仍在整理…"
            binding.btnLoadMore.visibility = View.VISIBLE
            return
        }
        if (isLoadingMore || nextPageUrls.isEmpty()) return
        binding.btnLoadMore.text = context.getString(R.string.vod_loading)
        val targets = nextPageUrls
        val emptySearchContinuation = request.search && catalogAdapter.currentCount() == 0
        if (emptySearchContinuation) {
            showBrowseLoading("正在繼續搜尋「${request.keyword.orEmpty()}」下一頁…")
        }

        loadMoreJob = lifecycleScope.launch {
            try {
                val page = repository.loadMore(
                    nextPageUrls = targets,
                    isSearch = request.search,
                    deduplicateTitles = request.combine,
                    yearFilter = request.yearFilter,
                    categoryFilter = if (request.search) null else request.category,
                    searchKeyword = if (request.search) request.keyword else null,
                )
                hasLoadedMore = true
                val merged = submitCatalog(request, page.items, previous = catalogAdapter.submitted)
                nextPageUrls = page.nextPageUrls
                if (request.search && merged.isEmpty()) {
                    showEmptySearchState(request.keyword.orEmpty(), request, page)
                } else {
                    hideBrowseOverlay()
                }
                binding.btnLoadMore.text = context.getString(
                    if (page.items.isEmpty() && page.failedSites.isNotEmpty()) R.string.vod_retry else R.string.vod_load_more
                )
                binding.btnLoadMore.visibility =
                    if (nextPageUrls.isNotEmpty() && merged.isNotEmpty()) View.VISIBLE else View.GONE
                binding.tvBrowseStatus.text = buildBrowseCountText(merged.size, page.failedSites)
                if (request.combine && remergePending.compareAndSet(true, false)) {
                    schedulePosterRemerge()
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                request.requireCurrent(filter)
                if (emptySearchContinuation) {
                    showBrowseMessage("載入下一頁失敗，請重試繼續搜尋。", true)
                    binding.btnBrowseRetry.text = "繼續搜尋"
                } else {
                    binding.btnLoadMore.text = context.getString(R.string.vod_retry)
                    binding.btnLoadMore.visibility = View.VISIBLE
                }
            }
        }
    }

    /** 連網恢復時若前景正停留在不完整分類，靜默補抓一次（保留現有卡片與焦點，15 秒內不重複觸發）。 */
    fun refreshIncompleteCategoryInPlace() {
        val request = filter ?: return
        val category = request.category ?: return
        if (request.search || loading || isLoadingMore || hasLoadedMore) return
        if (autoRevalidateJob?.isActive == true) return
        if (!repository.hasIncompleteCategoryCache(category, request.site, request.yearFilter)) return
        val now = android.os.SystemClock.elapsedRealtime()
        if (lastAutoRevalidateAtMs > 0L && now - lastAutoRevalidateAtMs < 15_000L) return
        lastAutoRevalidateAtMs = now
        autoRevalidateJob = lifecycleScope.launch {
            try {
                val page = repository.loadCategory(
                    category = category,
                    siteFilter = request.site,
                    yearFilter = request.yearFilter,
                    forceRefresh = false,
                    onPartialResult = null,
                )
                request.requireCurrent(filter)
                if (page.items.isEmpty()) return@launch
                val ready = submitCatalog(request, page.items, cacheTarget = category)
                nextPageUrls = page.nextPageUrls
                binding.tvBrowseStatus.text = buildBrowseCountText(ready.size, page.failedSites)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 背景自癒失敗時保留既有畫面，不彈出錯誤覆蓋層
            }
        }
    }

    private fun showEmptySearchState(
        trimmed: String,
        request: CatalogFilter,
        page: com.aladdin.tv.vod.model.VodCatalogPage,
    ) {
        if (page.nextPageUrls.isNotEmpty()) {
            showBrowseMessage("本頁無符合「$trimmed」的作品，仍有下一頁可繼續搜尋。", true)
            binding.btnBrowseRetry.text = "繼續搜尋"
            return
        }
        val hint = if (page.failedSites.isNotEmpty()) {
            "部分來源無法搜尋或需要驗證，請重試或切換來源。"
        } else if (request.siteCount == 0) {
            "目前啟用的來源不支援搜尋，請到設定調整。"
        } else if (request.site?.supportsSearch == false) {
            "${request.site.displayName} 不支援站內搜尋，請切換「全部來源」搜尋。"
        } else {
            "找不到「$trimmed」相關作品，請嘗試縮短關鍵字或切換來源。"
        }
        showBrowseMessage(hint, true)
        binding.btnBrowseRetry.setText(R.string.vod_retry)
    }

    private fun buildBrowseCountText(count: Int, failedSites: List<VodSite>): String {
        val base = context.getString(R.string.tv_count, count)
        return if (count > 0 && failedSites.isNotEmpty()) "$base · 部分來源未更新" else base
    }

    private fun showBrowseLoading(message: String) {
        binding.browseStateOverlay.visibility = View.VISIBLE
        binding.browseProgress.visibility = View.VISIBLE
        binding.tvBrowseEmpty.text = message
        binding.btnBrowseRetry.visibility = View.GONE
    }
    private fun hideBrowseOverlay() {
        binding.browseStateOverlay.visibility = View.GONE
    }
}
