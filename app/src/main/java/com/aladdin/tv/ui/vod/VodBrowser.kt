package com.aladdin.tv.ui.vod

import android.app.UiModeManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aladdin.tv.R
import com.aladdin.tv.databinding.ActivityVodBrowserBinding
import com.aladdin.tv.databinding.DialogVodSearchBinding
import com.aladdin.tv.util.SystemUiUtils
import com.aladdin.tv.vod.data.VodRepository
import com.aladdin.tv.vod.model.VodCategory
import com.aladdin.tv.vod.model.VodDetail
import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.VodItem
import com.aladdin.tv.vod.model.VodMainSection
import com.aladdin.tv.vod.model.VodPlaySource
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.model.VodThemeMode
import com.aladdin.tv.vod.model.VodUiMode
import com.aladdin.tv.vod.model.VodWatchHistoryItem
import com.aladdin.tv.vod.network.VodHttpClient
import com.aladdin.tv.vod.network.VodImageLoader
import com.aladdin.tv.vod.parser.VodExtractedStream
import com.aladdin.tv.vod.parser.VodSiteParser
import com.aladdin.tv.vod.parser.VodStreamExtractor
import com.aladdin.tv.vod.ui.VodChipAdapter
import com.aladdin.tv.vod.ui.VodChipItem
import com.aladdin.tv.vod.ui.VodEpisodeAdapter
import com.aladdin.tv.vod.ui.VodNativePlayerController
import com.aladdin.tv.vod.ui.VodNavRailAdapter
import com.aladdin.tv.vod.ui.VodPlaySourceAdapter
import com.aladdin.tv.vod.ui.VodPlaybackSnapshot
import com.aladdin.tv.vod.ui.VodPosterAdapter
import com.aladdin.tv.vod.ui.VodSettingsController
import com.aladdin.tv.vod.ui.VodWebPlayerController
import com.aladdin.tv.vod.ui.VodYearRailAdapter
import com.aladdin.tv.vod.update.VodAppVersionInfo
import com.aladdin.tv.vod.update.VodUpdateController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.Calendar

class VodBrowser : AppCompatActivity() {

    private enum class ScreenMode { BROWSE, DETAIL, PLAYER }
    private enum class BrowseMode { CATEGORY, SEARCH, FAVORITES, HISTORY }

    private companion object {
        const val NAV_SEARCH_ID = "nav_search"
        const val NAV_FAVORITES_ID = "nav_favorites"
        const val NAV_HISTORY_ID = "nav_history"
        const val EPISODE_PAGE_SIZE = 40
        const val SPLASH_MIN_DURATION_MS = 850L
        const val SPLASH_MAX_DURATION_MS = 1900L
        val SPEED_STEPS = floatArrayOf(1.0f, 1.25f, 1.5f, 2.0f)
        var hasShownLaunchSplash: Boolean = false
    }

    private lateinit var binding: ActivityVodBrowserBinding
    private lateinit var httpClient: VodHttpClient
    private lateinit var imageLoader: VodImageLoader
    private lateinit var repository: VodRepository
    private lateinit var playerController: VodWebPlayerController
    private lateinit var nativePlayerController: VodNativePlayerController
    private lateinit var updateController: VodUpdateController
    private lateinit var settingsController: VodSettingsController

    private lateinit var navRailAdapter: VodNavRailAdapter
    private lateinit var yearRailAdapter: VodYearRailAdapter
    private lateinit var subCategoryAdapter: VodChipAdapter
    private lateinit var siteAdapter: VodChipAdapter
    private lateinit var catalogAdapter: VodPosterAdapter
    private lateinit var detailAltSiteAdapter: VodChipAdapter
    private lateinit var detailSourceAdapter: VodChipAdapter
    private lateinit var detailEpisodeRangeAdapter: VodChipAdapter
    private lateinit var detailEpisodeAdapter: VodEpisodeAdapter
    private lateinit var playerSourceAdapter: VodPlaySourceAdapter
    private lateinit var playerEpisodeAdapter: VodEpisodeAdapter

    private var isTvUi: Boolean = false
    private var isLargeTvDisplay: Boolean = false

    private var screenMode = ScreenMode.BROWSE
    private var browseMode = BrowseMode.CATEGORY
    private var selectedSection = VodMainSection.DRAMA
    private var selectedCategory = VodCategory.TW_DRAMA
    private var activeSubCategories: List<VodCategory> = emptyList()
    private var activeSiteOptions: List<VodSite> = emptyList()
    private var yearOptions: List<String> = emptyList()
    private var selectedSiteFilter: VodSite? = null
    private var selectedYear: String? = null
    private var activeSearchKeyword: String = ""
    private var nextPageUrls: Map<VodSite, String> = emptyMap()
    private var isLoadingMore = false
    private var lastBackExitMs: Long = 0L
    private var lastFocusedCatalogPos: Int = 0
    private var catalogColumns: Int = 4

    private var currentDetailItem: VodItem? = null
    private var currentDetailSiteGroup: List<VodItem> = emptyList()
    private var currentDetail: VodDetail? = null
    private var selectedDetailLineIndex = 0
    private var selectedEpisodeRangeIndex = 0
    private var episodesDescending = false

    private var currentPlayingEpisode: VodEpisode? = null
    private var currentPlaySources: List<VodPlaySource> = emptyList()
    private var currentPlaySourceIndex = 0
    private val triedSourceIndices = LinkedHashSet<Int>()
    private var speedIndex = 0

    private var catalogJob: Job? = null
    private var loadMoreJob: Job? = null
    private var detailJob: Job? = null
    private var playSourcesJob: Job? = null
    private var streamExtractJob: Job? = null
    private var prefetchNextEpJob: Job? = null
    private var isNativePlayerActive: Boolean = false
    private var currentActiveSource: VodPlaySource? = null
    private var currentResumeSec: Int = 0
    private var currentNativeAttemptedWebFallback: Boolean = false
    private var hideControlsJob: Job? = null
    private var statusPillHideJob: Job? = null
    private var osdHideJob: Job? = null
    private var osdRefreshJob: Job? = null
    private var remoteSeekCommitJob: Job? = null
    private var isUserDraggingSeekBar: Boolean = false
    private var lastOsdDurationSec: Int = 0
    private var remoteScrubTargetSec: Int = -1
    private var remoteScrubStreak: Int = 0
    private var remoteScrubDirection: Int = 0
    private var remoteScrubLastPressMs: Long = 0L
    private var autoNextJob: Job? = null
    private var backgroundWarmupJob: Job? = null
    private var splashDismissJob: Job? = null
    private var splashShownAtMs: Long = 0L
    private var splashDismissed: Boolean = true
    private var isActivityResumed: Boolean = false
    private var drawerReturnFocusView: View? = null
    private var activeDialog: AlertDialog? = null

    private fun showManagedDialog(dialog: AlertDialog) {
        if (isFinishing || isDestroyed) return
        activeDialog?.let { prev ->
            if (prev.isShowing) runCatching { prev.dismiss() }
        }
        activeDialog = dialog
        dialog.show()
    }

    private fun dismissManagedDialog() {
        activeDialog?.let { prev ->
            if (prev.isShowing) runCatching { prev.dismiss() }
        }
        activeDialog = null
    }

    private var warmupDoneCount: Int = 0
    private var warmupTotalCount: Int = VodCategory.entries.size
    private var warmupCurrentLabel: String = ""
    private var warmupCompleted: Boolean = false
    private var lastWarmupCompletedAtMs: Long = 0L
    private var observedMaxYear: Int = 0
    private val warmupRefreshIntervalMs: Long = 60L * 60L * 1000L

    override fun onCreate(savedInstanceState: Bundle?) {
        // 先套用已儲存的深色／淺色／跟隨系統主題，避免畫面閃爍
        applyThemeModeDelegate(VodRepository.readSavedThemeMode(this))

        super.onCreate(savedInstanceState)

        httpClient = VodHttpClient(cacheDir)
        repository = VodRepository(this, httpClient)

        isLargeTvDisplay = detectHardwareTvOrLargeScreen()
        isTvUi = resolveIsTvUi(repository.getUiMode())
        applyOrientationForCurrentMode()

        binding = ActivityVodBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        SystemUiUtils.hideSystemBars(window)

        imageLoader = VodImageLoader(httpClient, cacheDir, lifecycleScope)
        playerController = VodWebPlayerController(
            context = this,
            webHost = binding.playerWebHost,
            fullscreenHost = binding.playerFullscreenHost,
            onProgressChanged = { progress ->
                if (progress in 1..99) {
                    binding.playerLoadProgress.visibility = View.VISIBLE
                    binding.playerLoadProgress.progress = progress
                } else {
                    binding.playerLoadProgress.visibility = View.GONE
                }
            },
            onFullscreenChanged = { inFullscreen ->
                if (inFullscreen) {
                    hidePlayerControls(showSmallButton = false)
                } else {
                    showPlayerControls()
                }
            },
            onSourceStalled = { reason ->
                handleSourceStalled(reason)
            },
            onPlaybackStarted = {
                hidePlayerStatusPill()
                prefetchNextEpisodeIfAvailable()
                if (binding.playerTopBar.visibility == View.VISIBLE && isNativePlayerActive) {
                    showNativeBottomControls()
                }
            },
            onPlaybackEnded = {
                handleEpisodePlaybackEnded()
            },
            onPlaybackProgress = { snap ->
                saveCurrentPlaybackProgress(snap)
            },
            onPlaybackResumed = { resumedSec ->
                showPlayerStatusPill("已從 ${formatDurationSec(resumedSec)} 繼續播放", autoDismissMs = 2800L)
            },
            onStreamSniffed = { sniffedStream ->
                promoteSniffedStreamToNative(sniffedStream)
            },
        )
        nativePlayerController = VodNativePlayerController(
            context = this,
            host = binding.playerNativeHost,
            onPlaybackStarted = {
                hidePlayerStatusPill()
                prefetchNextEpisodeIfAvailable()
                if (binding.playerTopBar.visibility == View.VISIBLE && isNativePlayerActive) {
                    showNativeBottomControls()
                }
            },
            onPlaybackEnded = {
                handleEpisodePlaybackEnded()
            },
            onPlaybackProgress = { snap ->
                saveCurrentPlaybackProgress(snap)
            },
            onPlaybackResumed = { resumedSec ->
                showPlayerStatusPill("已從 ${formatDurationSec(resumedSec)} 繼續播放", autoDismissMs = 2800L)
            },
            onPlaybackError = { reason ->
                handleNativePlaybackError(reason)
            },
            onSurfaceTapped = {
                if (binding.playerSourceDrawer.visibility == View.VISIBLE ||
                    binding.playerEpisodeDrawer.visibility == View.VISIBLE
                ) {
                    closePlayerDrawers(restoreTopBar = false)
                } else if (binding.playerTopBar.visibility == View.VISIBLE) {
                    hidePlayerControls(showSmallButton = true)
                } else {
                    showPlayerControls()
                }
            },
            onBufferingChanged = { buffering ->
                if (screenMode == ScreenMode.PLAYER && isNativePlayerActive) {
                    if (buffering) {
                        showPlayerStatusPill("緩衝中…", autoDismissMs = 0L)
                    } else if (binding.tvPlayerStatusPill.text == "緩衝中…") {
                        hidePlayerStatusPill()
                    }
                }
            },
        )
        updateController = VodUpdateController(this) { remote ->
            renderUpdateButtonState(remote)
        }
        settingsController = VodSettingsController(
            activity = this,
            repository = repository,
            updateController = updateController,
            isTvUiProvider = { isTvUi },
            warmupSummaryProvider = { buildWarmupSummaryText() },
            cacheSizeBytesProvider = { httpClient.cacheSizeBytes() + imageLoader.diskCacheSizeBytes() },
            showManagedDialog = { showManagedDialog(it) },
            onApplyThemeMode = { applyThemeModeDelegate(it) },
            onRestartWarmup = { startBackgroundWarmup(initialDelayMs = 0L) },
            onClearAllCache = {
                backgroundWarmupJob?.cancel()
                warmupDoneCount = 0
                warmupCompleted = false
                imageLoader.clearMemoryOnly()
                repository.clearMemoryCache()
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    imageLoader.clearDiskOnly()
                    httpClient.clearCache()
                }
            },
            onRecordsChanged = {
                when (browseMode) {
                    BrowseMode.FAVORITES -> showFavorites()
                    BrowseMode.HISTORY -> showWatchHistory()
                    else -> Unit
                }
            },
        )

        refreshYearOptionsIfNeeded()

        setupDualUiChrome()
        setupBrowseUi()
        setupDetailUi()
        setupPlayerUi()
        setupBackHandler()
        applyResponsiveLayout()

        showLaunchSplashIfNeeded()
        loadCategoryCatalog(forceRefresh = false)
        updateController.onCreate()
        startBackgroundWarmup(initialDelayMs = 1500L)
    }

    private fun showLaunchSplashIfNeeded() {
        if (hasShownLaunchSplash) return
        hasShownLaunchSplash = true
        splashDismissed = false
        splashShownAtMs = System.currentTimeMillis()

        binding.tvSplashVersion.text = updateController.getVersionSummaryText()
        binding.vodSplashOverlay.alpha = 1f
        binding.vodSplashOverlay.scaleX = 1f
        binding.vodSplashOverlay.scaleY = 1f
        binding.vodSplashOverlay.visibility = View.VISIBLE
        binding.vodSplashOverlay.setOnClickListener {
            dismissLaunchSplash(immediate = true)
        }

        val d = resources.displayMetrics.density
        binding.vodSplashContent.alpha = 0f
        binding.vodSplashContent.scaleX = 0.88f
        binding.vodSplashContent.scaleY = 0.88f
        binding.vodSplashContent.translationY = 16f * d
        binding.vodSplashContent.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(420L)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()

        binding.vodSplashGlow.scaleX = 0.85f
        binding.vodSplashGlow.scaleY = 0.85f
        binding.vodSplashGlow.animate()
            .scaleX(1.08f)
            .scaleY(1.08f)
            .setDuration(900L)
            .setInterpolator(android.view.animation.DecelerateInterpolator())
            .start()

        splashDismissJob?.cancel()
        splashDismissJob = lifecycleScope.launch {
            delay(SPLASH_MAX_DURATION_MS)
            dismissLaunchSplash(immediate = false)
        }
    }

    private fun notifyInitialCatalogReady() {
        if (splashDismissed) return
        val elapsed = System.currentTimeMillis() - splashShownAtMs
        val remaining = (SPLASH_MIN_DURATION_MS - elapsed).coerceAtLeast(0L)
        splashDismissJob?.cancel()
        splashDismissJob = lifecycleScope.launch {
            if (remaining > 0L) delay(remaining)
            dismissLaunchSplash(immediate = false)
        }
    }

    private fun dismissLaunchSplash(immediate: Boolean) {
        if (splashDismissed) return
        splashDismissed = true
        splashDismissJob?.cancel()
        if (immediate) {
            binding.vodSplashOverlay.animate().cancel()
            binding.vodSplashOverlay.visibility = View.GONE
            return
        }
        binding.vodSplashOverlay.animate()
            .alpha(0f)
            .scaleX(1.03f)
            .scaleY(1.03f)
            .setDuration(260L)
            .withEndAction {
                binding.vodSplashOverlay.visibility = View.GONE
            }
            .start()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyResponsiveLayout()
        SystemUiUtils.hideSystemBars(window)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            SystemUiUtils.hideSystemBars(window)
        }
    }

    // ==================== 雙 UI 模式（TV Box 10-foot / 手機觸控自適應） ====================

    private fun detectHardwareTvOrLargeScreen(): Boolean {
        val uiMode = (getSystemService(Context.UI_MODE_SERVICE) as? UiModeManager)?.currentModeType
        val isTelevision = uiMode == Configuration.UI_MODE_TYPE_TELEVISION
        val noTouch = !packageManager.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
        val largeScreen = resources.configuration.smallestScreenWidthDp >= 500
        return isTelevision || noTouch || largeScreen
    }

    private fun resolveIsTvUi(pref: VodUiMode): Boolean = when (pref) {
        VodUiMode.TV -> true
        VodUiMode.PHONE -> false
        VodUiMode.AUTO -> isLargeTvDisplay
    }

    private fun applyOrientationForCurrentMode() {
        requestedOrientation = if (isTvUi || screenMode == ScreenMode.PLAYER) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    private fun setupDualUiChrome() {
        val d = resources.displayMetrics.density
        if (isTvUi) {
            // TV Box 專用介面：左側導覽 + 2 欄年份直選，無底部列，無頂部輸入框
            binding.navRail.visibility = View.VISIBLE
            binding.navRailDivider.visibility = View.VISIBLE
            binding.phoneBottomNav.visibility = View.GONE
            binding.tvPhoneBrand.visibility = View.GONE
            binding.btnSearchOpen.visibility = View.GONE
            binding.btnYearFilter.visibility = View.GONE

            val railWidthDp = if (isLargeTvDisplay) 168f else 128f
            binding.navRail.layoutParams = binding.navRail.layoutParams.apply {
                width = (railWidthDp * d).toInt()
            }
            if (isLargeTvDisplay) {
                // 客廳 TV 預留 Overscan 安全邊距與 10-foot 大字體
                val hPad = (20f * d).toInt()
                val vPad = (14f * d).toInt()
                binding.browseContentPane.setPadding(hPad, vPad, hPad, vPad)
                binding.detailContainer.setPadding(hPad, vPad, hPad, vPad)
                binding.tvBrowseHeading.textSize = 20f
                binding.tvBrowseStatus.textSize = 14f
            } else {
                binding.tvBrowseHeading.textSize = 16f
            }
        } else {
            // 手機觸控介面：底部 5 鍵導覽 + 頂部搜尋與年份篩選 + 支援直向與橫向自動切換
            binding.navRail.visibility = View.GONE
            binding.navRailDivider.visibility = View.GONE
            binding.phoneBottomNav.visibility = View.VISIBLE
            binding.tvPhoneBrand.visibility = View.VISIBLE
            binding.btnSearchOpen.visibility = View.VISIBLE
            binding.tvBrowseHeading.textSize = 14f
        }
    }

    private fun applyResponsiveLayout() {
        val d = resources.displayMetrics.density
        val isPortrait = !isTvUi && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT

        // 1. 海報牆欄數自適應
        catalogColumns = calculateCatalogColumns()
        (binding.rvCatalog.layoutManager as? GridLayoutManager)?.spanCount = catalogColumns

        // 2. 篩選列：手機直向拆成兩排（上排子分類+年份、下排站點）；橫向與 TV 合併單排
        if (isPortrait) {
            binding.filterBarRow.orientation = LinearLayout.VERTICAL
            binding.filterBarDivider.visibility = View.GONE
            binding.subCategoryGroup.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { bottomMargin = (4f * d).toInt() }
            binding.rvSites.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            binding.tvBrowseHeading.visibility = View.GONE
        } else {
            binding.filterBarRow.orientation = LinearLayout.HORIZONTAL
            binding.filterBarDivider.visibility =
                if (browseMode == BrowseMode.CATEGORY) View.VISIBLE else View.GONE
            binding.subCategoryGroup.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            binding.rvSites.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f,
            )
            binding.tvBrowseHeading.visibility = View.VISIBLE
        }

        // 3. 詳情頁：手機直向改為上下佈局，橫向與 TV 維持左右雙欄
        (binding.rvDetailEpisodes.layoutManager as? GridLayoutManager)?.spanCount = calculateEpisodeColumns()
        if (isPortrait) {
            binding.detailContentSplit.orientation = LinearLayout.VERTICAL
            binding.detailLeftPane.orientation = LinearLayout.HORIZONTAL
            binding.detailLeftPane.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (148f * d).toInt(),
            ).apply { bottomMargin = (10f * d).toInt() }
            binding.detailPosterFrame.layoutParams = LinearLayout.LayoutParams(
                (96f * d).toInt(),
                (140f * d).toInt(),
            ).apply { marginEnd = (12f * d).toInt() }
            binding.detailMetaColumn.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                1f,
            )
            binding.detailRightPane.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
        } else {
            binding.detailContentSplit.orientation = LinearLayout.HORIZONTAL
            binding.detailLeftPane.orientation = LinearLayout.VERTICAL
            binding.detailLeftPane.layoutParams = LinearLayout.LayoutParams(
                (210f * d).toInt(),
                ViewGroup.LayoutParams.MATCH_PARENT,
            ).apply { marginEnd = (16f * d).toInt() }
            binding.detailPosterFrame.layoutParams = LinearLayout.LayoutParams(
                (132f * d).toInt(),
                (190f * d).toInt(),
            ).apply { gravity = android.view.Gravity.CENTER_HORIZONTAL }
            binding.detailMetaColumn.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f,
            )
            binding.detailRightPane.layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.MATCH_PARENT,
                1f,
            )
        }
    }

    private fun applyThemeModeDelegate(mode: VodThemeMode) {
        val nightMode = when (mode) {
            VodThemeMode.DARK -> AppCompatDelegate.MODE_NIGHT_YES
            VodThemeMode.LIGHT -> AppCompatDelegate.MODE_NIGHT_NO
            VodThemeMode.SYSTEM -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        }
        if (AppCompatDelegate.getDefaultNightMode() != nightMode) {
            AppCompatDelegate.setDefaultNightMode(nightMode)
        }
    }

    private fun refreshYearOptionsIfNeeded(candidateYear: Int? = null) {
        val currentYear = Calendar.getInstance().get(Calendar.YEAR).coerceAtLeast(2026)
        if (candidateYear != null && candidateYear in currentYear..(currentYear + 1) && candidateYear > observedMaxYear) {
            observedMaxYear = candidateYear
        }
        val topYear = maxOf(currentYear, observedMaxYear.coerceAtMost(currentYear + 1))
        val nextOptions = (0..10).map { (topYear - it).toString() }
        if (nextOptions == yearOptions) return

        yearOptions = nextOptions
        if (::yearRailAdapter.isInitialized) {
            val yearItems = buildList {
                add(VodChipItem("all", getString(R.string.vod_year_all_short)))
                yearOptions.forEach { add(VodChipItem(it, it)) }
            }
            val activeIdx = if (selectedYear == null) {
                0
            } else {
                val idx = yearOptions.indexOf(selectedYear)
                if (idx >= 0) idx + 1 else 0
            }
            yearRailAdapter.submit(yearItems, activeIndex = activeIdx)
        }
    }

    private fun startBackgroundWarmup(initialDelayMs: Long) {
        backgroundWarmupJob?.cancel()
        warmupDoneCount = 0
        warmupTotalCount = VodCategory.entries.size
        warmupCurrentLabel = ""
        warmupCompleted = false

        backgroundWarmupJob = lifecycleScope.launch {
            try {
                if (initialDelayMs > 0L) {
                    delay(initialDelayMs)
                }
                repository.warmupAllCategories(
                    shouldPause = { !isActivityResumed || screenMode == ScreenMode.PLAYER || catalogJob?.isActive == true },
                    prefetchPosterToDisk = { url, referer -> imageLoader.prefetchToDisk(url, referer) },
                    onYearObserved = { yr -> refreshYearOptionsIfNeeded(yr) },
                    onProgress = { done, total, label ->
                        warmupDoneCount = done
                        warmupTotalCount = total
                        warmupCurrentLabel = label
                    },
                )
                warmupCompleted = true
                lastWarmupCompletedAtMs = System.currentTimeMillis()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // 背景預抓失敗不干擾前景瀏覽
            }
        }
    }

    private fun buildWarmupSummaryText(): String = when {
        backgroundWarmupJob?.isActive == true -> {
            val label = warmupCurrentLabel.ifBlank { VodCategory.entries.first().label }
            getString(R.string.vod_warmup_running, warmupDoneCount, warmupTotalCount, label)
        }

        warmupCompleted -> getString(R.string.vod_warmup_done, warmupDoneCount, warmupTotalCount)
        else -> getString(R.string.vod_warmup_idle)
    }

    private fun showSettingsMenu() {
        settingsController.showSettingsMenu()
    }

    // ==================== 1. 瀏覽頁初始化 ====================

    private fun setupBrowseUi() {
        val tvLarge = isTvUi && isLargeTvDisplay

        // TV 模式左側主導覽（搜尋 / 戲劇 / 綜藝 / 動畫 / 我的收藏 / 最近觀看）
        val navItems = buildList {
            add(VodChipItem(NAV_SEARCH_ID, getString(R.string.vod_nav_search)))
            VodMainSection.entries.forEach { add(VodChipItem(it.id, it.label)) }
            add(VodChipItem(NAV_FAVORITES_ID, getString(R.string.vod_favorites)))
            add(VodChipItem(NAV_HISTORY_ID, getString(R.string.vod_history)))
        }
        navRailAdapter = VodNavRailAdapter(tvLargeMode = tvLarge) { pos, item ->
            if (item.id == NAV_SEARCH_ID) {
                showSearchDialog()
                return@VodNavRailAdapter
            }
            navRailAdapter.setSelectedIndex(pos)
            handlePrimaryNavSelection(item.id)
        }
        binding.rvNavRail.layoutManager = LinearLayoutManager(this)
        binding.rvNavRail.adapter = navRailAdapter
        navRailAdapter.submit(navItems, activeIndex = 1 + VodMainSection.entries.indexOf(selectedSection))

        // TV 模式左側 2 欄快速年份直選（全部 / 2026 / 2025 / 2024...）
        val yearItems = buildList {
            add(VodChipItem("all", getString(R.string.vod_year_all_short)))
            yearOptions.forEach { add(VodChipItem(it, it)) }
        }
        yearRailAdapter = VodYearRailAdapter(tvLargeMode = tvLarge) { _, item ->
            val nextYear = if (item.id == "all") null else item.id
            applyYearSelection(nextYear)
        }
        binding.rvYearRail.layoutManager = GridLayoutManager(this, 2)
        binding.rvYearRail.adapter = yearRailAdapter
        yearRailAdapter.submit(yearItems, activeIndex = 0)

        // 手機模式底部 5 鍵導覽
        setupPhoneBottomNav()

        subCategoryAdapter = VodChipAdapter(tvLargeMode = tvLarge) { index, _ ->
            val cat = activeSubCategories.getOrNull(index) ?: return@VodChipAdapter
            if (cat == selectedCategory && browseMode == BrowseMode.CATEGORY) return@VodChipAdapter
            selectedCategory = cat
            browseMode = BrowseMode.CATEGORY
            refreshSiteFilterChips()
            loadCategoryCatalog(forceRefresh = false)
        }
        binding.rvSubCategories.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvSubCategories.adapter = subCategoryAdapter

        siteAdapter = VodChipAdapter(tvLargeMode = tvLarge) { index, _ ->
            selectedSiteFilter = if (index == 0) null else activeSiteOptions.getOrNull(index - 1)
            when (browseMode) {
                BrowseMode.CATEGORY -> loadCategoryCatalog(forceRefresh = false)
                BrowseMode.SEARCH -> runSearch(activeSearchKeyword)
                BrowseMode.FAVORITES -> showFavorites()
                BrowseMode.HISTORY -> showWatchHistory()
            }
        }
        binding.rvSites.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvSites.adapter = siteAdapter

        refreshSubCategoryChips()
        renderYearFilterButton()
        refreshSiteFilterChips()

        catalogAdapter = VodPosterAdapter(imageLoader, tvLargeMode = tvLarge) { item ->
            val focusedChild = binding.rvCatalog.focusedChild
            if (focusedChild != null) {
                val pos = binding.rvCatalog.getChildAdapterPosition(focusedChild)
                if (pos >= 0) lastFocusedCatalogPos = pos
            }
            openDetail(item)
        }
        catalogColumns = calculateCatalogColumns()
        val catalogLayoutManager = object : GridLayoutManager(this, catalogColumns) {
            override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
                val child = binding.rvCatalog.findContainingItemView(focused)
                    ?: return super.onInterceptFocusSearch(focused, direction)
                val pos = getPosition(child)
                val count = itemCount
                if (pos == RecyclerView.NO_POSITION || count <= 0) {
                    return super.onInterceptFocusSearch(focused, direction)
                }
                val cols = spanCount.coerceAtLeast(1)
                return when (direction) {
                    View.FOCUS_DOWN -> {
                        val nextPos = when {
                            pos + cols < count -> pos + cols
                            pos / cols < (count - 1) / cols -> count - 1
                            else -> pos
                        }
                        findViewByPosition(nextPos) ?: focused
                    }

                    View.FOCUS_UP -> {
                        if (pos >= cols) {
                            findViewByPosition(pos - cols) ?: focused
                        } else {
                            super.onInterceptFocusSearch(focused, direction)
                        }
                    }

                    View.FOCUS_RIGHT -> {
                        val isRightEdge = (pos % cols == cols - 1) || (pos == count - 1)
                        if (isRightEdge) focused else super.onInterceptFocusSearch(focused, direction)
                    }

                    else -> super.onInterceptFocusSearch(focused, direction)
                }
            }
        }
        binding.rvCatalog.layoutManager = catalogLayoutManager
        binding.rvCatalog.adapter = catalogAdapter
        binding.rvCatalog.setItemViewCacheSize(16)
        binding.rvCatalog.itemAnimator = null
        // TV 模式改由方向鍵與捲動自動載入下一頁，避免底部膠囊搶焦點或隱藏時造成焦點跳回左側選單
        binding.btnLoadMore.isFocusable = !isTvUi
        binding.btnLoadMore.isFocusableInTouchMode = !isTvUi
        binding.rvCatalog.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val total = catalogAdapter.itemCount
                val lastVisible = catalogLayoutManager.findLastVisibleItemPosition()
                val nearBottom = total > 0 && lastVisible >= total - 4
                binding.btnLoadMore.visibility =
                    if (nearBottom && nextPageUrls.isNotEmpty()) View.VISIBLE else View.GONE
                if (dy > 0 && !isLoadingMore && nextPageUrls.isNotEmpty() && lastVisible >= total - 6) {
                    loadMoreCatalog()
                }
            }
        })

        // TV 模式啟動將初始焦點放在「戲劇」（索引 1），避免誤觸搜尋或跑偏
        if (isTvUi) {
            binding.rvNavRail.post {
                binding.rvNavRail.findViewHolderForAdapterPosition(1)?.itemView?.requestFocus()
            }
        }

        binding.btnSearchOpen.setOnClickListener {
            showSearchDialog()
        }
        binding.btnYearFilter.setOnClickListener {
            showYearFilterDialog()
        }
        binding.btnSettings.setOnClickListener {
            showSettingsMenu()
        }
        binding.btnSearchClear.setOnClickListener {
            binding.btnSearchClear.visibility = View.GONE
            activeSearchKeyword = ""
            browseMode = BrowseMode.CATEGORY
            syncPrimaryNavSelection()
            refreshSubCategoryChips()
            refreshSiteFilterChips()
            loadCategoryCatalog(forceRefresh = false)
        }
        binding.btnRefresh.setOnClickListener {
            when (browseMode) {
                BrowseMode.CATEGORY -> loadCategoryCatalog(forceRefresh = true)
                BrowseMode.SEARCH -> runSearch(activeSearchKeyword)
                BrowseMode.FAVORITES -> showFavorites()
                BrowseMode.HISTORY -> showWatchHistory()
            }
        }
        binding.btnClearHistory.setOnClickListener {
            AlertDialog.Builder(this)
                .setMessage(R.string.vod_clear_history_confirm)
                .setPositiveButton(R.string.vod_clear_history) { _, _ ->
                    repository.clearWatchHistory()
                    showWatchHistory()
                    Toast.makeText(this, R.string.vod_history_cleared, Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton(R.string.vod_close, null)
                .show()
        }
        binding.btnLoadMore.setOnClickListener {
            loadMoreCatalog()
        }
        binding.btnBrowseRetry.setOnClickListener {
            when (browseMode) {
                BrowseMode.CATEGORY -> loadCategoryCatalog(forceRefresh = true)
                BrowseMode.SEARCH -> runSearch(activeSearchKeyword)
                BrowseMode.FAVORITES -> showFavorites()
                BrowseMode.HISTORY -> showWatchHistory()
            }
        }
    }

    private fun setupPhoneBottomNav() {
        binding.tabPhoneDrama.setOnClickListener { handlePrimaryNavSelection(VodMainSection.DRAMA.id) }
        binding.tabPhoneVariety.setOnClickListener { handlePrimaryNavSelection(VodMainSection.VARIETY.id) }
        binding.tabPhoneAnime.setOnClickListener { handlePrimaryNavSelection(VodMainSection.ANIME.id) }
        binding.tabPhoneFav.setOnClickListener { handlePrimaryNavSelection(NAV_FAVORITES_ID) }
        binding.tabPhoneHist.setOnClickListener { handlePrimaryNavSelection(NAV_HISTORY_ID) }
        updatePhoneBottomNavHighlight()
    }

    private fun handlePrimaryNavSelection(id: String) {
        activeSearchKeyword = ""
        binding.btnSearchClear.visibility = View.GONE
        when (id) {
            NAV_FAVORITES_ID -> {
                showFavorites()
                syncPrimaryNavSelection()
            }

            NAV_HISTORY_ID -> {
                showWatchHistory()
                syncPrimaryNavSelection()
            }

            else -> {
                val section = VodMainSection.entries.firstOrNull { it.id == id } ?: return
                selectedSection = section
                val sectionCats = VodCategory.entries.filter { it.section == section }
                if (selectedCategory.section != section) {
                    selectedCategory = sectionCats.first()
                }
                browseMode = BrowseMode.CATEGORY
                syncPrimaryNavSelection()
                refreshSubCategoryChips()
                refreshSiteFilterChips()
                loadCategoryCatalog(forceRefresh = false)
            }
        }
    }

    private fun syncPrimaryNavSelection() {
        val navIdx = when (browseMode) {
            BrowseMode.FAVORITES -> 1 + VodMainSection.entries.size
            BrowseMode.HISTORY -> 2 + VodMainSection.entries.size
            else -> 1 + VodMainSection.entries.indexOf(selectedSection)
        }
        navRailAdapter.setSelectedIndex(navIdx)
        updatePhoneBottomNavHighlight()
    }

    private fun updatePhoneBottomNavHighlight() {
        val activeTab: TextView = when (browseMode) {
            BrowseMode.FAVORITES -> binding.tabPhoneFav
            BrowseMode.HISTORY -> binding.tabPhoneHist
            else -> when (selectedSection) {
                VodMainSection.DRAMA -> binding.tabPhoneDrama
                VodMainSection.VARIETY -> binding.tabPhoneVariety
                VodMainSection.ANIME -> binding.tabPhoneAnime
            }
        }
        val allTabs = listOf(
            binding.tabPhoneDrama,
            binding.tabPhoneVariety,
            binding.tabPhoneAnime,
            binding.tabPhoneFav,
            binding.tabPhoneHist,
        )
        for (tab in allTabs) {
            val selected = tab === activeTab
            tab.isSelected = selected
            tab.setTextColor(
                ContextCompat.getColor(
                    this,
                    if (selected) R.color.vod_on_accent else R.color.vod_text_chip,
                )
            )
        }
    }

    private fun applyYearSelection(nextYear: String?) {
        val yearChanged = nextYear != selectedYear
        selectedYear = nextYear
        val yearIdx = if (nextYear == null) 0 else (yearOptions.indexOf(nextYear) + 1).coerceAtLeast(0)
        yearRailAdapter.setSelectedIndex(yearIdx)
        renderYearFilterButton()

        // 若目前在收藏、紀錄或搜尋頁點選年份，直接切回目前分類並套用年份篩選
        if (browseMode != BrowseMode.CATEGORY || yearChanged) {
            browseMode = BrowseMode.CATEGORY
            activeSearchKeyword = ""
            binding.btnSearchClear.visibility = View.GONE
            syncPrimaryNavSelection()
            refreshSubCategoryChips()
            refreshSiteFilterChips()
            loadCategoryCatalog(forceRefresh = false)
        }
    }

    private fun refreshSubCategoryChips() {
        val showSubs = browseMode == BrowseMode.CATEGORY
        val isPortraitPhone = !isTvUi && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        binding.subCategoryGroup.visibility = if (showSubs) View.VISIBLE else View.GONE
        binding.rvSubCategories.visibility = if (showSubs) View.VISIBLE else View.GONE
        binding.btnYearFilter.visibility = if (showSubs && !isTvUi) View.VISIBLE else View.GONE
        binding.filterBarDivider.visibility = if (showSubs && !isPortraitPhone) View.VISIBLE else View.GONE
        if (!showSubs) return
        val cats = VodCategory.entries.filter { it.section == selectedSection }
        activeSubCategories = cats
        val activeIdx = cats.indexOf(selectedCategory).coerceAtLeast(0)
        subCategoryAdapter.submit(cats.map { VodChipItem(it.id, it.label) }, activeIndex = activeIdx)
        renderYearFilterButton()
    }

    private fun renderYearFilterButton() {
        val yr = selectedYear
        if (yr.isNullOrBlank()) {
            binding.btnYearFilter.isSelected = false
            binding.btnYearFilter.setTextColor(ContextCompat.getColor(this, R.color.vod_text_chip))
            binding.btnYearFilter.setText(R.string.vod_year_all)
        } else {
            binding.btnYearFilter.isSelected = true
            binding.btnYearFilter.setTextColor(ContextCompat.getColor(this, R.color.vod_on_accent))
            binding.btnYearFilter.text = getString(R.string.vod_year_selected, yr)
        }
    }

    private fun showYearFilterDialog() {
        val labels = buildList {
            add(getString(R.string.vod_year_all))
            yearOptions.forEach { add(getString(R.string.vod_year_selected, it)) }
        }.toTypedArray()
        val checkedIdx = if (selectedYear == null) 0 else (yearOptions.indexOf(selectedYear) + 1).coerceAtLeast(0)

        showManagedDialog(
            AlertDialog.Builder(this)
                .setTitle(R.string.vod_year_dialog_title)
                .setSingleChoiceItems(labels, checkedIdx) { dialog, which ->
                    val nextYear = if (which == 0) null else yearOptions.getOrNull(which - 1)
                    dialog.dismiss()
                    applyYearSelection(nextYear)
                }
                .setNegativeButton(R.string.vod_close, null)
                .create()
        )
    }

    private fun showSearchDialog() {
        val dialogBinding = DialogVodSearchBinding.inflate(layoutInflater)
        dialogBinding.etDialogSearch.setText(activeSearchKeyword)

        val history = repository.getSearchHistory()
        var dialogRef: AlertDialog? = null

        if (history.isNotEmpty()) {
            dialogBinding.searchHistorySection.visibility = View.VISIBLE
            val historyAdapter = VodChipAdapter { _, item ->
                dialogRef?.dismiss()
                runSearch(item.label)
            }
            dialogBinding.rvDialogSearchHistory.layoutManager =
                LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
            dialogBinding.rvDialogSearchHistory.adapter = historyAdapter
            historyAdapter.submit(history.mapIndexed { i, kw -> VodChipItem("sh_$i", kw) }, activeIndex = -1)
        } else {
            dialogBinding.searchHistorySection.visibility = View.GONE
        }

        val builder = AlertDialog.Builder(this)
            .setTitle(R.string.vod_search_dialog_title)
            .setView(dialogBinding.root)
            .setPositiveButton(R.string.vod_search_btn) { _, _ ->
                val kw = dialogBinding.etDialogSearch.text?.toString()?.trim().orEmpty()
                hideKeyboard()
                if (kw.isNotEmpty()) runSearch(kw)
            }
            .setNegativeButton(R.string.vod_close, null)

        if (history.isNotEmpty()) {
            builder.setNeutralButton(R.string.vod_search_history_clear) { _, _ ->
                repository.clearSearchHistory()
                Toast.makeText(this, R.string.vod_search_history_empty, Toast.LENGTH_SHORT).show()
            }
        }

        val dialog = builder.create()
        dialogRef = dialog
        dialogBinding.etDialogSearch.setOnEditorActionListener { _, actionId, event ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH ||
                (event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN)
            ) {
                val kw = dialogBinding.etDialogSearch.text?.toString()?.trim().orEmpty()
                hideKeyboard()
                dialog.dismiss()
                if (kw.isNotEmpty()) runSearch(kw)
                true
            } else {
                false
            }
        }
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(
                ContextCompat.getColor(this, R.color.vod_accent)
            )
        }
        showManagedDialog(dialog)
    }

    private fun refreshSiteFilterChips() {
        val sites = when (browseMode) {
            BrowseMode.CATEGORY -> VodSiteParser.supportedSitesFor(selectedCategory, selectedYear)
            BrowseMode.SEARCH -> VodSite.entries.filter { it.supportsSearch }
            BrowseMode.FAVORITES, BrowseMode.HISTORY -> VodSite.entries.toList()
        }
        activeSiteOptions = sites
        if (selectedSiteFilter != null && selectedSiteFilter !in sites) {
            selectedSiteFilter = null
        }
        val chips = buildList {
            add(VodChipItem("all", getString(R.string.vod_all_sites)))
            sites.forEach { add(VodChipItem(it.id, it.displayName)) }
        }
        val activeIdx = if (selectedSiteFilter == null) {
            0
        } else {
            val idx = sites.indexOf(selectedSiteFilter)
            if (idx >= 0) idx + 1 else 0
        }
        siteAdapter.submit(chips, activeIndex = activeIdx)
    }

    private fun runSearch(keyword: String) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        repository.recordSearchKeyword(trimmed)
        browseMode = BrowseMode.SEARCH
        activeSearchKeyword = trimmed
        binding.btnSearchClear.visibility = View.VISIBLE
        binding.tvBrowseHeading.text = "搜尋「$trimmed」"
        refreshSubCategoryChips()
        refreshSiteFilterChips()
        switchScreen(ScreenMode.BROWSE)

        catalogJob?.cancel()
        loadMoreJob?.cancel()
        nextPageUrls = emptyMap()
        binding.btnClearHistory.visibility = View.GONE
        binding.btnLoadMore.visibility = View.GONE
        binding.rvCatalog.scrollToPosition(0)
        showBrowseLoading("正在跨站搜尋「$trimmed」…")

        catalogJob = lifecycleScope.launch {
            try {
                val page = repository.search(trimmed, selectedSiteFilter) { partial ->
                    catalogAdapter.submit(partial.items)
                    hideBrowseOverlay()
                    binding.tvBrowseStatus.text = "${partial.items.size} 部（載入中…）"
                }
                nextPageUrls = page.nextPageUrls
                catalogAdapter.submit(page.items)
                page.items.mapNotNull { it.year.toIntOrNull() }.maxOrNull()?.let {
                    refreshYearOptionsIfNeeded(it)
                }
                if (page.items.isEmpty()) {
                    val hint = if (selectedSiteFilter?.supportsSearch == false) {
                        "${selectedSiteFilter?.displayName} 不支援站內搜尋，請切換「全部來源」搜尋。"
                    } else {
                        "找不到「$trimmed」相關作品，請嘗試縮短關鍵字或切換來源。"
                    }
                    showBrowseMessage(hint, showRetry = true)
                } else {
                    hideBrowseOverlay()
                }
                binding.btnLoadMore.visibility = View.GONE
                binding.tvBrowseStatus.text = buildBrowseCountText(page.items.size, page.failedSites)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                showBrowseMessage(getString(R.string.vod_load_error), showRetry = true)
            }
        }
    }

    private fun loadCategoryCatalog(forceRefresh: Boolean) {
        browseMode = BrowseMode.CATEGORY
        val categoryTitle = buildCategoryTitleWithYear()
        binding.tvBrowseHeading.text = categoryTitle
        catalogJob?.cancel()
        loadMoreJob?.cancel()
        nextPageUrls = emptyMap()
        binding.btnClearHistory.visibility = View.GONE
        binding.btnLoadMore.visibility = View.GONE
        binding.rvCatalog.scrollToPosition(0)

        catalogJob = lifecycleScope.launch {
            var hasRenderedCached = false
            try {
                // 1. 優先讀取記憶體／磁碟快取秒出畫面，避免每次切頁或冷啟動都轉圈等待
                if (!forceRefresh) {
                    val cached = repository.loadCachedCategorySnapshot(
                        category = selectedCategory,
                        siteFilter = selectedSiteFilter,
                        yearFilter = selectedYear,
                    )
                    if (cached != null && cached.page.items.isNotEmpty()) {
                        hasRenderedCached = true
                        nextPageUrls = cached.page.nextPageUrls
                        catalogAdapter.submit(cached.page.items)
                        hideBrowseOverlay()
                        notifyInitialCatalogReady()
                        if (!cached.needsRevalidate) {
                            binding.tvBrowseStatus.text = buildBrowseCountText(
                                cached.page.items.size,
                                cached.page.failedSites,
                            )
                            return@launch
                        }
                        binding.tvBrowseStatus.text = "${cached.page.items.size} 部（背景更新中…）"
                    }
                }

                if (!hasRenderedCached) {
                    showBrowseLoading(getString(R.string.vod_loading))
                }

                // 2. 背景／即時併發抓最新清單（有快取時全程不擋轉圈，完成後平滑替換）
                val page = repository.loadCategory(
                    category = selectedCategory,
                    siteFilter = selectedSiteFilter,
                    yearFilter = selectedYear,
                    forceRefresh = forceRefresh,
                ) { partial ->
                    if (!hasRenderedCached || partial.items.size >= catalogAdapter.currentCount()) {
                        catalogAdapter.submit(partial.items)
                        hideBrowseOverlay()
                        notifyInitialCatalogReady()
                        binding.tvBrowseStatus.text = "${partial.items.size} 部（載入中…）"
                    }
                }

                if (page.items.isEmpty() && hasRenderedCached) {
                    // 網路異常或全站暫時失敗時保留已顯示的舊快取，不洗白畫面
                    binding.tvBrowseStatus.text = buildBrowseCountText(catalogAdapter.currentCount(), page.failedSites)
                    return@launch
                }

                nextPageUrls = page.nextPageUrls
                catalogAdapter.submit(page.items)
                page.items.mapNotNull { it.year.toIntOrNull() }.maxOrNull()?.let {
                    refreshYearOptionsIfNeeded(it)
                }
                if (page.items.isEmpty()) {
                    val hint = if (selectedSiteFilter != null && page.failedSites.isEmpty()) {
                        "${selectedSiteFilter?.displayName} 目前無「$categoryTitle」作品，請改選「全部來源」或調整年份。"
                    } else if (selectedYear != null && page.failedSites.isEmpty()) {
                        "目前找不到「$categoryTitle」作品，請切換其他年份或改選「全部」。"
                    } else {
                        getString(R.string.vod_empty_list)
                    }
                    showBrowseMessage(hint, showRetry = page.failedSites.isNotEmpty())
                } else {
                    hideBrowseOverlay()
                }
                binding.btnLoadMore.visibility = View.GONE
                binding.tvBrowseStatus.text = buildBrowseCountText(page.items.size, page.failedSites)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!hasRenderedCached) {
                    showBrowseMessage(getString(R.string.vod_load_error), showRetry = true)
                }
            }
        }
    }

    private fun buildCategoryTitleWithYear(): String {
        val yr = selectedYear
        return if (yr.isNullOrBlank()) selectedCategory.label else "${selectedCategory.label} · ${yr}年"
    }

    private fun loadMoreCatalog() {
        if (isLoadingMore || nextPageUrls.isEmpty()) return
        isLoadingMore = true
        binding.btnLoadMore.text = getString(R.string.vod_loading)
        val targets = nextPageUrls

        loadMoreJob = lifecycleScope.launch {
            try {
                val page = repository.loadMore(
                    nextPageUrls = targets,
                    isSearch = browseMode == BrowseMode.SEARCH,
                    deduplicateTitles = selectedSiteFilter == null,
                    yearFilter = if (browseMode == BrowseMode.CATEGORY) selectedYear else null,
                )
                nextPageUrls = page.nextPageUrls
                catalogAdapter.append(page.items)
                binding.btnLoadMore.text = getString(R.string.vod_load_more)
                binding.btnLoadMore.visibility = if (nextPageUrls.isNotEmpty()) View.VISIBLE else View.GONE
                binding.tvBrowseStatus.text = buildBrowseCountText(catalogAdapter.currentCount(), page.failedSites)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                binding.btnLoadMore.text = getString(R.string.vod_load_more)
            } finally {
                isLoadingMore = false
            }
        }
    }

    private fun showFavorites() {
        catalogJob?.cancel()
        loadMoreJob?.cancel()
        browseMode = BrowseMode.FAVORITES
        nextPageUrls = emptyMap()
        binding.tvBrowseHeading.setText(R.string.vod_favorites)
        refreshSubCategoryChips()
        refreshSiteFilterChips()
        binding.btnClearHistory.visibility = View.GONE
        binding.btnLoadMore.visibility = View.GONE
        binding.rvCatalog.scrollToPosition(0)

        val favorites = repository.getFavorites()
            .filter { selectedSiteFilter == null || it.siteId == selectedSiteFilter?.id }

        val items = favorites.mapNotNull { fav ->
            val site = VodSite.fromId(fav.siteId) ?: return@mapNotNull null
            VodItem(
                site = site,
                title = fav.showTitle,
                detailUrl = fav.detailUrl,
                posterUrl = fav.posterUrl,
                remark = fav.remark,
            )
        }
        catalogAdapter.submit(items)
        if (items.isEmpty()) {
            showBrowseMessage(getString(R.string.vod_empty_favorites), showRetry = false)
        } else {
            hideBrowseOverlay()
        }
        binding.tvBrowseStatus.text = "${items.size} 部"
    }

    private fun showWatchHistory() {
        catalogJob?.cancel()
        loadMoreJob?.cancel()
        browseMode = BrowseMode.HISTORY
        nextPageUrls = emptyMap()
        binding.tvBrowseHeading.setText(R.string.vod_history)
        refreshSubCategoryChips()
        refreshSiteFilterChips()
        binding.btnLoadMore.visibility = View.GONE
        binding.rvCatalog.scrollToPosition(0)

        val history = repository.getWatchHistory()
            .filter { selectedSiteFilter == null || it.siteId == selectedSiteFilter?.id }

        val items = history.mapNotNull { h ->
            val site = VodSite.fromId(h.siteId) ?: return@mapNotNull null
            val progressHint = when {
                h.progressPercent > 0 -> "上次：${h.episodeTitle} · ${h.progressPercent}%"
                h.positionSec >= 15 -> "上次：${h.episodeTitle} · ${formatDurationSec(h.positionSec)}"
                else -> "上次：${h.episodeTitle}"
            }
            VodItem(
                site = site,
                title = h.showTitle,
                detailUrl = h.detailUrl,
                posterUrl = h.posterUrl,
                remark = progressHint,
            )
        }
        binding.btnClearHistory.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE
        catalogAdapter.submit(items)
        if (items.isEmpty()) {
            showBrowseMessage(getString(R.string.vod_empty_history), showRetry = false)
        } else {
            hideBrowseOverlay()
        }
        binding.tvBrowseStatus.text = "${items.size} 部"
    }

    private fun buildBrowseCountText(count: Int, failedSites: List<VodSite>): String {
        val base = "$count 部"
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

    private fun showBrowseMessage(message: String, showRetry: Boolean) {
        binding.browseStateOverlay.visibility = View.VISIBLE
        binding.browseProgress.visibility = View.GONE
        binding.tvBrowseEmpty.text = message
        binding.btnBrowseRetry.visibility = if (showRetry) View.VISIBLE else View.GONE
        if (showRetry && isTvUi) {
            binding.btnBrowseRetry.post { binding.btnBrowseRetry.requestFocus() }
        }
    }

    private fun hideBrowseOverlay() {
        binding.browseStateOverlay.visibility = View.GONE
    }

    // ==================== 2. 作品詳情與選集 ====================

    private fun setupDetailUi() {
        val tvLarge = isTvUi && isLargeTvDisplay
        binding.btnDetailQuickPlay.isSelected = true
        binding.detailPosterFrame.outlineProvider = ViewOutlineProvider.BACKGROUND
        binding.detailPosterFrame.clipToOutline = true

        detailAltSiteAdapter = VodChipAdapter(tvLargeMode = tvLarge) { index, _ ->
            val chosen = currentDetailSiteGroup.getOrNull(index) ?: return@VodChipAdapter
            if (chosen.detailUrl != currentDetailItem?.detailUrl) {
                openDetail(chosen, forceRefresh = false, preserveSiteGroup = true)
            }
        }
        binding.rvDetailAltSites.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvDetailAltSites.adapter = detailAltSiteAdapter

        detailSourceAdapter = VodChipAdapter(tvLargeMode = tvLarge) { index, _ ->
            selectedDetailLineIndex = index
            selectedEpisodeRangeIndex = 0
            renderDetailEpisodes(autoSelectHistoryRange = true)
        }
        binding.rvDetailSources.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvDetailSources.adapter = detailSourceAdapter

        detailEpisodeRangeAdapter = VodChipAdapter(tvLargeMode = tvLarge) { index, _ ->
            selectedEpisodeRangeIndex = index
            renderDetailEpisodes(autoSelectHistoryRange = false)
        }
        binding.rvDetailEpisodeRanges.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvDetailEpisodeRanges.adapter = detailEpisodeRangeAdapter

        detailEpisodeAdapter = VodEpisodeAdapter(tvLargeMode = tvLarge) { episode ->
            startPlayback(episode)
        }
        binding.rvDetailEpisodes.layoutManager = createBoundedGridLayoutManager(
            recyclerView = binding.rvDetailEpisodes,
            spanCount = calculateEpisodeColumns(),
            trapLeftEdge = false,
        )
        binding.rvDetailEpisodes.adapter = detailEpisodeAdapter

        binding.btnDetailBack.setOnClickListener {
            handleBack()
        }
        binding.btnDetailRefresh.setOnClickListener {
            currentDetailItem?.let { openDetail(it, forceRefresh = true, preserveSiteGroup = true) }
        }
        binding.btnDetailRetry.setOnClickListener {
            currentDetailItem?.let { openDetail(it, forceRefresh = true, preserveSiteGroup = true) }
        }
        binding.btnDetailFavorite.setOnClickListener {
            val detail = currentDetail ?: return@setOnClickListener
            val saved = repository.toggleFavorite(detail)
            updateFavoriteButton(saved)
            Toast.makeText(
                this,
                if (saved) "已加入我的收藏" else "已從收藏移除",
                Toast.LENGTH_SHORT,
            ).show()
        }
        binding.btnDetailCrossSite.setOnClickListener {
            val title = currentDetail?.title ?: currentDetailItem?.title ?: return@setOnClickListener
            crossSiteSearchTitle(title)
        }
        binding.btnDetailSortOrder.setOnClickListener {
            episodesDescending = !episodesDescending
            selectedEpisodeRangeIndex = 0
            binding.btnDetailSortOrder.text =
                getString(if (episodesDescending) R.string.vod_sort_desc else R.string.vod_sort_asc)
            renderDetailEpisodes(autoSelectHistoryRange = false)
        }
        binding.btnDetailQuickPlay.setOnClickListener {
            val detail = currentDetail ?: return@setOnClickListener
            val history = repository.findHistoryForShow(detail.detailUrl)
            if (history != null) {
                val matchedLineIdx = detail.sourceLines.indexOfFirst { line ->
                    line.episodes.any { it.playUrl == history.playUrl }
                }
                if (matchedLineIdx >= 0) {
                    selectedDetailLineIndex = matchedLineIdx
                    detailSourceAdapter.setSelectedIndex(matchedLineIdx)
                    val ep = detail.sourceLines[matchedLineIdx].episodes.first { it.playUrl == history.playUrl }
                    startPlayback(ep)
                    return@setOnClickListener
                }
            }
            val firstEp = detail.sourceLines.getOrNull(selectedDetailLineIndex)?.episodes?.firstOrNull()
                ?: detail.sourceLines.firstOrNull()?.episodes?.firstOrNull()
            if (firstEp != null) {
                startPlayback(firstEp)
            } else {
                Toast.makeText(this, R.string.vod_no_episodes, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openDetail(
        item: VodItem,
        forceRefresh: Boolean = false,
        preserveSiteGroup: Boolean = false,
    ) {
        currentDetailItem = item
        if (!preserveSiteGroup) {
            currentDetailSiteGroup = if (item.alternateSources.isNotEmpty()) {
                listOf(item) + item.alternateSources
            } else {
                listOf(item)
            }
        }
        currentDetail = null
        selectedDetailLineIndex = 0
        switchScreen(ScreenMode.DETAIL)

        if (currentDetailSiteGroup.size > 1) {
            binding.detailAltSitesRow.visibility = View.VISIBLE
            val activeIdx = currentDetailSiteGroup.indexOfFirst { it.detailUrl == item.detailUrl }.coerceAtLeast(0)
            detailAltSiteAdapter.submit(
                currentDetailSiteGroup.map { candidate ->
                    val label = if (candidate.remark.isNotBlank()) {
                        "${candidate.site.displayName} · ${candidate.remark}"
                    } else {
                        candidate.site.displayName
                    }
                    VodChipItem(candidate.detailUrl, label)
                },
                activeIndex = activeIdx,
            )
        } else {
            binding.detailAltSitesRow.visibility = View.GONE
        }

        binding.tvDetailTitle.text = item.title
        binding.tvDetailSiteBadge.text = item.site.displayName
        binding.tvDetailSiteBadge.setTextColor(
            runCatching { Color.parseColor(item.site.badgeColorHex) }.getOrDefault(Color.parseColor("#E5A93C"))
        )
        updateFavoriteButton(repository.isFavorite(item.detailUrl))
        binding.tvDetailRemark.text = item.remark
        binding.tvDetailRemark.visibility = if (item.remark.isNotBlank()) View.VISIBLE else View.GONE
        binding.tvDetailSynopsis.text = ""
        imageLoader.load(binding.ivDetailPoster, item.posterUrl, referer = item.site.baseUrl + "/")

        detailJob?.cancel()
        detailJob = lifecycleScope.launch {
            var hasRenderedCached = false
            try {
                if (!forceRefresh) {
                    val cached = repository.loadCachedDetailSnapshot(item)
                    if (cached != null) {
                        hasRenderedCached = true
                        currentDetail = cached.first
                        renderDetail(cached.first, restoreInitialFocus = true)
                        if (!cached.second) return@launch
                    }
                }
                if (!hasRenderedCached) {
                    binding.detailContentSplit.visibility = View.GONE
                    binding.detailStateOverlay.visibility = View.VISIBLE
                    binding.detailProgress.visibility = View.VISIBLE
                    binding.tvDetailError.text = getString(R.string.vod_loading_detail)
                    binding.btnDetailRetry.visibility = View.GONE
                }
                val detail = repository.loadDetail(item, forceRefresh = forceRefresh)
                if (detail.sourceLines.isNotEmpty() || !hasRenderedCached) {
                    currentDetail = detail
                    renderDetail(detail, restoreInitialFocus = !hasRenderedCached)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (!hasRenderedCached) {
                    binding.detailContentSplit.visibility = View.GONE
                    binding.detailStateOverlay.visibility = View.VISIBLE
                    binding.detailProgress.visibility = View.GONE
                    binding.tvDetailError.text = getString(R.string.vod_load_error)
                    binding.btnDetailRetry.visibility = View.VISIBLE
                    if (isTvUi) {
                        binding.btnDetailRetry.post { binding.btnDetailRetry.requestFocus() }
                    }
                }
            }
        }
    }

    private fun renderDetail(detail: VodDetail, restoreInitialFocus: Boolean = true) {
        binding.tvDetailTitle.text = detail.title
        binding.tvDetailSiteBadge.text = detail.site.displayName
        updateFavoriteButton(repository.isFavorite(detail.detailUrl))
        if (detail.remark.isNotBlank()) {
            binding.tvDetailRemark.visibility = View.VISIBLE
            binding.tvDetailRemark.text = detail.remark
        } else {
            binding.tvDetailRemark.visibility = View.GONE
        }
        binding.tvDetailSynopsis.text = detail.synopsis.ifBlank { "無簡介資料" }
        if (detail.posterUrl.isNotBlank()) {
            imageLoader.load(binding.ivDetailPoster, detail.posterUrl, referer = detail.site.baseUrl + "/")
        }

        val history = repository.findHistoryForShow(detail.detailUrl)
        if (history != null) {
            binding.btnDetailQuickPlay.text = getString(R.string.vod_continue_watch, history.episodeTitle)
            if (restoreInitialFocus) {
                val histLineIdx = detail.sourceLines.indexOfFirst { line ->
                    line.episodes.any { it.playUrl == history.playUrl }
                }
                if (histLineIdx >= 0) selectedDetailLineIndex = histLineIdx
            }
        } else {
            binding.btnDetailQuickPlay.text = getString(R.string.vod_play_now)
        }

        if (detail.sourceLines.isEmpty()) {
            binding.detailContentSplit.visibility = View.GONE
            binding.detailStateOverlay.visibility = View.VISIBLE
            binding.detailProgress.visibility = View.GONE
            binding.tvDetailError.text = getString(R.string.vod_no_episodes)
            binding.btnDetailRetry.visibility = View.VISIBLE
            if (isTvUi) {
                binding.btnDetailRetry.post { binding.btnDetailRetry.requestFocus() }
            }
            return
        }

        selectedDetailLineIndex = selectedDetailLineIndex.coerceIn(0, detail.sourceLines.lastIndex)
        binding.detailStateOverlay.visibility = View.GONE
        binding.detailContentSplit.visibility = View.VISIBLE

        detailSourceAdapter.submit(
            detail.sourceLines.mapIndexed { idx, line ->
                VodChipItem("line_$idx", "${line.name} (${line.episodes.size})")
            },
            activeIndex = selectedDetailLineIndex,
        )
        renderDetailEpisodes(autoSelectHistoryRange = restoreInitialFocus)
        if (isTvUi && restoreInitialFocus) {
            if (history != null) {
                binding.btnDetailQuickPlay.post { binding.btnDetailQuickPlay.requestFocus() }
            } else {
                binding.rvDetailEpisodes.post {
                    binding.rvDetailEpisodes.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun updateFavoriteButton(isSaved: Boolean) {
        binding.btnDetailFavorite.isSelected = isSaved
        binding.btnDetailFavorite.text =
            getString(if (isSaved) R.string.vod_favorite_saved else R.string.vod_favorite_add)
        binding.btnDetailFavorite.setTextColor(
            ContextCompat.getColor(
                this,
                if (isSaved) R.color.vod_on_accent else R.color.vod_text_primary,
            )
        )
    }

    private fun renderDetailEpisodes(autoSelectHistoryRange: Boolean = false) {
        val detail = currentDetail ?: return
        val line = detail.sourceLines.getOrNull(selectedDetailLineIndex) ?: return
        val ordered = if (episodesDescending) line.episodes.reversed() else line.episodes
        val historyUrl = repository.findHistoryForShow(detail.detailUrl)?.playUrl
        binding.tvDetailEpisodeHeader.text = "${getString(R.string.vod_episodes_label)}（${ordered.size} 集）"

        val total = ordered.size
        val displaySlice: List<VodEpisode>
        if (total > EPISODE_PAGE_SIZE) {
            val pageCount = (total + EPISODE_PAGE_SIZE - 1) / EPISODE_PAGE_SIZE
            if (autoSelectHistoryRange && !historyUrl.isNullOrBlank()) {
                val histIdx = ordered.indexOfFirst { it.playUrl == historyUrl }
                if (histIdx >= 0) {
                    selectedEpisodeRangeIndex = histIdx / EPISODE_PAGE_SIZE
                }
            }
            selectedEpisodeRangeIndex = selectedEpisodeRangeIndex.coerceIn(0, pageCount - 1)
            val ranges = (0 until pageCount).map { page ->
                val start = page * EPISODE_PAGE_SIZE + 1
                val end = ((page + 1) * EPISODE_PAGE_SIZE).coerceAtMost(total)
                VodChipItem("range_$page", "$start–$end")
            }
            binding.rvDetailEpisodeRanges.visibility = View.VISIBLE
            detailEpisodeRangeAdapter.submit(ranges, activeIndex = selectedEpisodeRangeIndex)

            val from = selectedEpisodeRangeIndex * EPISODE_PAGE_SIZE
            val to = (from + EPISODE_PAGE_SIZE).coerceAtMost(total)
            displaySlice = ordered.subList(from, to)
        } else {
            selectedEpisodeRangeIndex = 0
            binding.rvDetailEpisodeRanges.visibility = View.GONE
            displaySlice = ordered
        }

        detailEpisodeAdapter.submit(displaySlice, activeUrl = historyUrl)
        if (!historyUrl.isNullOrBlank()) {
            val histPos = displaySlice.indexOfFirst { it.playUrl == historyUrl }
            if (histPos >= 0) {
                binding.rvDetailEpisodes.post {
                    binding.rvDetailEpisodes.scrollToPosition(histPos)
                }
            } else if (!autoSelectHistoryRange) {
                binding.rvDetailEpisodes.scrollToPosition(0)
            }
        } else if (!autoSelectHistoryRange) {
            binding.rvDetailEpisodes.scrollToPosition(0)
        }
    }

    // ==================== 3. WebView 播放頁與來源切換 ====================

    private fun setupPlayerUi() {
        val tvLarge = isTvUi && isLargeTvDisplay
        binding.btnPlayerSwitchSource.isSelected = true

        playerSourceAdapter = VodPlaySourceAdapter { index, source ->
            selectPlaySource(index, source)
            closePlayerDrawers(restoreTopBar = false)
        }
        binding.rvPlayerSources.layoutManager = object : LinearLayoutManager(this) {
            override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
                if (direction == View.FOCUS_LEFT || direction == View.FOCUS_RIGHT) {
                    return focused
                }
                return super.onInterceptFocusSearch(focused, direction)
            }
        }
        binding.rvPlayerSources.adapter = playerSourceAdapter

        playerEpisodeAdapter = VodEpisodeAdapter(tvLargeMode = tvLarge, forceDarkStyle = true) { episode ->
            closePlayerDrawers(restoreTopBar = false)
            startPlayback(episode)
        }
        binding.rvPlayerEpisodes.layoutManager = createBoundedGridLayoutManager(
            recyclerView = binding.rvPlayerEpisodes,
            spanCount = 3,
            trapLeftEdge = true,
        )
        binding.rvPlayerEpisodes.adapter = playerEpisodeAdapter

        // TV 模式以方向鍵「上」與選單鍵喚出控制列，全螢幕看片不顯示右上角浮動微鈕
        binding.btnPlayerShowControls.isFocusable = !isTvUi
        binding.btnPlayerShowControls.isFocusableInTouchMode = !isTvUi

        binding.btnPlayerBack.setOnClickListener {
            closePlayerAndReturnToDetail()
        }
        binding.btnPlayerShowControls.setOnClickListener {
            showPlayerControls()
        }
        binding.btnPlayerHideBar.setOnClickListener {
            hidePlayerControls(showSmallButton = true)
        }
        binding.btnPlayerSwitchSource.setOnClickListener {
            toggleSourceDrawer()
        }
        binding.btnCloseSourceDrawer.setOnClickListener {
            closePlayerDrawers()
        }
        binding.btnPlayerEpisodes.setOnClickListener {
            toggleEpisodeDrawer()
        }
        binding.btnCloseEpisodeDrawer.setOnClickListener {
            closePlayerDrawers()
        }
        binding.btnPlayerPrevEp.setOnClickListener {
            stepEpisode(-1)
        }
        binding.btnPlayerNextEp.setOnClickListener {
            stepEpisode(+1)
        }
        binding.btnPlayerSkipIntro.setOnClickListener {
            seekActivePlayerBy(+90, "跳過片頭 +90 秒")
            scheduleAutoHideControls()
        }
        binding.btnPlayerSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % SPEED_STEPS.size
            val nextRate = SPEED_STEPS[speedIndex]
            playerController.setPlaybackRate(nextRate)
            nativePlayerController.setPlaybackRate(nextRate)
            updateSpeedButtonLabel()
            showPlayerStatusPill("播放速度：${formatSpeed(nextRate)}", autoDismissMs = 2000L)
            scheduleAutoHideControls()
        }
        binding.btnPlayerAspect.setOnClickListener {
            val fill = nativePlayerController.toggleFillScreen()
            updateAspectButtonLabel()
            showPlayerStatusPill(
                if (fill) "畫面比例：滿版" else "畫面比例：原比例",
                autoDismissMs = 2000L,
            )
            scheduleAutoHideControls()
        }
        binding.btnPlayerWebMode.setOnClickListener {
            val detail = currentDetail
            val src = currentActiveSource
            if (isNativePlayerActive && detail != null && src != null) {
                val curSec = nativePlayerController.getSnapshot().currentSec
                hidePlayerControls(showSmallButton = true)
                showPlayerStatusPill("已切換至網頁模式（按 OK 可播放／暫停）", autoDismissMs = 3000L)
                playSourceWithDualEngine(detail.site, src, curSec, forceWebView = true)
            } else {
                val nextTheater = !playerController.theaterMode
                playerController.setTheaterMode(nextTheater)
                updateWebModeButtonLabel()
                scheduleAutoHideControls()
            }
        }
        binding.btnPlayerReload.setOnClickListener {
            showPlayerStatusPill("正在重新載入目前片源…")
            val detail = currentDetail
            val src = currentActiveSource
            if (isNativePlayerActive && detail != null && src != null) {
                val curSec = nativePlayerController.getSnapshot().currentSec
                playSourceWithDualEngine(detail.site, src, curSec, forceWebView = false)
            } else {
                playerController.reload()
            }
            scheduleAutoHideControls()
        }
        binding.btnPlayerCrossSite.setOnClickListener {
            val title = currentDetail?.title ?: currentDetailItem?.title ?: return@setOnClickListener
            streamExtractJob?.cancel()
            cancelRemoteScrub()
            closePlayerDrawers(restoreTopBar = false)
            hidePlayerStatusPill()
            hidePlayerOsd()
            nativePlayerController.stopAndRelease()
            playerController.stopAndRelease()
            isNativePlayerActive = false
            crossSiteSearchTitle(title)
        }
        binding.btnOsdRewind.setOnClickListener {
            stepRemoteScrub(-1)
            if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
        }
        binding.btnOsdPlayPause.setOnClickListener {
            toggleActivePlayPause()
            if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
        }
        binding.btnOsdForward.setOnClickListener {
            stepRemoteScrub(+1)
            if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
        }
        binding.sbOsdProgress.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                binding.tvOsdState.text = "左右鍵調整進度 · OK 暫停／播放"
                if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
            } else if (isNativePlayerActive && remoteScrubTargetSec < 0 && !isUserDraggingSeekBar) {
                val snap = nativePlayerController.getSnapshot()
                binding.tvOsdState.text = if (snap.isPaused) "已暫停" else "播放中"
            }
        }
        binding.sbOsdProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || lastOsdDurationSec <= 0) return
                val targetSec = progress.coerceIn(0, lastOsdDurationSec)
                binding.tvOsdTime.text = "${formatDurationSec(targetSec)} / ${formatDurationSec(lastOsdDurationSec)}"
                binding.tvOsdState.text = "跳轉至 ${formatDurationSec(targetSec)}"
                if (!isUserDraggingSeekBar) {
                    // TV 遙控器焦點位於進度條上按左右微調時走防抖跳轉
                    scheduleDebouncedSeekTo(targetSec)
                    if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                isUserDraggingSeekBar = true
                hideControlsJob?.cancel()
                osdHideJob?.cancel()
                remoteSeekCommitJob?.cancel()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                isUserDraggingSeekBar = false
                if (lastOsdDurationSec > 0) {
                    val targetSec = seekBar.progress.coerceIn(0, lastOsdDurationSec)
                    commitSeekTo(targetSec)
                }
                if (binding.playerTopBar.visibility == View.VISIBLE) {
                    scheduleAutoHideControls()
                } else {
                    scheduleOsdAutoHide()
                }
            }
        })
    }

    private fun startPlayback(episode: VodEpisode) {
        val detail = currentDetail ?: return
        autoNextJob?.cancel()
        streamExtractJob?.cancel()
        cancelRemoteScrub()
        hidePlayerOsd()
        imageLoader.trimMemory()
        currentPlayingEpisode = episode
        switchScreen(ScreenMode.PLAYER)
        closePlayerDrawers(restoreTopBar = false)
        playerController.setTheaterMode(true)
        updateWebModeButtonLabel()
        updateSpeedButtonLabel()
        updateAspectButtonLabel()

        val initialSources = repository.buildPlaySourcesFromDetail(detail, selectedDetailLineIndex, episode)
        if (initialSources.isEmpty()) {
            Toast.makeText(this, R.string.vod_no_episodes, Toast.LENGTH_SHORT).show()
            switchScreen(ScreenMode.DETAIL)
            return
        }
        currentPlaySources = initialSources
        val preferredIdx = initialSources.indexOfFirst { it.playUrl == episode.playUrl }.coerceAtLeast(0)
        val activeSource = initialSources.getOrNull(preferredIdx) ?: return
        currentPlaySourceIndex = preferredIdx
        triedSourceIndices.clear()
        triedSourceIndices.add(preferredIdx)

        updatePlayerHeader(detail, episode, activeSource)
        updatePrevNextButtons()
        playerSourceAdapter.submit(initialSources, preferredIdx)

        val currentLineEpisodes = detail.sourceLines.getOrNull(selectedDetailLineIndex)?.episodes.orEmpty()
        playerEpisodeAdapter.submit(currentLineEpisodes, activeUrl = episode.playUrl)

        val savedHistory = repository.findHistoryForShow(detail.detailUrl)
        val resumeSec = if (savedHistory?.playUrl == episode.playUrl && savedHistory.positionSec >= 15) {
            savedHistory.positionSec
        } else {
            0
        }

        playSourcesJob?.cancel()
        prefetchNextEpJob?.cancel()
        if (detail.site == VodSite.DRAMAQ_XYZ || detail.site == VodSite.DRAMASQ_IO) {
            if (isTvUi) hidePlayerControls(showSmallButton = true) else showPlayerControls()
            showPlayerStatusPill("正在解析 ${detail.title} · ${episode.title} 可用片源…")
            playSourcesJob = lifecycleScope.launch {
                val dynamicSources = try {
                    repository.loadDynamicPlaySources(detail.site, episode.playUrl)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                if (currentPlayingEpisode?.playUrl != episode.playUrl) return@launch
                if (dynamicSources.isNotEmpty()) {
                    currentPlaySources = dynamicSources
                    currentPlaySourceIndex = 0
                    triedSourceIndices.clear()
                    triedSourceIndices.add(0)
                    playerSourceAdapter.submit(dynamicSources, 0)
                    updatePlayerHeader(detail, episode, dynamicSources[0])
                    saveWatchHistory(detail, episode, dynamicSources[0])
                    showPlayerStatusPill("正在載入 ${dynamicSources[0].label} (1/${dynamicSources.size})…")
                    playSourceWithDualEngine(detail.site, dynamicSources[0], resumeSec, forceWebView = false)
                } else {
                    saveWatchHistory(detail, episode, activeSource)
                    showPlayerStatusPill("正在載入 ${activeSource.label}…")
                    playSourceWithDualEngine(detail.site, activeSource, resumeSec, forceWebView = false)
                }
            }
        } else {
            saveWatchHistory(detail, episode, activeSource)
            if (isTvUi) {
                hidePlayerControls(showSmallButton = true)
                showPlayerStatusPill(
                    "正在載入 ${detail.title} · ${episode.title}（${activeSource.label} ${preferredIdx + 1}/${initialSources.size}）…"
                )
            } else {
                showPlayerStatusPill("正在載入 ${activeSource.label} (${preferredIdx + 1}/${initialSources.size})…")
                showPlayerControls()
            }
            playSourceWithDualEngine(detail.site, activeSource, resumeSec, forceWebView = false)
        }
    }

    private fun selectPlaySource(index: Int, source: VodPlaySource, isAutoFallback: Boolean = false) {
        val detail = currentDetail ?: return
        val episode = currentPlayingEpisode ?: return
        currentPlaySourceIndex = index
        triedSourceIndices.add(index)
        playerSourceAdapter.submit(currentPlaySources, index)
        updatePlayerHeader(detail, episode, source)
        saveWatchHistory(detail, episode, source)
        val statusMsg = if (isAutoFallback) {
            "自動切換至：${source.label} (${index + 1}/${currentPlaySources.size})…"
        } else {
            "正在載入 ${source.label} (${index + 1}/${currentPlaySources.size})…"
        }
        showPlayerStatusPill(statusMsg)
        playSourceWithDualEngine(detail.site, source, currentResumeSec, forceWebView = false)
        if (!isAutoFallback) {
            showPlayerControls()
        }
    }

    /**
     * 雙引擎起播調度：
     * 1. 優先以純 HTTP 快速提取 7 大直連站串流 -> 直接交給原生 ExoPlayer 硬體解碼（免開 WebView）。
     * 2. 其餘動態 JS 解密站點（tw.dramaq.io）先以 WebView 劇院模式啟動並開啟背景嗅探；
     *    一旦攔截到 .m3u8/.mp4 立刻切換為原生硬解並銷毀 WebView，若原生解碼異常則自動無縫退回 WebView 保底。
     */
    private fun playSourceWithDualEngine(
        site: VodSite,
        source: VodPlaySource,
        resumeSec: Int,
        forceWebView: Boolean,
    ) {
        streamExtractJob?.cancel()
        currentActiveSource = source
        currentResumeSec = resumeSec
        currentNativeAttemptedWebFallback = forceWebView

        if (forceWebView) {
            startWebViewEngine(site, source, resumeSec, enableSniffing = false)
            return
        }

        streamExtractJob = lifecycleScope.launch {
            val extracted = try {
                VodStreamExtractor.extractDirectStream(httpClient, site, source)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (screenMode != ScreenMode.PLAYER || currentActiveSource !== source) return@launch
            if (extracted != null) {
                startNativeEngine(extracted, resumeSec)
            } else {
                startWebViewEngine(site, source, resumeSec, enableSniffing = true)
            }
        }
    }

    private fun startNativeEngine(stream: VodExtractedStream, resumeSec: Int) {
        cancelRemoteScrub()
        playerController.sniffingEnabled = false
        playerController.stopAndRelease()
        isNativePlayerActive = true
        binding.playerWebHost.visibility = View.GONE
        binding.playerNativeHost.visibility = View.VISIBLE
        binding.btnPlayerAspect.visibility = View.VISIBLE
        updateWebModeButtonLabel()
        updateAspectButtonLabel()
        refreshCurrentPlayerHeader()
        nativePlayerController.setPlaybackRate(SPEED_STEPS[speedIndex])
        nativePlayerController.play(stream, resumePositionSec = resumeSec)
    }

    private fun startWebViewEngine(
        site: VodSite,
        source: VodPlaySource,
        resumeSec: Int,
        enableSniffing: Boolean,
    ) {
        cancelRemoteScrub()
        stopOsdRefreshTicker()
        nativePlayerController.stopAndRelease()
        isNativePlayerActive = false
        binding.playerNativeHost.visibility = View.GONE
        binding.playerWebHost.visibility = View.VISIBLE
        binding.btnPlayerAspect.visibility = View.GONE
        playerController.sniffingEnabled = enableSniffing
        updateWebModeButtonLabel()
        refreshCurrentPlayerHeader()
        playerController.setPlaybackRate(SPEED_STEPS[speedIndex])
        playerController.play(site, source, resumePositionSec = resumeSec)
    }

    private fun promoteSniffedStreamToNative(stream: VodExtractedStream) {
        if (screenMode != ScreenMode.PLAYER || isNativePlayerActive) return
        if (currentNativeAttemptedWebFallback) return
        showPlayerStatusPill("已切換至原生硬體解碼播放…", autoDismissMs = 2400L)
        startNativeEngine(stream, currentResumeSec)
    }

    private fun handleNativePlaybackError(reason: String) {
        if (screenMode != ScreenMode.PLAYER || !isNativePlayerActive) return
        val detail = currentDetail
        val source = currentActiveSource
        if (!currentNativeAttemptedWebFallback && detail != null && source != null) {
            currentNativeAttemptedWebFallback = true
            showPlayerStatusPill("原生硬解切換為網頁模式保底播放…", autoDismissMs = 3000L)
            startWebViewEngine(detail.site, source, currentResumeSec, enableSniffing = false)
            return
        }
        handleSourceStalled(reason)
    }

    private fun toggleActivePlayPause() {
        if (isNativePlayerActive) {
            nativePlayerController.togglePlayPause { snap ->
                showPlayerOsd(if (snap.isPaused) "已暫停" else "播放中", snap)
                saveCurrentPlaybackProgress(snap)
            }
        } else {
            playerController.togglePlayPause(
                onSnapshot = { snap ->
                    showPlayerOsd(if (snap.isPaused) "已暫停" else "播放中", snap)
                },
                onFallbackTapped = { hint ->
                    showPlayerStatusPill(hint, autoDismissMs = 1800L)
                },
            )
        }
    }

    private fun seekActivePlayerBy(deltaSeconds: Int, label: String) {
        cancelRemoteScrub()
        if (isNativePlayerActive) {
            nativePlayerController.seekBy(deltaSeconds) { snap ->
                showPlayerOsd(label, snap)
                saveCurrentPlaybackProgress(snap)
            }
        } else {
            playerController.seekBy(deltaSeconds) { snap ->
                showPlayerOsd(label, snap)
                saveCurrentPlaybackProgress(snap)
            }
        }
    }

    /**
     * TV Box 遙控器左右鍵／快進退加速預覽跳轉：
     * - 單按 ±10 秒；1.2 秒內連按 4 次起加速至 ±30 秒、8 次起加速至 ±60 秒
     * - 立即更新進度條與目標時間預覽，停手 350ms 後一次執行 seekTo，避免 HLS 重複重新緩衝
     */
    private fun stepRemoteScrub(direction: Int) {
        if (!isNativePlayerActive) {
            seekActivePlayerBy(direction * 10, if (direction > 0) "快轉 10 秒" else "倒退 10 秒")
            return
        }
        val now = System.currentTimeMillis()
        if (direction == remoteScrubDirection && now - remoteScrubLastPressMs <= 1200L) {
            remoteScrubStreak++
        } else {
            remoteScrubDirection = direction
            remoteScrubStreak = 1
        }
        remoteScrubLastPressMs = now

        val stepSec = when {
            remoteScrubStreak >= 8 -> 60
            remoteScrubStreak >= 4 -> 30
            else -> 10
        }
        val snap = nativePlayerController.getSnapshot()
        val baseSec = if (remoteScrubTargetSec >= 0) remoteScrubTargetSec else snap.currentSec
        val maxSec = if (snap.durationSec > 0) (snap.durationSec - 1).coerceAtLeast(0) else Int.MAX_VALUE
        val targetSec = (baseSec + direction * stepSec).coerceIn(0, maxSec)
        remoteScrubTargetSec = targetSec

        val label = if (direction > 0) "快轉 +${stepSec} 秒" else "倒退 -${stepSec} 秒"
        showPlayerOsd(label, snap.copy(currentSec = targetSec))
        scheduleDebouncedSeekTo(targetSec)
    }

    private fun scheduleDebouncedSeekTo(targetSec: Int) {
        remoteSeekCommitJob?.cancel()
        remoteSeekCommitJob = lifecycleScope.launch {
            delay(350L)
            commitSeekTo(targetSec)
        }
    }

    private fun commitSeekTo(targetSec: Int) {
        remoteSeekCommitJob?.cancel()
        remoteScrubTargetSec = -1
        if (screenMode != ScreenMode.PLAYER) return
        if (isNativePlayerActive) {
            nativePlayerController.seekTo(targetSec) { snap ->
                renderOsdSnapshot(if (snap.isPaused) "已暫停" else "播放中", snap)
                saveCurrentPlaybackProgress(snap)
            }
        } else {
            playerController.seekTo(targetSec) { snap ->
                renderOsdSnapshot(if (snap.isPaused) "已暫停" else "播放中", snap)
                saveCurrentPlaybackProgress(snap)
            }
        }
    }

    private fun cancelRemoteScrub() {
        remoteSeekCommitJob?.cancel()
        remoteSeekCommitJob = null
        remoteScrubTargetSec = -1
        remoteScrubStreak = 0
        remoteScrubDirection = 0
        remoteScrubLastPressMs = 0L
        isUserDraggingSeekBar = false
    }

    private fun refreshCurrentPlayerHeader() {
        val detail = currentDetail ?: return
        val episode = currentPlayingEpisode ?: return
        val source = currentActiveSource ?: currentPlaySources.getOrNull(currentPlaySourceIndex) ?: return
        updatePlayerHeader(detail, episode, source)
    }

    private fun handleSourceStalled(reason: String) {
        if (screenMode != ScreenMode.PLAYER) return
        val nextIndex = currentPlaySources.indices.firstOrNull { it !in triedSourceIndices }
        if (nextIndex != null) {
            val nextSource = currentPlaySources[nextIndex]
            selectPlaySource(nextIndex, nextSource, isAutoFallback = true)
        } else {
            showPlayerControls()
            showPlayerStatusPill("本站片源暫無法起播（$reason），可點「切換來源」或跨站搜尋", autoDismissMs = 5500L)
        }
    }

    private fun showPlayerStatusPill(message: String, autoDismissMs: Long = 10000L) {
        statusPillHideJob?.cancel()
        binding.tvPlayerStatusPill.text = message
        binding.tvPlayerStatusPill.alpha = 1f
        binding.tvPlayerStatusPill.visibility = View.VISIBLE
        if (autoDismissMs > 0L) {
            statusPillHideJob = lifecycleScope.launch {
                delay(autoDismissMs)
                hidePlayerStatusPill()
            }
        }
    }

    private fun hidePlayerStatusPill() {
        statusPillHideJob?.cancel()
        if (binding.tvPlayerStatusPill.visibility == View.VISIBLE) {
            binding.tvPlayerStatusPill.animate()
                .alpha(0f)
                .setDuration(220)
                .withEndAction { binding.tvPlayerStatusPill.visibility = View.GONE }
                .start()
        }
    }

    private fun stepEpisode(delta: Int) {
        val detail = currentDetail ?: return
        val episode = currentPlayingEpisode ?: return
        val episodes = detail.sourceLines.getOrNull(selectedDetailLineIndex)?.episodes ?: return
        val currentIdx = episodes.indexOfFirst { it.playUrl == episode.playUrl }
        if (currentIdx < 0) return
        val nextIdx = currentIdx + delta
        if (nextIdx !in episodes.indices) {
            Toast.makeText(
                this,
                if (delta > 0) "已是最後一集" else "已是第一集",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        startPlayback(episodes[nextIdx])
    }

    private fun updatePlayerHeader(detail: VodDetail, episode: VodEpisode, source: VodPlaySource) {
        binding.tvPlayerTitle.text = "${detail.title} · ${episode.title}"
        val sourceCountHint = if (currentPlaySources.size > 1) {
            " (${currentPlaySourceIndex + 1}/${currentPlaySources.size})"
        } else {
            ""
        }
        val engineTag = if (isNativePlayerActive) "[硬解] " else "[網頁] "
        binding.tvPlayerSubtitle.text = "$engineTag${detail.site.shortName} · ${source.label}$sourceCountHint"
    }

    private fun updatePrevNextButtons() {
        val detail = currentDetail ?: return
        val episode = currentPlayingEpisode ?: return
        val episodes = detail.sourceLines.getOrNull(selectedDetailLineIndex)?.episodes.orEmpty()
        val idx = episodes.indexOfFirst { it.playUrl == episode.playUrl }
        binding.btnPlayerPrevEp.alpha = if (idx > 0) 1.0f else 0.4f
        binding.btnPlayerNextEp.alpha = if (idx in 0 until episodes.lastIndex) 1.0f else 0.4f
    }

    private fun updateWebModeButtonLabel() {
        binding.btnPlayerWebMode.text = getString(
            when {
                isNativePlayerActive -> R.string.vod_mode_raw_web
                playerController.theaterMode -> R.string.vod_mode_raw_web
                else -> R.string.vod_mode_theater
            }
        )
    }

    private fun updateAspectButtonLabel() {
        binding.btnPlayerAspect.text = getString(
            if (nativePlayerController.isFillScreen) R.string.vod_aspect_fill else R.string.vod_aspect_fit
        )
    }

    private fun updateSpeedButtonLabel() {
        binding.btnPlayerSpeed.text = formatSpeed(SPEED_STEPS[speedIndex])
    }

    private fun formatSpeed(rate: Float): String = when (rate) {
        1.0f -> "1.0x"
        1.25f -> "1.25x"
        1.5f -> "1.5x"
        2.0f -> "2.0x"
        else -> "${rate}x"
    }

    private fun handleEpisodePlaybackEnded() {
        if (screenMode != ScreenMode.PLAYER) return
        val detail = currentDetail ?: return
        val episode = currentPlayingEpisode ?: return
        val episodes = detail.sourceLines.getOrNull(selectedDetailLineIndex)?.episodes ?: return
        val idx = episodes.indexOfFirst { it.playUrl == episode.playUrl }
        if (idx !in 0 until episodes.lastIndex) return
        val nextEp = episodes[idx + 1]
        showPlayerStatusPill(getString(R.string.vod_auto_next_toast), autoDismissMs = 2600L)
        autoNextJob?.cancel()
        autoNextJob = lifecycleScope.launch {
            delay(2500L)
            if (screenMode == ScreenMode.PLAYER && currentPlayingEpisode?.playUrl == episode.playUrl) {
                startPlayback(nextEp)
            }
        }
    }

    private fun toggleSourceDrawer() {
        if (binding.playerSourceDrawer.visibility == View.VISIBLE) {
            closePlayerDrawers()
        } else {
            val openedFromTopBar = binding.playerTopBar.visibility == View.VISIBLE
            drawerReturnFocusView = if (openedFromTopBar) binding.btnPlayerSwitchSource else null
            hideControlsJob?.cancel()
            stopOsdRefreshTicker()
            hidePlayerOsd()
            binding.playerTopBar.visibility = View.GONE
            binding.btnPlayerShowControls.visibility = View.GONE
            binding.playerEpisodeDrawer.visibility = View.GONE
            binding.playerSourceDrawer.visibility = View.VISIBLE
            playerController.setWebViewFocusable(false)
            binding.rvPlayerSources.post {
                binding.rvPlayerSources.findViewHolderForAdapterPosition(currentPlaySourceIndex)?.itemView?.requestFocus()
                    ?: binding.btnCloseSourceDrawer.requestFocus()
            }
        }
    }

    private fun toggleEpisodeDrawer() {
        if (binding.playerEpisodeDrawer.visibility == View.VISIBLE) {
            closePlayerDrawers()
        } else {
            val openedFromTopBar = binding.playerTopBar.visibility == View.VISIBLE
            drawerReturnFocusView = if (openedFromTopBar) binding.btnPlayerEpisodes else null
            hideControlsJob?.cancel()
            stopOsdRefreshTicker()
            hidePlayerOsd()
            binding.playerTopBar.visibility = View.GONE
            binding.btnPlayerShowControls.visibility = View.GONE
            binding.playerSourceDrawer.visibility = View.GONE
            binding.playerEpisodeDrawer.visibility = View.VISIBLE
            playerController.setWebViewFocusable(false)
            val episodes = currentDetail?.sourceLines?.getOrNull(selectedDetailLineIndex)?.episodes.orEmpty()
            val activeIdx = currentPlayingEpisode?.let { ep ->
                episodes.indexOfFirst { it.playUrl == ep.playUrl }
            } ?: -1
            if (activeIdx >= 0) {
                binding.rvPlayerEpisodes.scrollToPosition(activeIdx)
            }
            binding.rvPlayerEpisodes.post {
                val target = if (activeIdx >= 0) {
                    binding.rvPlayerEpisodes.findViewHolderForAdapterPosition(activeIdx)?.itemView
                } else {
                    null
                }
                (target ?: binding.btnCloseEpisodeDrawer).requestFocus()
            }
        }
    }

    private fun closePlayerDrawers(restoreTopBar: Boolean = true) {
        val returnFocus = drawerReturnFocusView
        drawerReturnFocusView = null
        binding.playerSourceDrawer.visibility = View.GONE
        binding.playerEpisodeDrawer.visibility = View.GONE
        if (screenMode == ScreenMode.PLAYER) {
            if (restoreTopBar && returnFocus != null) {
                showPlayerControls()
                returnFocus.post { returnFocus.requestFocus() }
            } else {
                hidePlayerControls(showSmallButton = true)
            }
        }
    }

    private fun showPlayerControls() {
        if (screenMode != ScreenMode.PLAYER) return
        binding.playerTopBar.visibility = View.VISIBLE
        binding.btnPlayerShowControls.visibility = View.GONE
        playerController.setWebViewFocusable(false)
        if (isNativePlayerActive) {
            showNativeBottomControls()
        }
        scheduleAutoHideControls()
    }

    private fun hidePlayerControls(showSmallButton: Boolean) {
        hideControlsJob?.cancel()
        stopOsdRefreshTicker()
        binding.playerTopBar.visibility = View.GONE
        binding.btnPlayerShowControls.visibility =
            if (showSmallButton && !isTvUi && screenMode == ScreenMode.PLAYER) View.VISIBLE else View.GONE
        if (!isUserDraggingSeekBar && remoteSeekCommitJob?.isActive != true) {
            hidePlayerOsd()
        }
        if (binding.playerSourceDrawer.visibility != View.VISIBLE &&
            binding.playerEpisodeDrawer.visibility != View.VISIBLE
        ) {
            playerController.setWebViewFocusable(true)
        }
    }

    private fun scheduleAutoHideControls() {
        hideControlsJob?.cancel()
        if (binding.playerSourceDrawer.visibility == View.VISIBLE ||
            binding.playerEpisodeDrawer.visibility == View.VISIBLE ||
            isUserDraggingSeekBar
        ) {
            return
        }
        hideControlsJob = lifecycleScope.launch {
            delay(6500L)
            if (screenMode == ScreenMode.PLAYER &&
                !isUserDraggingSeekBar &&
                binding.playerSourceDrawer.visibility != View.VISIBLE &&
                binding.playerEpisodeDrawer.visibility != View.VISIBLE
            ) {
                hidePlayerControls(showSmallButton = true)
            }
        }
    }

    private fun showNativeBottomControls() {
        if (screenMode != ScreenMode.PLAYER || !isNativePlayerActive) return
        osdHideJob?.cancel()
        val snap = nativePlayerController.getSnapshot()
        renderOsdSnapshot(if (snap.isPaused) "已暫停" else "播放中", snap)
        binding.playerOsdBar.alpha = 1f
        binding.playerOsdBar.visibility = View.VISIBLE
        startOsdRefreshTicker()
    }

    private fun startOsdRefreshTicker() {
        osdRefreshJob?.cancel()
        osdRefreshJob = lifecycleScope.launch {
            while (screenMode == ScreenMode.PLAYER &&
                isNativePlayerActive &&
                binding.playerTopBar.visibility == View.VISIBLE
            ) {
                delay(1000L)
                if (!isUserDraggingSeekBar && remoteScrubTargetSec < 0) {
                    val snap = nativePlayerController.getSnapshot()
                    renderOsdSnapshot(if (snap.isPaused) "已暫停" else "播放中", snap)
                }
            }
        }
    }

    private fun stopOsdRefreshTicker() {
        osdRefreshJob?.cancel()
        osdRefreshJob = null
    }

    private fun showPlayerOsd(stateLabel: String, snapshot: VodPlaybackSnapshot) {
        osdHideJob?.cancel()
        renderOsdSnapshot(stateLabel, snapshot)
        binding.playerOsdBar.alpha = 1f
        binding.playerOsdBar.visibility = View.VISIBLE
        if (binding.playerTopBar.visibility != View.VISIBLE) {
            scheduleOsdAutoHide()
        }
    }

    private fun renderOsdSnapshot(stateLabel: String, snapshot: VodPlaybackSnapshot) {
        binding.tvOsdState.text = stateLabel
        binding.tvOsdTime.text = snapshot.formattedTime()
        binding.btnOsdPlayPause.setText(if (snapshot.isPaused) R.string.vod_play else R.string.vod_pause)
        if (snapshot.durationSec > 0) {
            lastOsdDurationSec = snapshot.durationSec
            binding.sbOsdProgress.visibility = View.VISIBLE
            if (binding.sbOsdProgress.max != snapshot.durationSec) {
                binding.sbOsdProgress.max = snapshot.durationSec
            }
            binding.sbOsdProgress.keyProgressIncrement = 10.coerceAtMost(snapshot.durationSec)
            if (!isUserDraggingSeekBar) {
                binding.sbOsdProgress.progress = snapshot.currentSec.coerceIn(0, snapshot.durationSec)
            }
        } else {
            lastOsdDurationSec = 0
            binding.sbOsdProgress.visibility = View.GONE
        }
    }

    private fun scheduleOsdAutoHide() {
        osdHideJob?.cancel()
        osdHideJob = lifecycleScope.launch {
            delay(2600L)
            if (!isUserDraggingSeekBar &&
                remoteSeekCommitJob?.isActive != true &&
                binding.playerTopBar.visibility != View.VISIBLE
            ) {
                hidePlayerOsd()
            }
        }
    }

    private fun hidePlayerOsd() {
        osdHideJob?.cancel()
        stopOsdRefreshTicker()
        if (binding.playerOsdBar.visibility == View.VISIBLE) {
            binding.playerOsdBar.visibility = View.GONE
        }
    }

    private fun prefetchNextEpisodeIfAvailable() {
        val detail = currentDetail ?: return
        val episode = currentPlayingEpisode ?: return
        val episodes = detail.sourceLines.getOrNull(selectedDetailLineIndex)?.episodes ?: return
        val idx = episodes.indexOfFirst { it.playUrl == episode.playUrl }
        if (idx !in 0 until episodes.lastIndex) return
        val nextEp = episodes[idx + 1]
        prefetchNextEpJob?.cancel()
        prefetchNextEpJob = lifecycleScope.launch {
            repository.prefetchNextEpisodeSources(detail.site, nextEp.playUrl)
        }
    }

    private fun saveCurrentPlaybackProgress(snapshot: VodPlaybackSnapshot) {
        val detail = currentDetail ?: return
        val episode = currentPlayingEpisode ?: return
        repository.updateWatchProgress(
            detailUrl = detail.detailUrl,
            playUrl = episode.playUrl,
            positionSec = snapshot.currentSec,
            durationSec = snapshot.durationSec,
        )
    }

    private fun captureAndSaveCurrentProgress(onCaptured: (() -> Unit)? = null) {
        if (screenMode != ScreenMode.PLAYER) {
            onCaptured?.invoke()
            return
        }
        val detail = currentDetail
        val episode = currentPlayingEpisode
        if (detail == null || episode == null) {
            onCaptured?.invoke()
            return
        }
        if (isNativePlayerActive) {
            val snap = nativePlayerController.getSnapshot()
            repository.updateWatchProgress(
                detailUrl = detail.detailUrl,
                playUrl = episode.playUrl,
                positionSec = snap.currentSec,
                durationSec = snap.durationSec,
            )
            onCaptured?.invoke()
            return
        }
        playerController.queryPlaybackSnapshot { snap ->
            repository.updateWatchProgress(
                detailUrl = detail.detailUrl,
                playUrl = episode.playUrl,
                positionSec = snap.currentSec,
                durationSec = snap.durationSec,
            )
            onCaptured?.invoke()
        }
    }

    private fun formatDurationSec(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, r) else "%02d:%02d".format(m, r)
    }

    private fun closePlayerAndReturnToDetail() {
        captureAndSaveCurrentProgress()
        playSourcesJob?.cancel()
        streamExtractJob?.cancel()
        prefetchNextEpJob?.cancel()
        autoNextJob?.cancel()
        hideControlsJob?.cancel()
        cancelRemoteScrub()
        hidePlayerStatusPill()
        hidePlayerOsd()
        closePlayerDrawers(restoreTopBar = false)
        nativePlayerController.stopAndRelease()
        playerController.stopAndRelease()
        isNativePlayerActive = false
        switchScreen(ScreenMode.DETAIL)
        renderDetailEpisodes(autoSelectHistoryRange = true)
        if (isTvUi) {
            binding.btnDetailQuickPlay.post { binding.btnDetailQuickPlay.requestFocus() }
        }
    }

    private fun crossSiteSearchTitle(rawTitle: String) {
        val cleaned = rawTitle
            .replace(Regex("""[（(].*?[）)]"""), "")
            .replace(Regex("""第[0-9一二三四五六七八九十]+季.*"""), "")
            .trim()
            .ifEmpty { rawTitle.trim() }
        selectedSiteFilter = null
        siteAdapter.setSelectedIndex(0)
        runSearch(cleaned)
    }

    private fun saveWatchHistory(detail: VodDetail, episode: VodEpisode, source: VodPlaySource) {
        repository.recordWatchHistory(
            VodWatchHistoryItem(
                siteId = detail.site.id,
                showTitle = detail.title,
                detailUrl = detail.detailUrl,
                posterUrl = detail.posterUrl,
                episodeTitle = episode.title,
                playUrl = episode.playUrl,
                sourceName = source.label,
                cookieSid = source.cookieSid,
                updatedAt = System.currentTimeMillis(),
            )
        )
    }

    // ==================== 畫面切換、按鍵與生命週期 ====================

    private fun switchScreen(mode: ScreenMode) {
        screenMode = mode
        binding.browseContainer.visibility = if (mode == ScreenMode.BROWSE) View.VISIBLE else View.GONE
        binding.detailContainer.visibility = if (mode == ScreenMode.DETAIL) View.VISIBLE else View.GONE
        binding.playerContainer.visibility = if (mode == ScreenMode.PLAYER) View.VISIBLE else View.GONE
        applyOrientationForCurrentMode()
    }

    private fun setupBackHandler() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBack()
            }
        })
    }

    private fun handleBack() {
        when (screenMode) {
            ScreenMode.PLAYER -> {
                when {
                    playerController.isInCustomFullscreen -> playerController.exitCustomFullscreen()
                    binding.playerSourceDrawer.visibility == View.VISIBLE ||
                        binding.playerEpisodeDrawer.visibility == View.VISIBLE -> closePlayerDrawers()
                    binding.playerTopBar.visibility == View.VISIBLE -> hidePlayerControls(showSmallButton = true)
                    else -> closePlayerAndReturnToDetail()
                }
            }

            ScreenMode.DETAIL -> {
                detailJob?.cancel()
                switchScreen(ScreenMode.BROWSE)
                when (browseMode) {
                    BrowseMode.FAVORITES -> showFavorites()
                    BrowseMode.HISTORY -> showWatchHistory()
                    else -> if (isTvUi) {
                        binding.rvCatalog.post {
                            binding.rvCatalog.findViewHolderForAdapterPosition(lastFocusedCatalogPos)?.itemView?.requestFocus()
                        }
                    }
                }
            }

            ScreenMode.BROWSE -> {
                if (browseMode != BrowseMode.CATEGORY) {
                    browseMode = BrowseMode.CATEGORY
                    activeSearchKeyword = ""
                    binding.btnSearchClear.visibility = View.GONE
                    syncPrimaryNavSelection()
                    refreshSubCategoryChips()
                    refreshSiteFilterChips()
                    loadCategoryCatalog(forceRefresh = false)
                } else {
                    val now = System.currentTimeMillis()
                    if (now - lastBackExitMs < 2200L) {
                        finish()
                    } else {
                        lastBackExitMs = now
                        Toast.makeText(this, R.string.vod_press_back_again_exit, Toast.LENGTH_SHORT).show()
                        if (isTvUi) {
                            binding.rvNavRail.findViewHolderForAdapterPosition(
                                1 + VodMainSection.entries.indexOf(selectedSection)
                            )?.itemView?.requestFocus()
                        }
                    }
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (screenMode == ScreenMode.PLAYER) {
            val drawersClosed = binding.playerSourceDrawer.visibility != View.VISIBLE &&
                binding.playerEpisodeDrawer.visibility != View.VISIBLE
            val topBarVisible = binding.playerTopBar.visibility == View.VISIBLE
            val focusInControls = isDescendantOf(currentFocus, binding.playerTopBar) ||
                (topBarVisible && isDescendantOf(currentFocus, binding.playerOsdBar) && currentFocus !== binding.sbOsdProgress)
            val canTogglePlayWithOk = drawersClosed && (!topBarVisible || !focusInControls)

            if (event.action == KeyEvent.ACTION_UP) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE,
                    -> return true

                    KeyEvent.KEYCODE_DPAD_CENTER,
                    KeyEvent.KEYCODE_ENTER,
                    -> if (canTogglePlayWithOk) return true
                }
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (screenMode == ScreenMode.BROWSE && isTvUi && handleBrowseDpadKey(event.keyCode)) {
                return true
            }
            if (screenMode == ScreenMode.DETAIL && isTvUi && handleDetailDpadKey(event.keyCode)) {
                return true
            }
            if (screenMode == ScreenMode.PLAYER) {
                val drawersClosed = binding.playerSourceDrawer.visibility != View.VISIBLE &&
                    binding.playerEpisodeDrawer.visibility != View.VISIBLE
                val topBarVisible = binding.playerTopBar.visibility == View.VISIBLE
                val overlaysHidden = !topBarVisible && drawersClosed
                val focusInControls = isDescendantOf(currentFocus, binding.playerTopBar) ||
                    (topBarVisible && isDescendantOf(currentFocus, binding.playerOsdBar) && currentFocus !== binding.sbOsdProgress)
                val canTogglePlayWithOk = drawersClosed && (!topBarVisible || !focusInControls)
                if (topBarVisible && drawersClosed && (
                        event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                            event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                            event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                            event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                            event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                            event.keyCode == KeyEvent.KEYCODE_ENTER
                        )
                ) {
                    // 遙控器於控制列／進度條移動焦點期間持續重設 6.5 秒倒數，避免選到一半自動收起
                    scheduleAutoHideControls()
                }
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MENU -> {
                        if (topBarVisible) {
                            hidePlayerControls(showSmallButton = true)
                        } else {
                            hidePlayerOsd()
                            showPlayerControls()
                            binding.btnPlayerSwitchSource.requestFocus()
                        }
                        return true
                    }

                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE,
                    -> {
                        if (event.repeatCount == 0) toggleActivePlayPause()
                        return true
                    }

                    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> {
                        if (event.repeatCount == 0) stepEpisode(+1)
                        return true
                    }

                    KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                        if (event.repeatCount == 0) stepEpisode(-1)
                        return true
                    }

                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (canTogglePlayWithOk) {
                            if (event.repeatCount == 0) toggleActivePlayPause()
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (drawersClosed) {
                            stepRemoteScrub(-1)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (drawersClosed) {
                            stepRemoteScrub(+1)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (overlaysHidden) {
                            stepRemoteScrub(-1)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (overlaysHidden) {
                            stepRemoteScrub(+1)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (overlaysHidden) {
                            hidePlayerOsd()
                            showPlayerControls()
                            binding.btnPlayerSwitchSource.requestFocus()
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (overlaysHidden) {
                            hidePlayerOsd()
                            toggleSourceDrawer()
                            return true
                        }
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun isDescendantOf(view: View?, ancestor: View): Boolean {
        var cur: Any? = view
        while (cur is View) {
            if (cur === ancestor) return true
            cur = cur.parent
        }
        return false
    }

    private fun handleBrowseDpadKey(keyCode: Int): Boolean {
        val focused = currentFocus ?: return false
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val fromNav = binding.rvNavRail.findContainingItemView(focused) != null
                val yearView = binding.rvYearRail.findContainingItemView(focused)
                val fromRightYearCol = if (yearView != null) {
                    val yPos = binding.rvYearRail.getChildAdapterPosition(yearView)
                    yPos >= 0 && (yPos % 2 == 1 || yPos == yearRailAdapter.itemCount - 1)
                } else {
                    false
                }
                if ((fromNav || fromRightYearCol) && catalogAdapter.itemCount > 0) {
                    val lm = binding.rvCatalog.layoutManager as? GridLayoutManager ?: return false
                    val firstVis = lm.findFirstVisibleItemPosition().coerceAtLeast(0)
                    val target = binding.rvCatalog.findViewHolderForAdapterPosition(firstVis)?.itemView
                    if (target != null) {
                        target.requestFocus()
                        return true
                    }
                }
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                val yearView = binding.rvYearRail.findContainingItemView(focused)
                if (yearView != null) {
                    val yPos = binding.rvYearRail.getChildAdapterPosition(yearView)
                    if (yPos >= 0 && yPos % 2 == 0) return true
                }
                val itemView = binding.rvCatalog.findContainingItemView(focused)
                if (itemView != null) {
                    val pos = binding.rvCatalog.getChildAdapterPosition(itemView)
                    if (pos >= 0 && catalogColumns > 0 && pos % catalogColumns == 0) {
                        val navIdx = when (browseMode) {
                            BrowseMode.FAVORITES -> 1 + VodMainSection.entries.size
                            BrowseMode.HISTORY -> 2 + VodMainSection.entries.size
                            else -> 1 + VodMainSection.entries.indexOf(selectedSection)
                        }
                        val navItem = binding.rvNavRail.findViewHolderForAdapterPosition(navIdx)?.itemView
                            ?: binding.rvNavRail.findViewHolderForAdapterPosition(1)?.itemView
                        if (navItem != null) {
                            navItem.requestFocus()
                            return true
                        }
                    }
                }
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                val navView = binding.rvNavRail.findContainingItemView(focused)
                if (navView != null && binding.rvNavRail.getChildAdapterPosition(navView) == 0) {
                    return true
                }
                val itemView = binding.rvCatalog.findContainingItemView(focused)
                if (itemView != null) {
                    val pos = binding.rvCatalog.getChildAdapterPosition(itemView)
                    val cols = catalogColumns.coerceAtLeast(1)
                    if (pos >= cols) {
                        focusCatalogPosition(pos - cols)
                        return true
                    }
                }
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val yearView = binding.rvYearRail.findContainingItemView(focused)
                if (yearView != null) {
                    val yPos = binding.rvYearRail.getChildAdapterPosition(yearView)
                    val yTotal = yearRailAdapter.itemCount
                    if (yPos >= 0 && yTotal > 0 && yPos / 2 >= (yTotal - 1) / 2) {
                        return true
                    }
                }
                val itemView = binding.rvCatalog.findContainingItemView(focused)
                if (itemView != null) {
                    val pos = binding.rvCatalog.getChildAdapterPosition(itemView)
                    val total = catalogAdapter.itemCount
                    val cols = catalogColumns.coerceAtLeast(1)
                    if (pos >= 0 && total > 0) {
                        val nextPos = when {
                            pos + cols < total -> pos + cols
                            pos / cols < (total - 1) / cols -> total - 1
                            else -> -1
                        }
                        val triggerLoadPos = if (nextPos >= 0) nextPos else pos
                        if (triggerLoadPos >= total - cols * 2 && !isLoadingMore && nextPageUrls.isNotEmpty()) {
                            loadMoreCatalog()
                        }
                        if (nextPos >= 0) {
                            focusCatalogPosition(nextPos)
                        }
                        return true
                    }
                }
            }
        }
        return false
    }

    private fun handleDetailDpadKey(keyCode: Int): Boolean {
        val focused = currentFocus ?: return false
        val itemView = binding.rvDetailEpisodes.findContainingItemView(focused) ?: return false
        val pos = binding.rvDetailEpisodes.getChildAdapterPosition(itemView)
        val total = detailEpisodeAdapter.itemCount
        val lm = binding.rvDetailEpisodes.layoutManager as? GridLayoutManager ?: return false
        val cols = lm.spanCount.coerceAtLeast(1)
        if (pos < 0 || total <= 0) return false

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val nextPos = when {
                    pos + cols < total -> pos + cols
                    pos / cols < (total - 1) / cols -> total - 1
                    else -> -1
                }
                if (nextPos >= 0) {
                    focusRecyclerPosition(binding.rvDetailEpisodes, nextPos, ScreenMode.DETAIL)
                }
                return true
            }

            KeyEvent.KEYCODE_DPAD_UP -> {
                if (pos >= cols) {
                    focusRecyclerPosition(binding.rvDetailEpisodes, pos - cols, ScreenMode.DETAIL)
                    return true
                }
            }
        }
        return false
    }

    private fun focusRecyclerPosition(recyclerView: RecyclerView, targetPos: Int, expectedScreen: ScreenMode) {
        val count = recyclerView.adapter?.itemCount ?: return
        if (targetPos !in 0 until count) return
        val existing = recyclerView.findViewHolderForAdapterPosition(targetPos)?.itemView
        if (existing != null) {
            existing.requestFocus()
        } else {
            recyclerView.scrollToPosition(targetPos)
            recyclerView.post {
                if (screenMode == expectedScreen && targetPos < (recyclerView.adapter?.itemCount ?: 0)) {
                    recyclerView.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun createBoundedGridLayoutManager(
        recyclerView: RecyclerView,
        spanCount: Int,
        trapLeftEdge: Boolean,
    ): GridLayoutManager = object : GridLayoutManager(this, spanCount.coerceAtLeast(1)) {
        override fun onInterceptFocusSearch(focused: View, direction: Int): View? {
            val child = recyclerView.findContainingItemView(focused)
                ?: return super.onInterceptFocusSearch(focused, direction)
            val pos = getPosition(child)
            val count = itemCount
            if (pos == RecyclerView.NO_POSITION || count <= 0) {
                return super.onInterceptFocusSearch(focused, direction)
            }
            val cols = this.spanCount.coerceAtLeast(1)
            return when (direction) {
                View.FOCUS_DOWN -> {
                    val nextPos = when {
                        pos + cols < count -> pos + cols
                        pos / cols < (count - 1) / cols -> count - 1
                        else -> pos
                    }
                    findViewByPosition(nextPos) ?: focused
                }

                View.FOCUS_UP -> {
                    if (pos >= cols) {
                        findViewByPosition(pos - cols) ?: focused
                    } else {
                        super.onInterceptFocusSearch(focused, direction)
                    }
                }

                View.FOCUS_RIGHT -> {
                    val isRightEdge = (pos % cols == cols - 1) || (pos == count - 1)
                    if (isRightEdge) focused else super.onInterceptFocusSearch(focused, direction)
                }

                View.FOCUS_LEFT -> {
                    if (trapLeftEdge && pos % cols == 0) {
                        focused
                    } else {
                        super.onInterceptFocusSearch(focused, direction)
                    }
                }

                else -> super.onInterceptFocusSearch(focused, direction)
            }
        }
    }

    private fun focusCatalogPosition(targetPos: Int) {
        val total = catalogAdapter.itemCount
        if (targetPos !in 0 until total) return
        lastFocusedCatalogPos = targetPos
        val existing = binding.rvCatalog.findViewHolderForAdapterPosition(targetPos)?.itemView
        if (existing != null) {
            existing.requestFocus()
        } else {
            binding.rvCatalog.scrollToPosition(targetPos)
            binding.rvCatalog.post {
                if (screenMode == ScreenMode.BROWSE && targetPos < catalogAdapter.itemCount) {
                    binding.rvCatalog.findViewHolderForAdapterPosition(targetPos)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun calculateCatalogColumns(): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        return if (isTvUi) {
            val railDp = if (isLargeTvDisplay) 200f else 150f
            val cardWidthDp = if (isLargeTvDisplay) 142f else 116f
            val contentWidthDp = (widthDp - railDp).coerceAtLeast(360f)
            (contentWidthDp / cardWidthDp).toInt().coerceIn(4, 6)
        } else {
            val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            if (isPortrait) {
                (widthDp / 112f).toInt().coerceIn(3, 4)
            } else {
                (widthDp / 122f).toInt().coerceIn(4, 7)
            }
        }
    }

    private fun calculateEpisodeColumns(): Int {
        val widthDp = resources.displayMetrics.widthPixels / resources.displayMetrics.density
        val isPortrait = !isTvUi && resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
        return if (isPortrait) {
            (widthDp / 86f).toInt().coerceIn(3, 5)
        } else {
            val rightPaneDp = (widthDp - 250f).coerceAtLeast(240f)
            val cellDp = if (isTvUi && isLargeTvDisplay) 106f else 92f
            (rightPaneDp / cellDp).toInt().coerceIn(3, 8)
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        currentFocus?.windowToken?.let { imm.hideSoftInputFromWindow(it, 0) }
    }

    private fun renderUpdateButtonState(remote: VodAppVersionInfo?) {
        if (remote != null) {
            binding.btnSettings.isSelected = true
            binding.btnSettings.setTextColor(ContextCompat.getColor(this, R.color.vod_on_accent))
            binding.btnSettings.setText(R.string.vod_settings_btn_update)
        } else {
            binding.btnSettings.isSelected = false
            binding.btnSettings.setTextColor(ContextCompat.getColor(this, R.color.vod_text_chip))
            binding.btnSettings.setText(R.string.vod_settings_btn)
        }
    }

    override fun onPause() {
        isActivityResumed = false
        captureAndSaveCurrentProgress()
        nativePlayerController.onPause()
        playerController.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        nativePlayerController.onResume()
        playerController.onResume()
        SystemUiUtils.hideSystemBars(window)
        updateController.onResume()
        refreshYearOptionsIfNeeded()
        if (warmupCompleted &&
            backgroundWarmupJob?.isActive != true &&
            System.currentTimeMillis() - lastWarmupCompletedAtMs >= warmupRefreshIntervalMs
        ) {
            startBackgroundWarmup(initialDelayMs = 2000L)
        }
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::imageLoader.isInitialized) return
        when {
            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                imageLoader.clearMemoryOnly()
                repository.clearMemoryCache()
            }

            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> {
                imageLoader.trimMemory()
            }
        }
    }

    override fun onDestroy() {
        catalogJob?.cancel()
        loadMoreJob?.cancel()
        detailJob?.cancel()
        playSourcesJob?.cancel()
        streamExtractJob?.cancel()
        prefetchNextEpJob?.cancel()
        autoNextJob?.cancel()
        hideControlsJob?.cancel()
        statusPillHideJob?.cancel()
        osdHideJob?.cancel()
        osdRefreshJob?.cancel()
        remoteSeekCommitJob?.cancel()
        backgroundWarmupJob?.cancel()
        splashDismissJob?.cancel()
        dismissManagedDialog()
        settingsController.onDestroy()
        repository.healthMonitor.flushToDisk()
        updateController.onDestroy()
        nativePlayerController.shutdown()
        playerController.stopAndRelease()
        httpClient.shutdown()
        super.onDestroy()
    }
}
