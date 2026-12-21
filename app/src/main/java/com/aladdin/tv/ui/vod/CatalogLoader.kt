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
) {
    val yearFilter get() = if (search) null else year
    val combine get() = site == null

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
    private var nextPageUrls: List<Pair<VodSite, String>> = emptyList()
    private var filter: CatalogFilter? = null
    private var pinTopPending = false
    val loading get() = catalogJob?.isActive == true
    val isLoadingMore get() = loadMoreJob?.isActive == true
    val hasMore get() = nextPageUrls.isNotEmpty()

    fun releasePinTop() {
        pinTopPending = false
    }

    fun cancel() {
        catalogJob?.cancel()
        loadMoreJob?.cancel()
        catalogJob = null
        loadMoreJob = null
        filter = null
        nextPageUrls = emptyList()
        pinTopPending = false
    }

    private fun begin(request: CatalogFilter) {
        cancel()
        filter = request
        pinTopPending = true
        binding.btnLoadMore.setText(R.string.vod_load_more)
        binding.btnClearHistory.visibility = View.GONE
        binding.btnLoadMore.visibility = View.GONE
        (binding.rvCatalog.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)
            ?.scrollToPositionWithOffset(0, 0)
            ?: binding.rvCatalog.scrollToPosition(0)
    }

    private suspend fun submitCatalog(request: CatalogFilter, cards: List<VodItem>, previous: List<VodItem>? = null) {
        val combine = request.combine
        val sort = if (!request.search) repository.sortMode else null
        if (combine) kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            // Bound first-paint latency on slow TV storage.
            val deadline = android.os.SystemClock.elapsedRealtime() + 60L
            for (card in cards) {
                if (android.os.SystemClock.elapsedRealtime() >= deadline) break
                imageLoader.restoreFingerprint(card.posterUrl)
            }
        }
        val ready = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            val merger = repository.catalogMerger
            val items = if (previous == null) cards else merger.mergePages(previous, cards, combine)
            val grouped = if (combine) merger.mergePosters(items, imageLoader::fingerprint) else items
            sort?.sort(grouped) ?: grouped
        }
        currentCoroutineContext().ensureActive()
        request.requireCurrent(filter)
        val shouldPinTop = previous == null && pinTopPending
        catalogAdapter.submit(ready) {
            if (shouldPinTop && pinTopPending && filter === request) {
                (binding.rvCatalog.layoutManager as? androidx.recyclerview.widget.GridLayoutManager)
                    ?.scrollToPositionWithOffset(0, 0)
            }
        }
    }

    fun search(trimmed: String, request: CatalogFilter) {
        begin(request)
        showBrowseLoading("正在跨站搜尋「$trimmed」…")

        catalogJob = lifecycleScope.launch {
            try {
                val page = repository.search(trimmed, request.site) { partial ->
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
                } else {
                    hideBrowseOverlay()
                }
                binding.btnLoadMore.visibility = View.GONE
                binding.tvBrowseStatus.text = buildBrowseCountText(request, catalogAdapter.currentCount(), page.failedSites)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                request.requireCurrent(filter)
                showBrowseMessage(context.getString(R.string.vod_load_error), true)
            }
        }
    }

    fun category(selectedCategory: VodCategory, categoryTitle: String, forceRefresh: Boolean, request: CatalogFilter) {
        begin(request)
        catalogJob = lifecycleScope.launch {
            var hasRenderedCached = false
            try {
                // 1. 優先讀取記憶體／磁碟快取秒出畫面，避免每次切頁或冷啟動都轉圈等待
                if (!forceRefresh) {
                    val cached = repository.loadCachedCategorySnapshot(
                        category = selectedCategory,
                        siteFilter = request.site,
                        yearFilter = request.yearFilter,
                    )
                    if (cached != null && cached.page.items.isNotEmpty()) {
                        submitCatalog(request, cached.page.items)
                        hasRenderedCached = true
                        nextPageUrls = cached.page.nextPageUrls
                        hideBrowseOverlay()
                        notifyInitialCatalogReady()
                        if (!cached.needsRevalidate) {
                            binding.tvBrowseStatus.text = buildBrowseCountText(request,
                                catalogAdapter.currentCount(),
                                cached.page.failedSites,
                            )
                            return@launch
                        }
                        binding.tvBrowseStatus.text = context.getString(R.string.tv_refresh, context.getString(R.string.tv_count, catalogAdapter.currentCount()))
                    }
                }

                if (!hasRenderedCached) {
                    showBrowseLoading(context.getString(R.string.vod_loading))
                }

                // 2. 背景／即時併發抓最新清單（有快取時全程不擋轉圈，完成後平滑替換）
                val page = repository.loadCategory(
                    category = selectedCategory,
                    siteFilter = request.site,
                    yearFilter = request.yearFilter,
                    forceRefresh = forceRefresh,
                ) { partial ->
                    request.requireCurrent(filter)
                    if (!hasRenderedCached || partial.items.size >= catalogAdapter.currentCount()) {
                        submitCatalog(request, partial.items)
                        hideBrowseOverlay()
                        notifyInitialCatalogReady()
                        binding.tvBrowseStatus.text = context.getString(R.string.tv_loading, context.getString(R.string.tv_count, catalogAdapter.currentCount()))
                    }
                }

                request.requireCurrent(filter)
                if (page.items.isEmpty() && hasRenderedCached) {
                    // 網路異常或全站暫時失敗時保留已顯示的舊快取，不洗白畫面
                    binding.tvBrowseStatus.text = buildBrowseCountText(request, catalogAdapter.currentCount(), page.failedSites)
                    return@launch
                }

                submitCatalog(request, page.items)
                nextPageUrls = page.nextPageUrls
                page.items.mapNotNull { it.year.toIntOrNull() }.maxOrNull()?.let {
                    refreshYearOptionsIfNeeded(it)
                }
                if (page.items.isEmpty()) {
                    val hint = if (request.siteCount == 0) {
                        "已啟用的來源不支援這個分類或年份，請改選全部年份或調整來源。"
                    } else if (page.failedSites.isNotEmpty()) {
                        "部分來源無法連線或解析，請重試或切換來源。"
                    } else if (request.site != null) {
                        "${request.site.displayName} 目前無「$categoryTitle」作品，請改選「全部來源」或調整年份。"
                    } else if (request.yearFilter != null && page.failedSites.isEmpty()) {
                        "目前找不到「$categoryTitle」作品，請切換其他年份或改選「全部」。"
                    } else {
                        context.getString(R.string.vod_empty_list)
                    }
                    showBrowseMessage(hint, page.failedSites.isNotEmpty())
                } else {
                    hideBrowseOverlay()
                }
                binding.btnLoadMore.visibility = View.GONE
                binding.tvBrowseStatus.text = buildBrowseCountText(request, catalogAdapter.currentCount(), page.failedSites)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                request.requireCurrent(filter)
                if (!hasRenderedCached) {
                    showBrowseMessage(context.getString(R.string.vod_load_error), true)
                }
            }
        }
    }

    fun loadMoreCatalog() {
        val request = filter ?: return
        if (isLoadingMore || nextPageUrls.isEmpty() || catalogJob?.isActive == true) return
        binding.btnLoadMore.text = context.getString(R.string.vod_loading)
        val targets = nextPageUrls

        loadMoreJob = lifecycleScope.launch {
            try {
                val page = repository.loadMore(
                    nextPageUrls = targets,
                    isSearch = request.search,
                    deduplicateTitles = request.combine,
                    yearFilter = request.yearFilter,
                )
                submitCatalog(request, page.items, previous = catalogAdapter.submitted)
                nextPageUrls = page.nextPageUrls
                binding.btnLoadMore.text = context.getString(
                    if (page.items.isEmpty() && page.failedSites.isNotEmpty()) R.string.vod_retry else R.string.vod_load_more
                )
                binding.btnLoadMore.visibility = if (nextPageUrls.isNotEmpty()) View.VISIBLE else View.GONE
                binding.tvBrowseStatus.text = buildBrowseCountText(request, catalogAdapter.currentCount(), page.failedSites)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                request.requireCurrent(filter)
                binding.btnLoadMore.text = context.getString(R.string.vod_load_more)
            }
        }
    }

    private fun buildBrowseCountText(request: CatalogFilter, count: Int, failedSites: List<VodSite>): String {
        val base = if (request.yearFilter != null) {
            context.getString(R.string.tv_year, context.getString(R.string.tv_count, count), request.siteCount)
        } else context.getString(R.string.tv_count, count)
        if (failedSites.isEmpty()) return base
        val failedNames = failedSites.joinToString("/") { it.shortName }
        return "$base（$failedNames 異常）"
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
