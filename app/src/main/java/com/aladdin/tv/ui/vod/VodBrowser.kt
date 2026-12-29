package com.aladdin.tv.ui.vod

import com.aladdin.tv.vod.model.VodTitle
import com.aladdin.tv.vod.model.PlaybackCommand
import com.aladdin.tv.vod.model.StartupPress
import com.aladdin.tv.vod.model.VodRules
import android.app.UiModeManager
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.WindowManager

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
import androidx.lifecycle.withResumed
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.aladdin.tv.R
import com.aladdin.tv.databinding.ActivityVodBrowserBinding

import com.aladdin.tv.util.SystemUiUtils
import com.aladdin.tv.vod.data.VodRepository
import com.aladdin.tv.vod.model.VodCategory
import com.aladdin.tv.vod.model.VodDetail
import com.aladdin.tv.vod.model.VodEpisode
import com.aladdin.tv.vod.model.EpisodeCatalog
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
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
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
    private lateinit var drawers: PlayerDrawers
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
    private val catalog by lazy {
        CatalogLoader(
            lifecycleScope, binding, repository, imageLoader, catalogAdapter,
            ::notifyInitialCatalogReady, ::refreshYearOptionsIfNeeded, ::showBrowseMessage,
        )
    }
    private var lastBackExitMs: Long = 0L
    private var lastFocusedCatalogPos: Int = 0
    private var returnCardUrl: String? = null
    private var returnCardOffset = 0
    private var returnToResume = false
    private var catalogColumns: Int = 4

    private var currentDetailItem: VodItem? = null
    private var currentDetailSiteGroup: List<VodItem> = emptyList()
    private var currentDetail: VodDetail? = null
    private var playingDetail: VodDetail? = null
    private var episodeCatalog: EpisodeCatalog? = null
    private val allEpisodes get() = episodeCatalog?.episodes.orEmpty()
    private val otherDetails = mutableListOf<VodDetail>()
    private var loadGeneration = 0L
    private val loadingSources = MutableStateFlow(0)
    private val triedDetails = mutableSetOf<String>()
    private var fallbackJob: Job? = null
    private var playbackConfirmed = false
    private var playSourceStartNs = 0L
    private val selectedEpisode get() = currentPlayingEpisode?.let { episodeCatalog?.find(it.playUrl, it.title)?.episode }
    private var otherDetailsJob: Job? = null
    private var pendingPlayJob: Job? = null
    private var selectedDetailLineIndex = 0
    private var selectedEpisodeRangeIndex = 0
    private var episodesDescending = true

    private var currentPlayingEpisode: VodEpisode? = null
    private val recovery = SourceRecovery()
    private val currentPlaySources get() = recovery.sources
    private val currentPlaySourceIndex get() = recovery.index
    private var speedIndex = 0


    private var detailJob: Job? = null
    private var playSourcesJob: Job? = null
    private var streamExtractJob: Job? = null
    private var prefetchNextEpJob: Job? = null
    private var isNativePlayerActive: Boolean = false
    private var currentActiveSource: VodPlaySource? = null
    private var currentResumeSec: Int = 0
    private var episodeEnded = false
    private var currentNativeAttemptedWebFallback: Boolean = false
    private var hideControlsJob: Job? = null
    private var statusPillHideJob: Job? = null
    private var osdHideJob: Job? = null
    private var osdRefreshJob: Job? = null
    private var lastOsdDurationSec: Int = 0
    private val controls by lazy {
        PlaybackControls(
            lifecycleScope, nativePlayerController, playerController,
            nativeActive = { isNativePlayerActive },
            inPlayer = { screenMode == ScreenMode.PLAYER },
            showPlayerOsd = ::showPlayerOsd,
            renderOsdSnapshot = ::renderOsdSnapshot,
            saveCurrentPlaybackProgress = ::saveCurrentPlaybackProgress,
            showHint = { showPlayerStatusPill(it, autoDismissMs = 1800L) },
        )
    }
    private var autoNextJob: Job? = null
    private var backgroundWarmupJob: Job? = null
    private var splashDismissJob: Job? = null
    private var splashShownAtMs: Long = 0L
    private var splashDismissed: Boolean = true
    private var isActivityResumed: Boolean = false
    private var networkCallbackRegistered: Boolean = false
    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread {
                if (isActivityResumed && screenMode == ScreenMode.BROWSE && browseMode == BrowseMode.CATEGORY) {
                    catalog.refreshIncompleteCategoryInPlace()
                }
            }
        }
    }

    private val interaction = PlayerInteraction()
    private val startupPress = StartupPress()
    private var dialogRef: java.lang.ref.WeakReference<AlertDialog>? = null
    private val activeDialog get() = dialogRef?.get()
    private val posterViewLimit by lazy {
        val manager = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        if (manager.isLowRamDevice || manager.memoryClass <= 128) 4 else 16
    }

    private fun showManagedDialog(dialog: AlertDialog) {
        if (isFinishing || isDestroyed) return
        activeDialog?.let { prev ->
            if (prev.isShowing) runCatching { prev.dismiss() }
        }
        if (screenMode == ScreenMode.PLAYER) autoNextJob?.cancel()
        dialogRef = java.lang.ref.WeakReference(dialog)
        dialog.show()
    }

    private fun dismissManagedDialog() {
        activeDialog?.let { prev ->
            if (prev.isShowing) runCatching { prev.dismiss() }
        }
        dialogRef = null
    }

    private var warmupDoneCount: Int = 0
    private var warmupTotalCount: Int = VodCategory.entries.size
    private var warmupCurrentLabel: String = ""
    private var warmupCompleted: Boolean = false
    private var lastWarmupCompletedAtMs: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        // 先套用已儲存的深色／淺色／跟隨系統主題，避免畫面閃爍
        applyThemeModeDelegate(VodRepository.readSavedThemeMode(this))

        super.onCreate(savedInstanceState)

        httpClient = VodHttpClient(cacheDir)
        repository = VodRepository(this, httpClient)
        selectedCategory = repository.getLastCategory()
        selectedSection = selectedCategory.section
        speedIndex = repository.getPlaybackSpeedIndex(SPEED_STEPS.lastIndex)

        isLargeTvDisplay = detectHardwareTvOrLargeScreen()
        isTvUi = resolveIsTvUi(repository.getUiMode())
        applyOrientationForCurrentMode()

        binding = ActivityVodBrowserBinding.inflate(layoutInflater)
        setContentView(binding.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        SystemUiUtils.hideSystemBars(window)

        imageLoader = VodImageLoader(httpClient, cacheDir, lifecycleScope)
        applySavedCachePolicy()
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
                if (screenMode != ScreenMode.PLAYER || drawers.isOpen) return@VodWebPlayerController
                if (inFullscreen) {
                    hidePlayerControls(showSmallButton = false)
                } else {
                    showPlayerControls()
                }
            },
            onRetry = { showPlayerStatusPill("播放停滯，正在重新載入…") },
            onSourceStalled = {
                handleSourceStalled()
            },
            onPlaybackUnconfirmed = {
                if (screenMode == ScreenMode.PLAYER && !isNativePlayerActive) {
                    showPlayerStatusPill("無法確認播放狀態，若未播放可手動切換來源", autoDismissMs = 4000L)
                }
            },
            onPlaybackStarted = {
                startupPress.cancel()
                confirmPlayback()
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
                startupPress.cancel()
                confirmPlayback()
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
                if (drawers.isOpen
                ) {
                    drawers.close(restoreTopBar = false)
                } else if (binding.playerTopBar.visibility == View.VISIBLE) {
                    hidePlayerControls(showSmallButton = true)
                } else {
                    showPlayerControls()
                }
            },
            isScrubbing = { controls.scrubbing },
            onRetry = { showPlayerStatusPill("播放停滯，正在重新連線…", autoDismissMs = 3000L) },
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
        nativePlayerController.setFillScreen(repository.getFillScreen())
        updateController = VodUpdateController(this, showManagedDialog = ::showManagedDialog) { remote ->
            renderUpdateButtonState(remote)
        }
        settingsController = VodSettingsController(
            activity = this,
            repository = repository,
            updateController = updateController,
            isTvUiProvider = { isTvUi },
            cacheSizeBytesProvider = { httpClient.cacheSizeBytes() + imageLoader.diskCacheSizeBytes() },
            showManagedDialog = { showManagedDialog(it) },
            onApplyThemeMode = { applyThemeModeDelegate(it) },
            onCachePolicyChanged = {
                applySavedCachePolicy()
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    httpClient.pruneNow()
                    imageLoader.pruneNow()
                }
            },
            onClearAllCache = {
                backgroundWarmupJob?.cancel()
                warmupDoneCount = 0
                warmupCompleted = false
                imageLoader.clearMemoryOnly()
                repository.clearMemoryCache()
                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                    val before = httpClient.cacheSizeBytes() + imageLoader.diskCacheSizeBytes()
                    imageLoader.clearDiskOnly()
                    httpClient.clearCache()
                    val after = httpClient.cacheSizeBytes() + imageLoader.diskCacheSizeBytes()
                    val freedBytes = (before - after).coerceAtLeast(0L)
                    val freedMb = freedBytes / (1024.0 * 1024.0)
                    val msg = if (freedMb >= 0.1) {
                        String.format(java.util.Locale.US, "已清除快取（釋放 %.1f MB）", freedMb)
                    } else {
                        getString(R.string.vod_cache_cleared)
                    }
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                        if (!isFinishing && !isDestroyed) {
                            Toast.makeText(this@VodBrowser, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            },
            onCatalogChanged = {
                refreshSiteFilterChips()
                when (browseMode) {
                    BrowseMode.CATEGORY -> loadCategoryCatalog(forceRefresh = false)
                    BrowseMode.SEARCH -> runSearch(activeSearchKeyword)
                    else -> Unit
                }
            },
            onRecordsChanged = {
                refreshCatalogActions()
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

            val compactHeight = resources.configuration.screenHeightDp < 600
            val compactWidth = resources.configuration.screenWidthDp < 1050
            // 針對未關閉 Overscan（過掃描）的電視，無縫加大左右／上下安全邊距避免邊緣切字
            val safeLeftDp = if (isLargeTvDisplay) 26f else 0f
            val safeRightDp = if (isLargeTvDisplay) 20f else 0f
            val safeTopDp = if (isLargeTvDisplay) 8f else 0f
            val safeBottomDp = if (isLargeTvDisplay) 6f else 0f
            val railWidthDp = when {
                isLargeTvDisplay && compactWidth -> 136f + safeLeftDp
                isLargeTvDisplay -> 144f + safeLeftDp
                else -> 124f
            }
            binding.navRail.layoutParams = binding.navRail.layoutParams.apply {
                width = (railWidthDp * d).toInt()
            }
            if (isLargeTvDisplay) {
                // 客廳大螢幕：放大左欄與主標題字體，隱藏冗餘副標並依實際可用高度微調間距
                binding.tvAppTitle.textSize = if (compactHeight) 16.5f else 18f
                binding.tvAppSubtitle.visibility = View.GONE
                val railVPad = ((if (compactHeight) 5f else 10f) * d).toInt()
                val railHPad = ((if (compactWidth) 6f else 8f) * d).toInt()
                binding.navRail.setPadding(
                    railHPad + (safeLeftDp * d).toInt(),
                    railVPad + (safeTopDp * d).toInt(),
                    railHPad,
                    railVPad + (safeBottomDp * d).toInt(),
                )
                val hPad = ((if (compactWidth) 10f else 18f) * d).toInt()
                val vPad = ((if (compactHeight) 6f else 12f) * d).toInt()
                binding.browseContentPane.setPadding(
                    hPad,
                    vPad + (safeTopDp * d).toInt(),
                    hPad + (safeRightDp * d).toInt(),
                    vPad + (safeBottomDp * d).toInt(),
                )
                binding.detailContainer.setPadding(
                    hPad + (safeLeftDp * d).toInt(),
                    vPad + (safeTopDp * d).toInt(),
                    hPad + (safeRightDp * d).toInt(),
                    vPad + (safeBottomDp * d).toInt(),
                )
                binding.tvBrowseHeading.textSize = if (compactHeight) 18f else 21f
                binding.tvBrowseStatus.textSize = if (compactHeight) 12.5f else 14f
            } else {
                binding.tvAppSubtitle.visibility = View.VISIBLE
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

        // Reserve space for the year button even with larger system fonts.
        binding.rvSubCategories.layoutParams = if (isPortrait) {
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        } else {
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        if (!isTvUi) {
            binding.tvPhoneBrand.visibility = View.GONE
            binding.tvBrowseStatus.visibility = if (isPortrait) View.GONE else View.VISIBLE
            binding.tvBrowseStatus.maxWidth = (160 * d).toInt()
            listOf(binding.btnSettings, binding.btnRefresh, binding.btnCatalogSort, binding.btnSearchOpen,
                binding.btnSearchClear, binding.btnClearHistory, binding.btnYearFilter).forEach { button ->
                button.layoutParams = button.layoutParams.apply { height = (44 * d).toInt() }
                button.setPadding((6 * d).toInt(), 0, (6 * d).toInt(), 0)
                button.maxLines = 1
            }
        }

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
            binding.tvBrowseHeading.visibility = View.VISIBLE
        } else {
            binding.filterBarRow.orientation = LinearLayout.HORIZONTAL
            binding.filterBarDivider.visibility = View.GONE
            binding.subCategoryGroup.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            binding.rvSites.visibility = View.GONE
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

    private fun refreshYearOptionsIfNeeded(@Suppress("UNUSED_PARAMETER") candidateYear: Int? = null) {
        val currentYear = Calendar.getInstance().get(Calendar.YEAR).coerceAtLeast(2026)
        // 年份欄上限固定於系統當年，避免預告或異常資料撐出未來年份（如 2027）
        val nextOptions = VodRules.years(currentYear)
        if (nextOptions == yearOptions) return

        yearOptions = nextOptions
        if (::yearRailAdapter.isInitialized) {
            refreshYearRail()
        }
    }

    private fun yearIndex(): Int {
        val year = selectedYear ?: return 0
        val index = yearOptions.indexOf(year)
        return if (index < 0) yearOptions.size else index + 1
    }

    private fun refreshYearRail() {
        val items = buildList {
            add(VodChipItem("all", getString(R.string.vod_year_all_short)))
            yearOptions.forEach {
                val olderSelected = it == VodRules.EARLIER && yearIndex() == yearOptions.size
                add(VodChipItem(it, if (olderSelected) "$selectedYear ▾" else it))
            }
        }
        yearRailAdapter.submit(items, yearIndex())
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
                    shouldPause = {
                        !isActivityResumed ||
                            screenMode == ScreenMode.PLAYER ||
                            screenMode == ScreenMode.DETAIL ||
                            catalog.loading ||
                            catalog.isLoadingMore
                    },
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

    private fun showSettingsMenu() {
        settingsController.showSettingsMenu()
    }

    // ==================== 1. 瀏覽頁初始化 ====================

    private fun setupBrowseUi() {
        val tvLarge = isTvUi && isLargeTvDisplay
        val compactTvHeight = isTvUi && resources.configuration.screenHeightDp < 600
        val compactTvWidth = isTvUi && resources.configuration.screenWidthDp < 1050

        // TV 模式左側主導覽（搜尋 / 戲劇 / 電影 / 綜藝 / 動畫 / 我的收藏 / 最近觀看）
        val navItems = buildList {
            add(VodChipItem(NAV_SEARCH_ID, getString(R.string.vod_nav_search)))
            VodMainSection.entries.forEach { add(VodChipItem(it.id, it.label)) }
            add(VodChipItem(NAV_FAVORITES_ID, getString(R.string.vod_favorites)))
            add(VodChipItem(NAV_HISTORY_ID, getString(R.string.vod_history)))
        }
        navRailAdapter = VodNavRailAdapter(tvLargeMode = tvLarge, compactHeight = compactTvHeight) { pos, item ->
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

        yearRailAdapter = VodYearRailAdapter(tvLargeMode = tvLarge, compactHeight = compactTvHeight) { _, item ->
            if (item.id == VodRules.EARLIER) showEarlierYears()
            else applyYearSelection(item.id.takeUnless { it == "all" })
        }
        binding.rvYearRail.layoutManager = LinearLayoutManager(this)
        binding.rvYearRail.adapter = yearRailAdapter
        refreshYearRail()

        // 手機模式底部 5 鍵導覽
        setupPhoneBottomNav()

        subCategoryAdapter = VodChipAdapter(tvLargeMode = tvLarge, compactWidth = compactTvWidth) { index, _ ->
            val cat = activeSubCategories.getOrNull(index) ?: return@VodChipAdapter
            if (cat == selectedCategory && browseMode == BrowseMode.CATEGORY) return@VodChipAdapter
            selectedCategory = cat
            repository.setLastCategory(cat)
            browseMode = BrowseMode.CATEGORY
            refreshSiteFilterChips()
            loadCategoryCatalog(forceRefresh = false)
        }
        binding.rvSubCategories.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvSubCategories.adapter = subCategoryAdapter

        siteAdapter = VodChipAdapter(tvLargeMode = tvLarge, compactWidth = compactTvWidth) { index, _ ->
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

        catalogAdapter = VodPosterAdapter(
            imageLoader = imageLoader,
            tvLargeMode = tvLarge,
            onLongClick = { item, pos -> handleCatalogCardLongClick(item, pos) },
        ) { item, pos ->
            returnToResume = false
            returnCardUrl = item.detailUrl
            lastFocusedCatalogPos = pos.coerceAtLeast(0)
            val manager = binding.rvCatalog.layoutManager as GridLayoutManager
            val card = manager.findViewByPosition(pos)
            returnCardOffset = if (card == null) 0 else {
                manager.getDecoratedTop(card) - (card.layoutParams as RecyclerView.LayoutParams).topMargin -
                    binding.rvCatalog.paddingTop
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
        binding.rvCatalog.setItemViewCacheSize(posterViewLimit)
        binding.rvCatalog.itemAnimator = null
        // TV 模式改由方向鍵與捲動自動載入下一頁，避免底部膠囊搶焦點或隱藏時造成焦點跳回左側選單
        binding.btnLoadMore.isFocusable = !isTvUi
        binding.btnLoadMore.isFocusableInTouchMode = !isTvUi
        binding.rvCatalog.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    catalog.releasePinTop()
                }
            }

            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                val total = catalogAdapter.itemCount
                val lastVisible = catalogLayoutManager.findLastVisibleItemPosition()
                val nearBottom = total > 0 && lastVisible >= total - 4
                binding.btnLoadMore.visibility =
                    if (nearBottom && catalog.hasMore) View.VISIBLE else View.GONE
                if (dy > 0 && !catalog.isLoadingMore && catalog.hasMore && lastVisible >= total - 6) {
                    catalog.loadMoreCatalog()
                }
            }
        })

        // TV 模式啟動將初始焦點放在目前分類，避免誤觸搜尋或跑偏
        if (isTvUi) {
            binding.rvNavRail.post {
                focusSelectedNavItem()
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
                BrowseMode.SEARCH -> runSearch(activeSearchKeyword, forceRefresh = true)
                BrowseMode.FAVORITES -> showFavorites()
                BrowseMode.HISTORY -> showWatchHistory()
            }
        }
        binding.btnClearHistory.setOnClickListener {
            showManagedDialog(
                AlertDialog.Builder(this)
                    .setMessage(R.string.vod_clear_history_confirm)
                    .setPositiveButton(R.string.vod_clear_history) { _, _ ->
                        repository.clearWatchHistory()
                        showWatchHistory()
                        Toast.makeText(this, R.string.vod_history_cleared, Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton(R.string.vod_close, null)
                    .create()
            )
        }
        binding.btnLoadMore.setOnClickListener {
            catalog.loadMoreCatalog()
        }
        binding.btnBrowseRetry.setOnClickListener {
            if (browseMode == BrowseMode.SEARCH && catalog.canContinueEmptySearch) {
                catalog.loadMoreCatalog()
                return@setOnClickListener
            }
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
        binding.tabPhoneMovie.setOnClickListener { handlePrimaryNavSelection(VodMainSection.MOVIE.id) }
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
                repository.setLastCategory(selectedCategory)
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
                VodMainSection.MOVIE -> binding.tabPhoneMovie
                VodMainSection.VARIETY -> binding.tabPhoneVariety
                VodMainSection.ANIME -> binding.tabPhoneAnime
            }
        }
        val allTabs = listOf(
            binding.tabPhoneDrama,
            binding.tabPhoneMovie,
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
        refreshYearRail()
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

    private fun refreshCatalogActions() {
        val category = browseMode == BrowseMode.CATEGORY
        binding.btnCatalogSort.visibility = if (category) View.VISIBLE else View.GONE
        if (!category) {
            binding.catalogActions.visibility = View.GONE
            binding.btnResume.visibility = View.GONE
            return
        }
        binding.btnCatalogSort.text = getString(R.string.tv_sort, repository.sortMode.label)
        binding.btnCatalogSort.setOnClickListener { settingsController.showSortDialog() }
        val enabled = repository.enabledSites()
        val latest = repository.getWatchHistory().firstOrNull {
            it.positionSec >= 15 && VodSite.fromId(it.siteId) in enabled &&
                (selectedSiteFilter == null || it.siteId == selectedSiteFilter?.id)
        }
        val hasResume = latest != null
        binding.catalogActions.visibility = if (hasResume) View.VISIBLE else View.GONE
        binding.btnResume.visibility = if (hasResume) View.VISIBLE else View.GONE
        val resumeHeight = ((if (isTvUi) 36 else 44) * resources.displayMetrics.density).toInt()
        if (binding.btnResume.layoutParams.height != resumeHeight) {
            binding.btnResume.layoutParams = binding.btnResume.layoutParams.apply { this.height = resumeHeight }
        }
        if (latest == null) {
            binding.btnResume.setOnClickListener(null)
            return
        }
        val site = VodSite.fromId(latest.siteId) ?: return
        binding.btnResume.text = getString(R.string.tv_resume, latest.showTitle, latest.episodeTitle, formatDurationSec(latest.positionSec))
        binding.btnResume.setOnClickListener {
            returnToResume = true
            val item = VodItem(site, latest.showTitle, latest.detailUrl, latest.posterUrl)
            val group = catalogAdapter.submitted.firstOrNull { card ->
                card.detailUrl == latest.detailUrl || card.alternateSources.any { it.detailUrl == latest.detailUrl }
            }
            val alternatives = group?.let { (listOf(it) + it.alternateSources).filter { alt ->
                alt.detailUrl != latest.detailUrl
            } }.orEmpty()
            openDetail(item.copy(alternateSources = VodRules.alternates(item.detailUrl, alternatives, latest.alternateSources)), resume = latest)
        }
    }

    private fun refreshSubCategoryChips() {
        refreshCatalogActions()
        val showSubs = browseMode == BrowseMode.CATEGORY
        binding.subCategoryGroup.visibility = if (showSubs) View.VISIBLE else View.GONE
        binding.rvSubCategories.visibility = if (showSubs) View.VISIBLE else View.GONE
        binding.btnYearFilter.visibility = if (showSubs && !isTvUi) View.VISIBLE else View.GONE
        binding.filterBarDivider.visibility = View.GONE
        binding.rvSites.visibility = View.GONE
        if (!showSubs) return
        val cats = VodCategory.entries.filter { it.section == selectedSection }
        activeSubCategories = cats
        val activeIdx = cats.indexOf(selectedCategory).coerceAtLeast(0)
        subCategoryAdapter.submit(cats.map { VodChipItem(it.id, it.shortLabel) }, activeIndex = activeIdx)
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
            binding.btnYearFilter.text = yearLabel(yr)
        }
    }

    private fun yearLabel(value: String): String =
        if (value == VodRules.EARLIER) value else getString(R.string.vod_year_selected, value)

    private fun showYearFilterDialog() {
        val labels = listOf(getString(R.string.vod_year_all)) + yearOptions.map(::yearLabel)
        showYearGrid(getString(R.string.vod_year_dialog_title), labels, yearIndex()) { index ->
            val choice = yearOptions.getOrNull(index - 1)
            if (choice == VodRules.EARLIER) showEarlierYears() else applyYearSelection(choice)
        }
    }

    private fun showEarlierYears(focusGroup: Int? = null) {
        val topYear = yearOptions.firstOrNull()?.toIntOrNull()
            ?: Calendar.getInstance().get(Calendar.YEAR).coerceAtLeast(2026)
        val groups = VodRules.olderYears(topYear)
        val selected = selectedYear?.toIntOrNull()
        val active = groups.indexOfFirst { selected in it }
        val labels = groups.map { if (it.size == 1) it.first().toString() else it.last().toString() + "–" + it.first() }
        showYearGrid("選擇年代", labels, active, focusGroup ?: active, {
            if (!isTvUi) showYearFilterDialog()
        }) { index ->
            val years = groups[index]
            showYearGrid("選擇年份", years.map { it.toString() }, years.indexOf(selected),
                onBack = { showEarlierYears(index) }) { position ->
                applyYearSelection(years[position].toString())
            }
        }
    }

    private fun showYearGrid(
        title: String, labels: List<String>, selected: Int, focus: Int = selected,
        onBack: () -> Unit = {}, pick: (Int) -> Unit,
    ) {
        val density = resources.displayMetrics.density
        val inset = (12 * density).toInt()
        val cellGap = (6 * density).toInt()
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 2
            setPadding(inset, inset, inset, inset)
        }
        val scroll = android.widget.ScrollView(this).apply { addView(grid) }
        val dialog = AlertDialog.Builder(this).setTitle(title).setView(scroll)
            .setNegativeButton("返回") { _, _ -> onBack() }
            .setOnCancelListener { onBack() }.create()
        labels.forEachIndexed { index, label ->
            val active = index == selected
            val button = TextView(this).apply {
                text = if (active) "✓ $label" else label
                isSelected = active
                isFocusable = true
                isClickable = true
                gravity = android.view.Gravity.CENTER
                textSize = if (isTvUi && isLargeTvDisplay) 15f else 13f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setBackgroundResource(R.drawable.bg_vod_chip)
                setTextColor(
                    ContextCompat.getColor(
                        this@VodBrowser,
                        if (active) R.color.vod_on_accent else R.color.vod_text_chip,
                    )
                )
                minimumHeight = (46 * density).toInt()
                setOnClickListener { dialog.dismiss(); pick(index) }
            }
            grid.addView(button, android.widget.GridLayout.LayoutParams().apply {
                width = 0
                height = ViewGroup.LayoutParams.WRAP_CONTENT
                setMargins(cellGap, cellGap, cellGap, cellGap)
                columnSpec = android.widget.GridLayout.spec(index % 2, 1f)
                rowSpec = android.widget.GridLayout.spec(index / 2)
            })
        }
        if (isTvUi && labels.isNotEmpty()) {
            val targetIdx = focus.coerceIn(labels.indices)
            dialog.setOnShowListener {
                grid.post { grid.getChildAt(targetIdx)?.requestFocus() }
            }
        }
        showManagedDialog(dialog)
    }

    private fun showSearchDialog() {
        showManagedDialog(createVodSearchDialog(repository, activeSearchKeyword, ::hideKeyboard, ::runSearch))
    }

    private fun refreshSiteFilterChips() {
        val enabled = repository.enabledSites()
        val sites = when (browseMode) {
            BrowseMode.CATEGORY -> VodSiteParser.supportedSitesFor(selectedCategory, selectedYear).filter { it in enabled }
            BrowseMode.SEARCH -> enabled.filter { it.supportsSearch }
            BrowseMode.FAVORITES, BrowseMode.HISTORY -> VodSite.entries.toList()
        }
        selectedSiteFilter = null
        activeSiteOptions = sites
        if (binding.rvSites.visibility != View.VISIBLE) return
        val chips = buildList {
            add(VodChipItem("all", getString(R.string.vod_all_sites)))
            sites.forEach { add(VodChipItem(it.id, it.displayName)) }
        }
        siteAdapter.submit(chips, activeIndex = 0)
    }

    private fun runSearch(keyword: String, forceRefresh: Boolean = false) {
        val trimmed = keyword.trim()
        if (trimmed.isEmpty()) return
        repository.recordSearchKeyword(trimmed)
        browseMode = BrowseMode.SEARCH
        activeSearchKeyword = trimmed
        binding.btnSearchClear.visibility = View.VISIBLE
        binding.tvBrowseHeading.text = getString(R.string.tv_search, trimmed)
        refreshSubCategoryChips()
        refreshSiteFilterChips()
        switchScreen(ScreenMode.BROWSE)

        catalog.search(
            trimmed,
            CatalogFilter(selectedSiteFilter, null, activeSiteOptions.size, search = true, keyword = trimmed),
            forceRefresh = forceRefresh,
        )
    }

    private fun loadCategoryCatalog(forceRefresh: Boolean) {
        browseMode = BrowseMode.CATEGORY
        refreshCatalogActions()
        val categoryTitle = buildCategoryTitleWithYear()
        binding.tvBrowseHeading.text = categoryTitle
        catalog.category(
            selectedCategory, categoryTitle, forceRefresh,
            CatalogFilter(selectedSiteFilter, selectedYear, activeSiteOptions.size, search = false, category = selectedCategory),
        )
    }

    private fun buildCategoryTitleWithYear(): String {
        val base = "${selectedCategory.section.label} · ${selectedCategory.shortLabel}"
        val yr = selectedYear
        return if (yr.isNullOrBlank()) base else "$base · " + yearLabel(yr)
    }



    private fun showFavorites() {
        catalog.cancel()
        browseMode = BrowseMode.FAVORITES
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
                alternateSources = fav.alternateSources,
                remark = repository.favoriteLabel(fav.detailUrl, fav.remark),
            )
        }
        catalogAdapter.submit(items)
        if (items.isEmpty()) {
            showBrowseMessage(getString(R.string.vod_empty_favorites), showRetry = false)
        } else {
            hideBrowseOverlay()
        }
        binding.tvBrowseStatus.text = getString(R.string.tv_count, items.size)
    }

    private fun showWatchHistory() {
        catalog.cancel()
        browseMode = BrowseMode.HISTORY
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
                alternateSources = h.alternateSources,
            )
        }
        binding.btnClearHistory.visibility = if (items.isNotEmpty()) View.VISIBLE else View.GONE
        catalogAdapter.submit(items)
        if (items.isEmpty()) {
            showBrowseMessage(getString(R.string.vod_empty_history), showRetry = false)
        } else {
            hideBrowseOverlay()
        }
        binding.tvBrowseStatus.text = getString(R.string.tv_count, items.size)
    }


    private fun handleCatalogCardLongClick(item: VodItem, pos: Int): Boolean {
        return when (browseMode) {
            BrowseMode.FAVORITES -> {
                showManagedDialog(
                    AlertDialog.Builder(this)
                        .setTitle(item.title)
                        .setMessage("要從我的收藏移除這部作品？")
                        .setPositiveButton("移除") { _, _ ->
                            if (repository.removeFavorite(item.detailUrl)) {
                                showFavorites()
                                if (isTvUi && catalogAdapter.currentCount() > 0) {
                                    focusCatalogPosition(pos.coerceAtMost(catalogAdapter.currentCount() - 1))
                                }
                                Toast.makeText(this, "已從收藏移除", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton(R.string.vod_close, null)
                        .create()
                )
                true
            }

            BrowseMode.HISTORY -> {
                showManagedDialog(
                    AlertDialog.Builder(this)
                        .setTitle(item.title)
                        .setMessage("要從最近觀看移除這筆紀錄？")
                        .setPositiveButton("移除") { _, _ ->
                            if (repository.removeWatchHistory(item.detailUrl)) {
                                refreshCatalogActions()
                                showWatchHistory()
                                if (isTvUi && catalogAdapter.currentCount() > 0) {
                                    focusCatalogPosition(pos.coerceAtMost(catalogAdapter.currentCount() - 1))
                                }
                                Toast.makeText(this, "已移除觀看紀錄", Toast.LENGTH_SHORT).show()
                            }
                        }
                        .setNegativeButton(R.string.vod_close, null)
                        .create()
                )
                true
            }

            else -> false
        }
    }

    private fun showBrowseMessage(message: String, showRetry: Boolean) {
        binding.browseStateOverlay.visibility = View.VISIBLE
        binding.browseProgress.visibility = View.GONE
        binding.tvBrowseEmpty.text = message
        binding.btnBrowseRetry.setText(R.string.vod_retry)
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
            pendingPlayJob?.cancel()
            selectedDetailLineIndex = index
            detailSourceAdapter.setSelectedIndex(index)
            rebuildEpisodes()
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
            val isSeries = isSeriesCollection()
            val saved = repository.toggleFavorite(
                detail,
                if (isSeries) emptyList() else currentDetailSiteGroup,
            )
            updateFavoriteButton(saved)
            Toast.makeText(
                this,
                when {
                    isSeries && saved -> "已收藏此單元"
                    isSeries -> "已移除此單元收藏"
                    saved -> "已加入我的收藏"
                    else -> "已從收藏移除"
                },
                Toast.LENGTH_SHORT,
            ).show()
        }
        binding.btnDetailCrossSite.setOnClickListener {
            val title = currentDetail?.title ?: currentDetailItem?.title ?: return@setOnClickListener
            crossSiteSearchTitle(title)
        }
        binding.btnDetailSortOrder.text =
            getString(if (episodesDescending) R.string.vod_sort_desc else R.string.vod_sort_asc)
        binding.btnDetailSortOrder.setOnClickListener {
            episodesDescending = !episodesDescending
            selectedEpisodeRangeIndex = 0
            binding.btnDetailSortOrder.text =
                getString(if (episodesDescending) R.string.vod_sort_desc else R.string.vod_sort_asc)
            renderDetailEpisodes(autoSelectHistoryRange = false)
        }
        binding.btnDetailQuickPlay.setOnClickListener {
            val detail = currentDetail ?: return@setOnClickListener
            val history = detailHistory(detail)
            if (history != null) {
                resumeHistory(history)
                return@setOnClickListener
            }
            fun playFirst() {
                val first = episodeCatalog?.firstPlayable
                if (first != null) startPlayback(first)
                else Toast.makeText(this, "尚無正片，請手動選集", Toast.LENGTH_SHORT).show()
            }
            // 已有第 1 集或日期型綜藝時立即起播；若主站缺前集則短暫等待備援站補齊
            if (!afterSourcesLoaded(1800L, { firstReady() }) { playFirst() }) playFirst()
        }
    }

    private fun firstReady(): Boolean {
        val first = episodeCatalog?.firstPlayable ?: return false
        val order = VodRules.episodeOrder(first.title) ?: return true
        return order.dated || order.index <= 1
    }

    private fun isSeriesCollection(item: VodItem? = currentDetailItem): Boolean =
        currentDetailSiteGroup.size > 1 && (
            item?.title == "戲說台灣" ||
                currentDetailSiteGroup.any { VodTitle.seriesCollectionTitle(it.title) != null }
            )

    private fun detailHistory(detail: VodDetail): VodWatchHistoryItem? =
        VodRules.latestHistory(
            repository.getWatchHistory(),
            detail.detailUrl,
            if (isSeriesCollection()) emptyList() else currentDetailSiteGroup,
        )

    private fun afterSourcesLoaded(timeout: Long, ready: () -> Boolean, action: () -> Unit): Boolean {
        if (loadingSources.value == 0 || ready()) return false
        val owner = currentDetailItem
        pendingPlayJob?.cancel()
        pendingPlayJob = lifecycleScope.launch {
            withTimeoutOrNull(timeout) { loadingSources.first { it == 0 || ready() } }
            if (screenMode == ScreenMode.DETAIL && currentDetailItem === owner) action()
        }
        return true
    }

    private fun resumeHistory(history: VodWatchHistoryItem, wait: Boolean = true) {
        val match = episodeCatalog?.find(history.playUrl, history.episodeTitle)
        if (match == null) {
            if (wait && afterSourcesLoaded(8000L, {
                    episodeCatalog?.find(history.playUrl, history.episodeTitle) != null
                }) { resumeHistory(history, false) }) return
            Toast.makeText(this, "原集數已找不到，請重新選集", Toast.LENGTH_SHORT).show()
            if (isTvUi) focusRecyclerPosition(binding.rvDetailEpisodes, 0, ScreenMode.DETAIL)
            return
        }
        startPlayback(match.episode, history.positionSec)
    }

    private fun openDetail(
        item: VodItem,
        forceRefresh: Boolean = false,
        preserveSiteGroup: Boolean = false,
        resume: VodWatchHistoryItem? = null,
    ) {
        currentDetailItem = item
        selectedEpisodeRangeIndex = 0
        if (!preserveSiteGroup) {
            if (item.seriesMembers.isNotEmpty()) {
                // 系列單元合輯直接保留原始帶副標的各單元與其同單元備援，避免丟失主單元資訊
                currentDetailSiteGroup = item.seriesMembers
                currentDetailItem = item.seriesMembers.first()
            } else {
                val saved = repository.getWatchHistory().firstOrNull {
                    it.detailUrl == item.detailUrl || it.alternateSources.any { alt -> alt.detailUrl == item.detailUrl }
                }
                val known = saved?.let { history ->
                    val site = VodSite.fromId(history.siteId)
                    if (site == null) history.alternateSources
                    else listOf(VodItem(site, history.showTitle, history.detailUrl, history.posterUrl)) + history.alternateSources
                }.orEmpty() + repository.getFavorites().firstOrNull { it.detailUrl == item.detailUrl }?.alternateSources.orEmpty()
                currentDetailSiteGroup = listOf(item) + VodRules.alternates(item.detailUrl, item.alternateSources, known)
            }
        }
        val activeItem = currentDetailItem ?: item
        pendingPlayJob?.cancel()
        loadGeneration++
        otherDetailsJob?.cancel()
        otherDetailsJob = null
        loadingSources.value = 0
        val seriesCollection = isSeriesCollection(activeItem)
        if (!seriesCollection) {
            repository.updateSavedGroup(currentDetailSiteGroup)
        }
        otherDetails.clear()
        episodeCatalog = null
        currentDetail = null
        selectedDetailLineIndex = 0
        switchScreen(ScreenMode.DETAIL)

        if (seriesCollection) {
            binding.detailAltSitesRow.visibility = View.VISIBLE
            (binding.detailAltSitesRow.getChildAt(0) as? TextView)?.text = "單元"
            val activeIdx = currentDetailSiteGroup.indexOfFirst { it.detailUrl == activeItem.detailUrl }.coerceAtLeast(0)
            detailAltSiteAdapter.submit(
                currentDetailSiteGroup.mapIndexed { idx, candidate ->
                    val label = VodTitle.toTraditionalDisplay(
                        VodTitle.seriesUnitLabel(candidate.title)
                            .takeIf { it.isNotBlank() && it != "戲說台灣" } ?: "單元 ${idx + 1}"
                    )
                    VodChipItem(candidate.detailUrl, label)
                },
                activeIndex = activeIdx,
            )
        } else {
            (binding.detailAltSitesRow.getChildAt(0) as? TextView)?.setText(R.string.vod_detail_sites)
            binding.detailAltSitesRow.visibility = View.GONE
        }
        binding.tvDetailTitle.text = VodTitle.toTraditionalDisplay(activeItem.title)
        binding.tvDetailSiteBadge.visibility = View.GONE
        updateFavoriteButton(repository.isFavorite(activeItem.detailUrl))
        binding.tvDetailRemark.text = activeItem.remark
        binding.tvDetailRemark.visibility = if (activeItem.remark.isNotBlank()) View.VISIBLE else View.GONE
        binding.tvDetailSynopsis.text = ""
        val detailPosterFallbacks = collectPosterFallbacks(excludeUrl = activeItem.posterUrl)
        imageLoader.load(
            binding.ivDetailPoster,
            activeItem.posterUrl,
            referer = activeItem.site.baseUrl + "/",
            fallbackUrls = detailPosterFallbacks,
        )

        detailJob?.cancel()
        loadOtherEpisodes()
        detailJob = lifecycleScope.launch {
            var hasRenderedCached = false
            try {
                if (!forceRefresh) {
                    val cached = repository.loadCachedDetailSnapshot(item)
                    if (cached != null && cached.first.sourceLines.isNotEmpty()) {
                        hasRenderedCached = true
                        currentDetail = cached.first
                        renderDetail(cached.first, restoreInitialFocus = true)
                        if (!cached.second) {
                            if (resume != null) resumeHistory(resume)
                            return@launch
                        }
                    }
                }
                if (!hasRenderedCached) {
                    binding.detailContentSplit.visibility = View.GONE
                    binding.detailStateOverlay.visibility = View.VISIBLE
                    binding.detailProgress.visibility = View.VISIBLE
                    binding.tvDetailError.text = getString(R.string.vod_loading_detail)
                    binding.btnDetailRetry.visibility = View.GONE
                }
                val detail = try {
                    if (!hasRenderedCached && currentDetailSiteGroup.size > 1) {
                        // 主站無快取且有多個來源時限時 4.5 秒，逾時立刻優先採用已載入的備援站
                        withTimeoutOrNull(4500L) {
                            repository.loadDetail(item, forceRefresh = forceRefresh)
                        } ?: throw java.net.SocketTimeoutException("Detail primary timeout")
                    } else {
                        repository.loadDetail(item, forceRefresh = forceRefresh)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (hasRenderedCached) {
                        if (resume != null && screenMode == ScreenMode.DETAIL) resumeHistory(resume)
                        return@launch
                    }
                    waitForOtherDetail() ?: throw e
                }
                val resolvedDetail = if (detail.sourceLines.isEmpty() && !hasRenderedCached) {
                    waitForOtherDetail() ?: detail
                } else {
                    detail
                }
                if (screenMode != ScreenMode.DETAIL || currentDetailItem?.detailUrl != item.detailUrl) return@launch
                if (resolvedDetail.sourceLines.isNotEmpty() || !hasRenderedCached) {
                    if (resolvedDetail.detailUrl != item.detailUrl) {
                        otherDetails.removeAll { it.detailUrl == resolvedDetail.detailUrl }
                        val altIdx = currentDetailSiteGroup.indexOfFirst { it.detailUrl == resolvedDetail.detailUrl }
                        if (altIdx >= 0) {
                            currentDetailItem = currentDetailSiteGroup[altIdx]
                            detailAltSiteAdapter.setSelectedIndex(altIdx)
                        }
                        binding.tvDetailSiteBadge.setTextColor(
                            runCatching { Color.parseColor(resolvedDetail.site.badgeColorHex) }
                                .getOrDefault(Color.parseColor("#E5A93C"))
                        )
                    }
                    currentDetail = resolvedDetail
                    renderDetail(resolvedDetail, restoreInitialFocus = !hasRenderedCached)
                }
                if (resume != null && screenMode == ScreenMode.DETAIL) resumeHistory(resume)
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

    private fun rebuildEpisodes() {
        val detail = currentDetail ?: return
        episodeCatalog = EpisodeCatalog(detail, selectedDetailLineIndex, otherDetails)
    }

    private fun hasMissingEpisodeGap(): Boolean {
        val list = allEpisodes.filter { !VodRules.isExtra(it.title) }
        if (list.size < 2) return false
        for (i in 0 until list.lastIndex) {
            if (VodRules.gap(list[i], list[i + 1])) return true
        }
        return false
    }

    private fun loadOtherEpisodes() {
        if (otherDetailsJob != null) return
        val owner = currentDetailItem ?: return
        val enabled = repository.enabledSites().toSet()
        // 系列單元劇合輯僅補查「同一單元」的 alternateSources 備援，不混入其他單元故事
        val sourcePool = if (isSeriesCollection(owner)) owner.alternateSources else currentDetailSiteGroup
        if (sourcePool.isEmpty()) return
        val allCandidates = sourcePool.distinctBy { it.detailUrl }
            .filter { it.detailUrl != owner.detailUrl && it.site in enabled }
        if (allCandidates.isEmpty()) return
        val primaryBatch = allCandidates.take(4)
        val overflowBatch = allCandidates.drop(4)
        val ownerLoads = loadGeneration
        loadingSources.value = primaryBatch.size
        val detailLimiter = kotlinx.coroutines.sync.Semaphore(2)
        otherDetailsJob = lifecycleScope.launch {
            suspend fun loadBatch(batch: List<VodItem>) {
                kotlinx.coroutines.coroutineScope {
                    for (candidate in batch) launch fetch@{
                        try {
                            val extra = try {
                                detailLimiter.withPermit {
                                    repository.loadDetail(candidate, forceRefresh = false)
                                }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                return@fetch
                            }
                            if (ownerLoads != loadGeneration ||
                                extra.detailUrl == currentDetail?.detailUrl ||
                                extra.sourceLines.none { line -> line.episodes.any { it.playUrl.isNotBlank() } }
                            ) return@fetch
                            otherDetails.removeAll { it.detailUrl == extra.detailUrl }
                            otherDetails.add(extra)
                            otherDetails.sortBy { loaded -> allCandidates.indexOfFirst { it.detailUrl == loaded.detailUrl } }
                            if (currentDetail == null) return@fetch
                            val previous = allEpisodes
                            rebuildEpisodes()
                            if (previous == allEpisodes) return@fetch
                            if (screenMode == ScreenMode.DETAIL) {
                                renderDetailEpisodes(keepFocus = true)
                            } else if (screenMode == ScreenMode.PLAYER) {
                                val grid = binding.rvPlayerEpisodes
                                val focused = playerEpisodeAdapter.focusedEpisode(grid)
                                playerEpisodeAdapter.submit(allEpisodes, activeUrl = selectedEpisode?.playUrl)
                                val index = allEpisodes.indexOfFirst { it.playUrl == focused?.playUrl }
                                if (index >= 0) restoreEpisodeFocus(grid, index)
                                updatePrevNextButtons()
                            }
                        } finally {
                            if (ownerLoads == loadGeneration) loadingSources.value--
                        }
                    }
                }
            }
            loadBatch(primaryBatch)
            // 前 4 個備援站載入後若仍缺少第 1 集或存在數字集數斷層，自動遞補其餘候選
            if (ownerLoads == loadGeneration && overflowBatch.isNotEmpty() && (!firstReady() || hasMissingEpisodeGap())) {
                loadingSources.value = overflowBatch.size
                loadBatch(overflowBatch)
            }
        }
    }

    private fun renderDetail(detail: VodDetail, restoreInitialFocus: Boolean = true) {
        repository.markFavoriteRead(detail.detailUrl)
        binding.tvDetailTitle.text = VodTitle.toTraditionalDisplay(detail.title)
        binding.tvDetailSiteBadge.visibility = View.GONE
        updateFavoriteButton(repository.isFavorite(detail.detailUrl))
        if (detail.remark.isNotBlank()) {
            binding.tvDetailRemark.visibility = View.VISIBLE
            binding.tvDetailRemark.text = detail.remark
        } else {
            binding.tvDetailRemark.visibility = View.GONE
        }
        binding.tvDetailSynopsis.text = VodTitle.toTraditionalDisplay(detail.synopsis).ifBlank { "無簡介資料" }
        val resolvedPosterUrl = detail.posterUrl.ifBlank {
            currentDetailSiteGroup.firstOrNull { it.posterUrl.isNotBlank() }?.posterUrl
                ?: otherDetails.firstOrNull { it.posterUrl.isNotBlank() }?.posterUrl.orEmpty()
        }
        if (resolvedPosterUrl.isNotBlank()) {
            imageLoader.load(
                binding.ivDetailPoster,
                resolvedPosterUrl,
                referer = detail.site.baseUrl + "/",
                fallbackUrls = collectPosterFallbacks(excludeUrl = resolvedPosterUrl, includeOtherDetails = true),
            )
        }

        val history = detailHistory(detail)
        if (history != null) {
            binding.btnDetailQuickPlay.text = getString(R.string.vod_continue_watch, history.episodeTitle)
            if (restoreInitialFocus) {
                VodRules.resumeTarget(detail.sourceLines, history.playUrl, history.episodeTitle, history.cookieSid)
                    ?.let { selectedDetailLineIndex = it.first }
            }
        } else {
            binding.btnDetailQuickPlay.text = getString(R.string.vod_play_now)
        }

        selectedDetailLineIndex = selectedDetailLineIndex.coerceIn(0, detail.sourceLines.lastIndex.coerceAtLeast(0))
        rebuildEpisodes()
        if (allEpisodes.isEmpty()) {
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

        binding.detailStateOverlay.visibility = View.GONE
        binding.detailContentSplit.visibility = View.VISIBLE

        detailSourceAdapter.submit(
            detail.sourceLines.mapIndexed { idx, line ->
                VodChipItem("line_$idx", "${getString(R.string.vod_line_numbered, idx + 1)} (${VodRules.countUniqueEpisodes(line.episodes)})")
            },
            activeIndex = selectedDetailLineIndex,
        )
        renderDetailEpisodes(autoSelectHistoryRange = restoreInitialFocus)
        if (isTvUi && restoreInitialFocus) {
            if (history != null) {
                binding.btnDetailQuickPlay.post { if (screenMode == ScreenMode.DETAIL) binding.btnDetailQuickPlay.requestFocus() }
            } else {
                binding.rvDetailEpisodes.post {
                    binding.rvDetailEpisodes.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                }
            }
        }
    }

    private fun updateFavoriteButton(isSaved: Boolean) {
        binding.btnDetailFavorite.isSelected = isSaved
        val isSeries = isSeriesCollection()
        binding.btnDetailFavorite.text = when {
            isSeries && isSaved -> "已收藏單元"
            isSeries -> "收藏單元"
            else -> getString(if (isSaved) R.string.vod_favorite_saved else R.string.vod_favorite_add)
        }
        binding.btnDetailFavorite.setTextColor(
            ContextCompat.getColor(
                this,
                if (isSaved) R.color.vod_on_accent else R.color.vod_text_primary,
            )
        )
    }

    private fun restoreEpisodeFocus(grid: RecyclerView, index: Int) {
        val mode = screenMode
        val catalog = episodeCatalog
        grid.scrollToPosition(index)
        grid.post {
            if (screenMode == mode && catalog === episodeCatalog && grid.hasFocus()) {
                focusRecyclerPosition(grid, index, mode)
            }
        }
    }

    private fun renderDetailEpisodes(
        autoSelectHistoryRange: Boolean = false,
        keepFocus: Boolean = false,
        preferredPlayUrl: String? = null,
    ) {
        val detail = currentDetail ?: return
        val ordered = if (episodesDescending) allEpisodes.asReversed() else allEpisodes
        val focused = if (keepFocus) detailEpisodeAdapter.focusedEpisode(binding.rvDetailEpisodes) else null
        val focusIndex = if (focused == null) -1 else ordered.indexOfFirst { it.playUrl == focused.playUrl }
        if (focusIndex >= 0) selectedEpisodeRangeIndex = focusIndex / EPISODE_PAGE_SIZE
        val historyUrl = detailHistory(detail)?.let {
            episodeCatalog?.find(it.playUrl, it.episodeTitle)?.episode?.playUrl
        }
        val rangeTargetUrl = preferredPlayUrl?.takeIf { url ->
            url.isNotBlank() && ordered.any { it.playUrl == url }
        } ?: historyUrl
        binding.tvDetailEpisodeHeader.text = getString(R.string.vod_detail_count, ordered.size)

        val total = ordered.size
        val displaySlice: List<VodEpisode>
        if (total > EPISODE_PAGE_SIZE) {
            val pageCount = (total + EPISODE_PAGE_SIZE - 1) / EPISODE_PAGE_SIZE
            if (autoSelectHistoryRange && !rangeTargetUrl.isNullOrBlank()) {
                val targetIdx = ordered.indexOfFirst { it.playUrl == rangeTargetUrl }
                if (targetIdx >= 0) {
                    selectedEpisodeRangeIndex = targetIdx / EPISODE_PAGE_SIZE
                }
            }
            selectedEpisodeRangeIndex = selectedEpisodeRangeIndex.coerceIn(0, pageCount - 1)
            val ranges = (0 until pageCount).map { page ->
                val start = page * EPISODE_PAGE_SIZE + 1
                val end = ((page + 1) * EPISODE_PAGE_SIZE).coerceAtMost(total)
                VodChipItem("range_$page", VodRules.rangeLabel(total, start, end, episodesDescending))
            }
            binding.rvDetailEpisodeRanges.visibility = View.VISIBLE
            detailEpisodeRangeAdapter.submit(ranges, activeIndex = selectedEpisodeRangeIndex)
            binding.rvDetailEpisodeRanges.scrollToPosition(selectedEpisodeRangeIndex)

            val from = selectedEpisodeRangeIndex * EPISODE_PAGE_SIZE
            val to = (from + EPISODE_PAGE_SIZE).coerceAtMost(total)
            displaySlice = ordered.subList(from, to)
        } else {
            selectedEpisodeRangeIndex = 0
            binding.rvDetailEpisodeRanges.visibility = View.GONE
            displaySlice = ordered
        }

        detailEpisodeAdapter.submit(displaySlice, activeUrl = historyUrl)
        if (focusIndex >= 0) {
            restoreEpisodeFocus(binding.rvDetailEpisodes, focusIndex % EPISODE_PAGE_SIZE)
            return
        }
        if (!historyUrl.isNullOrBlank()) {
            val histPos = displaySlice.indexOfFirst { it.playUrl == historyUrl }
            if (histPos >= 0) {
                binding.rvDetailEpisodes.post {
                    (binding.rvDetailEpisodes.layoutManager as? GridLayoutManager)
                        ?.scrollToPositionWithOffset(histPos, 0)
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
        drawers = PlayerDrawers(
            ui = binding,
            inPlayer = { screenMode == ScreenMode.PLAYER && !isDestroyed && !isFinishing },
            prepareOpen = {
                startupPress.cancel()
                playerController.cancelPendingPlay()
                autoNextJob?.cancel()
                hideControlsJob?.cancel()
                stopOsdRefreshTicker()
                hidePlayerOsd()
                playerController.setWebViewFocusable(false)
            },
            restoreControls = { restore ->
                if (restore) showPlayerControls() else hidePlayerControls(showSmallButton = true)
            },
            selectedIndex = { drawer ->
                if (drawer == PlayerDrawer.SOURCES) currentPlaySourceIndex
                else {
                    val url = selectedEpisode?.playUrl
                    allEpisodes.indexOfFirst { it.playUrl == url }
                }
            },
        )
        val tvLarge = isTvUi && isLargeTvDisplay
        binding.btnPlayerSwitchSource.isSelected = true

        playerSourceAdapter = VodPlaySourceAdapter { index, source ->
            selectPlaySource(index, source)
            drawers.close(restoreTopBar = false)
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
            drawers.close(restoreTopBar = false)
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
            drawers.toggle(PlayerDrawer.SOURCES)
        }
        binding.btnCloseSourceDrawer.setOnClickListener {
            drawers.close()
        }
        binding.btnPlayerEpisodes.setOnClickListener {
            drawers.toggle(PlayerDrawer.EPISODES)
        }
        binding.btnCloseEpisodeDrawer.setOnClickListener {
            drawers.close()
        }
        binding.btnPlayerPrevEp.setOnClickListener {
            stepEpisode(-1)
        }
        binding.btnPlayerNextEp.setOnClickListener {
            stepEpisode(+1)
        }
        binding.btnPlayerSkipIntro.setOnClickListener {
            controls.seekActivePlayerBy(+90, "跳過片頭 +90 秒")
            scheduleAutoHideControls()
        }
        binding.btnPlayerSpeed.setOnClickListener {
            speedIndex = (speedIndex + 1) % SPEED_STEPS.size
            repository.setPlaybackSpeedIndex(speedIndex)
            val nextRate = SPEED_STEPS[speedIndex]
            playerController.setPlaybackRate(nextRate)
            nativePlayerController.setPlaybackRate(nextRate)
            updateSpeedButtonLabel()
            showPlayerStatusPill("播放速度：${formatSpeed(nextRate)}", autoDismissMs = 2000L)
            scheduleAutoHideControls()
        }
        binding.btnPlayerAspect.setOnClickListener {
            val fill = nativePlayerController.toggleFillScreen()
            repository.setFillScreen(fill)
            updateAspectButtonLabel()
            showPlayerStatusPill(
                if (fill) "畫面比例：滿版" else "畫面比例：原比例",
                autoDismissMs = 2000L,
            )
            scheduleAutoHideControls()
        }
        binding.btnPlayerWebMode.setOnClickListener {
            autoNextJob?.cancel()
            val detail = playingDetail
            val src = currentActiveSource
            if (isNativePlayerActive && detail != null && src != null) {
                val curSec = playbackPosition()
                recovery.select(currentPlaySourceIndex, automatic = false)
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
            val detail = playingDetail ?: return@setOnClickListener
            val src = currentActiveSource ?: return@setOnClickListener
            val resume = playbackPosition()
            val webOnly = !isNativePlayerActive && currentNativeAttemptedWebFallback
            autoNextJob?.cancel()
            recovery.select(currentPlaySourceIndex, automatic = false)
            releaseForSwitch()
            showPlayerStatusPill("正在重新載入目前片源…")
            playSourceWithDualEngine(detail.site, src, resume, forceWebView = webOnly)
            scheduleAutoHideControls()
        }
        binding.btnPlayerCrossSite.setOnClickListener {
            val title = currentDetail?.title ?: currentDetailItem?.title ?: return@setOnClickListener
            val alternatives = if (isSeriesCollection()) {
                emptyList()
            } else {
                currentDetailSiteGroup.filter { it.detailUrl != playingDetail?.detailUrl }
            }
            if (alternatives.isEmpty()) {
                closePlayerAndReturnToDetail()
                crossSiteSearchTitle(title)
            } else {
                val labels = alternatives.indices.map { "備援來源 ${it + 1}" } + getString(R.string.vod_cross_site_fallback)
                showManagedDialog(AlertDialog.Builder(this)
                    .setTitle("切換備援來源")
                    .setItems(labels.toTypedArray()) { _, index ->
                        if (screenMode != ScreenMode.PLAYER) return@setItems
                        val chosen = alternatives.getOrNull(index)
                        if (chosen == null) {
                            closePlayerAndReturnToDetail()
                            crossSiteSearchTitle(title)
                        } else {
                            switchPlayerToSite(chosen)
                        }
                    }
                    .setNegativeButton(android.R.string.cancel, null).create())
            }
        }
        binding.btnOsdRewind.setOnClickListener {
            controls.stepRemoteScrub(-1)
            if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
        }
        binding.btnOsdPlayPause.setOnClickListener {
            togglePlayback(isTvUi)
            if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
        }
        binding.btnOsdForward.setOnClickListener {
            controls.stepRemoteScrub(+1)
            if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
        }
        binding.sbOsdProgress.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                binding.tvOsdState.text = getString(R.string.tv_keys)
                if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
            } else if (isNativePlayerActive && !controls.scrubbing) {
                val snap = nativePlayerController.getSnapshot()
                binding.tvOsdState.text = if (snap.isPaused) "已暫停" else "播放中"
            }
        }
        binding.sbOsdProgress.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (!fromUser || lastOsdDurationSec <= 0) return
                val targetSec = progress.coerceIn(0, lastOsdDurationSec)
                binding.tvOsdTime.text = getString(R.string.tv_time, formatDurationSec(targetSec), formatDurationSec(lastOsdDurationSec))
                binding.tvOsdState.text = getString(R.string.tv_jump, formatDurationSec(targetSec))
                if (!controls.dragging) {
                    // TV 遙控器焦點位於進度條上按左右微調時走防抖跳轉
                    controls.scheduleDebouncedSeekTo(targetSec)
                    if (binding.playerTopBar.visibility == View.VISIBLE) scheduleAutoHideControls()
                }
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                controls.beginDrag()
                hideControlsJob?.cancel()
                osdHideJob?.cancel()
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                if (lastOsdDurationSec <= 0) controls.cancelRemoteScrub()
                if (lastOsdDurationSec > 0) {
                    val targetSec = seekBar.progress.coerceIn(0, lastOsdDurationSec)
                    controls.commitSeekTo(targetSec)
                }
                if (binding.playerTopBar.visibility == View.VISIBLE) {
                    scheduleAutoHideControls()
                } else {
                    scheduleOsdAutoHide()
                }
            }
        })
    }

    private fun startPlayback(requested: VodEpisode, resumeOverride: Int? = null, fallback: EpisodeCatalog.Entry? = null) {
        pendingPlayJob?.cancel()
        val entry = fallback ?: episodeCatalog?.find(requested.playUrl, requested.title) ?: return
        fallbackJob?.cancel()
        if (fallback == null) triedDetails.clear()
        triedDetails.add(entry.detail.detailUrl)
        playbackConfirmed = false
        val episode = entry.episode
        val detail = entry.detail
        playingDetail = detail
        // Keep the line and episode list that the user selected from the cached detail.
        detailJob?.cancel()
        startupPress.cancel()
        recovery.invalidate()
        playSourcesJob?.cancel()
        autoNextJob?.cancel()
        streamExtractJob?.cancel()
        hideControlsJob?.cancel()
        lastOsdDurationSec = 0
        controls.cancelRemoteScrub()
        hidePlayerOsd()
        imageLoader.trimMemory()
        if (isNativePlayerActive) nativePlayerController.stopAndRelease() else playerController.stopAndRelease()
        isNativePlayerActive = false
        currentResumeSec = 0
        currentActiveSource = null
        currentPlayingEpisode = episode
        episodeEnded = false
        switchScreen(ScreenMode.PLAYER)
        drawers.close(restoreTopBar = false)
        playerController.setTheaterMode(true)
        updateWebModeButtonLabel()
        updateSpeedButtonLabel()
        updateAspectButtonLabel()

        val initialSources = repository.buildPlaySourcesFromDetail(detail, entry.lineIndex, episode)
        if (initialSources.isEmpty()) {
            Toast.makeText(this, R.string.vod_no_episodes, Toast.LENGTH_SHORT).show()
            switchScreen(ScreenMode.DETAIL)
            return
        }
        val preferredIdx = VodRules.preferredSource(initialSources, episode, detail.sourceLines.getOrNull(entry.lineIndex))
        val activeSource = initialSources.getOrNull(preferredIdx) ?: return
        recovery.start(initialSources, preferredIdx, detail.site.id)

        updatePlayerHeader(detail, episode)
        updatePrevNextButtons()
        playerSourceAdapter.submit(initialSources, preferredIdx)

        playerEpisodeAdapter.submit(allEpisodes, activeUrl = selectedEpisode?.playUrl)

        val savedHistory = detailHistory(detail)
        val resumeSec = (resumeOverride ?: savedHistory?.takeIf { saved ->
            episodeCatalog?.find(saved.playUrl, saved.episodeTitle)?.episode?.playUrl == episode.playUrl
        }?.positionSec)?.takeIf { it >= 15 } ?: 0

        currentResumeSec = resumeSec
        prefetchNextEpJob?.cancel()
        if (detail.site == VodSite.DRAMAQ_XYZ || detail.site == VodSite.DRAMASQ_IO) {
            if (isTvUi) hidePlayerControls(showSmallButton = true) else showPlayerControls()
            showPlayerStatusPill("正在解析 ${detail.title} · ${episode.title} 可用片源…")
            val attempt = recovery.beginAttempt()
            playSourcesJob = lifecycleScope.launch {
                val dynamicSources = try {
                    repository.loadDynamicPlaySources(detail.site, episode.playUrl)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    emptyList()
                }
                lifecycle.withResumed { Unit }
                if (!recovery.accepts(attempt) || screenMode != ScreenMode.PLAYER ||
                    currentPlayingEpisode !== episode) return@launch
                if (dynamicSources.isNotEmpty()) {
                    recovery.start(dynamicSources, 0, detail.site.id)
                    playerSourceAdapter.submit(dynamicSources, 0)
                    updatePlayerHeader(detail, episode)
                    showPlayerStatusPill("正在載入 ${getString(R.string.vod_line_numbered, 1)} (1/${dynamicSources.size})…")
                    playSourceWithDualEngine(detail.site, dynamicSources[0], resumeSec, forceWebView = false)
                } else {
                    showPlayerStatusPill("正在載入影片…")
                    playSourceWithDualEngine(detail.site, activeSource, resumeSec, forceWebView = false)
                }
            }
        } else {
            if (isTvUi) {
                hidePlayerControls(showSmallButton = true)
                showPlayerStatusPill(
                    "正在載入 ${detail.title} · ${episode.title}（${preferredIdx + 1}/${initialSources.size}）…"
                )
            } else {
                showPlayerStatusPill("正在載入 ${getString(R.string.vod_line_numbered, preferredIdx + 1)} (${preferredIdx + 1}/${initialSources.size})…")
                showPlayerControls()
            }
            playSourceWithDualEngine(detail.site, activeSource, resumeSec, forceWebView = false)
        }
    }

    private fun playbackPosition(): Int {
        if (episodeEnded) return 0
        val observed = if (isNativePlayerActive) nativePlayerController.getSnapshot().currentSec
            else playerController.lastKnownPositionSec
        return recovery.resumePosition(observed, currentResumeSec)
    }

    private fun releaseForSwitch() {
        startupPress.cancel()
        recovery.invalidate()
        streamExtractJob?.cancel()
        controls.cancelRemoteScrub()
        stopOsdRefreshTicker()
        if (isNativePlayerActive) nativePlayerController.stopAndRelease() else playerController.stopAndRelease()
        isNativePlayerActive = false
    }

    private fun selectPlaySource(index: Int, source: VodPlaySource, isAutoFallback: Boolean = false) {
        val detail = playingDetail ?: return
        val episode = currentPlayingEpisode ?: return
        if (screenMode != ScreenMode.PLAYER || currentPlaySources.getOrNull(index) !== source) return
        if (playSourcesJob?.isActive == true && currentActiveSource == null) return
        autoNextJob?.cancel()
        if (!episodeEnded && !isAutoFallback && !recovery.exhausted && index == currentPlaySourceIndex && currentActiveSource === source &&
            (isNativePlayerActive || playerController.lastKnownPositionSec > 0)) {
            showPlayerControls()
            return
        }
        currentResumeSec = playbackPosition()
        releaseForSwitch()
        playSourcesJob?.cancel()
        recovery.select(index, automatic = isAutoFallback)
        playSourceStartNs = System.nanoTime()
        playerSourceAdapter.submit(currentPlaySources, index)
        updatePlayerHeader(detail, episode)
        val lineName = getString(R.string.vod_line_numbered, index + 1)
        val statusMsg = if (isAutoFallback) {
            "自動切換至$lineName (${index + 1}/${currentPlaySources.size})…"
        } else {
            "正在載入$lineName (${index + 1}/${currentPlaySources.size})…"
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
        fallbackJob?.cancel()
        playbackConfirmed = false
        val attempt = recovery.beginAttempt()
        streamExtractJob?.cancel()
        episodeEnded = false
        currentActiveSource = source
        currentResumeSec = resumeSec
        currentNativeAttemptedWebFallback = forceWebView

        if (forceWebView) {
            startWebViewEngine(site, source, resumeSec, enableSniffing = false)
            return
        }

        // 已有直連串流（MacCMS API 等）時直接同步進原生硬解，免去額外協程等待
        if (source.directStreamUrl.isNotBlank() && VodStreamExtractor.isProbableMediaStreamUrl(source.directStreamUrl)) {
            val streamUrl = source.directStreamUrl.trim()
            val referer = if (site.isMacCmsApi || source.playUrl.substringBefore('#') == streamUrl) {
                ""
            } else {
                source.playUrl.substringBefore('#')
            }
            startNativeEngine(VodExtractedStream(streamUrl = streamUrl, referer = referer), resumeSec)
            return
        }

        streamExtractJob = lifecycleScope.launch {
            val extracted = try {
                // 限制純 HTTP 提取最多 4 秒，避免慢站點拖慢起播
                withTimeoutOrNull(4000L) {
                    VodStreamExtractor.extractDirectStream(httpClient, site, source)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            lifecycle.withResumed { Unit }
            if (!recovery.accepts(attempt) || screenMode != ScreenMode.PLAYER ||
                currentActiveSource !== source) return@launch
            if (extracted != null) {
                startNativeEngine(extracted, resumeSec)
            } else {
                startWebViewEngine(site, source, resumeSec, enableSniffing = true)
            }
        }
    }

    private fun startNativeEngine(stream: VodExtractedStream, resumeSec: Int) {
        controls.cancelRemoteScrub()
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
        controls.cancelRemoteScrub()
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
        startupPress.take(android.os.SystemClock.uptimeMillis())?.let { pressedAt ->
            playerController.continueStartupPress(pressedAt) { showPlayerStatusPill(it, 1800L) }
        }
        if (isTvUi && screenMode == ScreenMode.PLAYER &&
            !drawers.isOpen) {
            hidePlayerControls(showSmallButton = false)
        }
    }

    private fun promoteSniffedStreamToNative(stream: VodExtractedStream) {
        if (screenMode != ScreenMode.PLAYER || isNativePlayerActive) return
        if (currentNativeAttemptedWebFallback || recovery.exhausted) return
        showPlayerStatusPill("已切換至原生硬體解碼播放…", autoDismissMs = 2400L)
        currentResumeSec = playbackPosition()
        startNativeEngine(stream, currentResumeSec)
    }

    private fun handleNativePlaybackError(reason: String) {
        if (screenMode != ScreenMode.PLAYER || !isNativePlayerActive) return
        val detail = playingDetail
        val source = currentActiveSource
        currentResumeSec = playbackPosition()
        val stalled = reason == VodNativePlayerController.STALL_TIMEOUT
        val isSslError = reason == VodNativePlayerController.SSL_HANDSHAKE_ERROR
        val isDirectM3u8Only = detail != null && source != null &&
            detail.site.isMacCmsApi && source.playUrl.contains(".m3u8", ignoreCase = true)
        if (!isSslError && !isDirectM3u8Only && detail != null && source != null && recovery.shouldTryWeb(stalled, currentNativeAttemptedWebFallback)) {
            currentNativeAttemptedWebFallback = true
            showPlayerStatusPill("原生硬解切換為網頁模式保底播放…", autoDismissMs = 3000L)
            startWebViewEngine(detail.site, source, currentResumeSec, enableSniffing = false)
            return
        }
        handleSourceStalled()
    }


    private fun refreshCurrentPlayerHeader() {
        val detail = playingDetail ?: return
        val episode = currentPlayingEpisode ?: return
        updatePlayerHeader(detail, episode)
    }

    private fun handleSourceStalled() {
        if (screenMode != ScreenMode.PLAYER || recovery.exhausted || episodeEnded) return
        val stalledDetail = playingDetail
        val stalledSource = currentActiveSource ?: currentPlaySources.getOrNull(currentPlaySourceIndex)
        if (stalledDetail != null && stalledSource != null) {
            repository.healthMonitor.recordLineFailure(stalledDetail.site, stalledSource.label)
        }
        recovery.record(false)
        val nextIndex = recovery.nextIndex()
        if (nextIndex != null) {
            val nextSource = currentPlaySources[nextIndex]
            selectPlaySource(nextIndex, nextSource, isAutoFallback = true)
        } else {
            recovery.fail()
            startupPress.cancel()
            val failed = currentPlayingEpisode ?: return
            val position = playbackPosition()
            fun candidate() = episodeCatalog?.fallback(failed.title, triedDetails)
            fallbackJob?.cancel()
            fallbackJob = lifecycleScope.launch {
                if (candidate() == null && loadingSources.value > 0) {
                    showPlayerStatusPill("正在自動尋找備援線路…")
                    withTimeoutOrNull(5000L) { loadingSources.first { it == 0 || candidate() != null } }
                }
                if (screenMode != ScreenMode.PLAYER || currentPlayingEpisode !== failed || !recovery.exhausted) return@launch
                val next = candidate()
                if (next != null && isActivityResumed && !drawers.isOpen && activeDialog?.isShowing != true) {
                    startPlayback(next.episode, position, next)
                } else {
                    showPlayerControls()
                    showPlayerStatusPill("暫時無法播放，請按確定重試、切換線路或搜尋同片", autoDismissMs = 0L)
                }
            }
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

    private fun togglePlayback(remote: Boolean, command: PlaybackCommand = PlaybackCommand.TOGGLE) {
        if (command != PlaybackCommand.TOGGLE) startupPress.cancel()
        if (remote && command == PlaybackCommand.TOGGLE && !isNativePlayerActive &&
            (playSourcesJob?.isActive == true || streamExtractJob?.isActive == true)) {
            if (startupPress.remember(android.os.SystemClock.uptimeMillis())) {
                showPlayerStatusPill("正在解析片源，無須再按 OK", 1800L)
            }
            return
        }
        if (episodeEnded) {
            autoNextJob?.cancel()
            if (command == PlaybackCommand.PAUSE) {
                hidePlayerStatusPill()
                showPlayerControls()
                return
            }
            currentPlayingEpisode?.let { startPlayback(it, resumeOverride = 0) }
        } else {
            controls.applyPlaybackCommand(command, remote)
        }
    }

    private fun stepEpisode(delta: Int) {
        val episode = selectedEpisode ?: return
        val episodes = allEpisodes
        val next = VodRules.adjacentEpisode(episodes, episode, delta)
        if (next == null) {
            Toast.makeText(
                this,
                if (delta > 0) "已是最後一集" else "已是第一集",
                Toast.LENGTH_SHORT,
            ).show()
            return
        }
        if (VodRules.gap(episode, next)) {
            Toast.makeText(this, "中間有缺集，切換至 ${next.title}", Toast.LENGTH_LONG).show()
        }
        startPlayback(next)
    }

    private fun switchPlayerToSite(chosen: VodItem) {
        val currentEp = currentPlayingEpisode ?: run {
            closePlayerAndReturnToDetail()
            openDetail(chosen, preserveSiteGroup = true)
            return
        }
        val resumePos = playbackPosition()
        val singleFeature = VodRules.episodeOrder(currentEp.title) == null &&
            allEpisodes.count { !VodRules.isExtra(it.title) } == 1
        val existing = (listOfNotNull(currentDetail) + otherDetails).firstOrNull { it.detailUrl == chosen.detailUrl }
        if (existing != null) {
            val matched = episodeCatalog?.findInDetail(existing, currentEp.title, singleFeature)
            if (matched != null) {
                startPlayback(matched.episode, resumeOverride = resumePos, fallback = matched)
                return
            }
            Toast.makeText(this, "目前備援找不到「${currentEp.title}」", Toast.LENGTH_SHORT).show()
            closePlayerAndReturnToDetail()
            openDetail(chosen, preserveSiteGroup = true)
            return
        }

        val ownerLoads = loadGeneration
        showPlayerStatusPill("正在切換備援線路…")
        fallbackJob?.cancel()
        fallbackJob = lifecycleScope.launch {
            val loaded = withTimeoutOrNull(8000L) {
                try {
                    repository.loadDetail(chosen, forceRefresh = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }
            if (screenMode != ScreenMode.PLAYER || currentPlayingEpisode !== currentEp || ownerLoads != loadGeneration) return@launch
            if (loaded != null && loaded.sourceLines.any { line -> line.episodes.any { it.playUrl.isNotBlank() } }) {
                if (loaded.detailUrl != currentDetail?.detailUrl) {
                    otherDetails.removeAll { it.detailUrl == loaded.detailUrl }
                    otherDetails.add(loaded)
                    rebuildEpisodes()
                }
                val matched = episodeCatalog?.findInDetail(loaded, currentEp.title, singleFeature)
                if (matched != null) {
                    startPlayback(matched.episode, resumeOverride = resumePos, fallback = matched)
                    return@launch
                }
            }
            Toast.makeText(this@VodBrowser, "目前備援找不到「${currentEp.title}」", Toast.LENGTH_SHORT).show()
            closePlayerAndReturnToDetail()
            openDetail(chosen, preserveSiteGroup = true)
        }
    }

    private fun applySavedCachePolicy() {
        val profile = repository.getCacheProfile()
        val ttlMode = repository.getCacheTtlMode()
        httpClient.updateCachePolicy(cacheTtlMs = ttlMode.ttlMs, maxCacheBytes = profile.pageBytes)
        imageLoader.updateDiskPolicy(
            maxBytes = profile.posterBytes,
            maxAgeMs = profile.retentionDays * 24L * 60L * 60L * 1000L,
            indexLimit = profile.indexLimit,
        )
    }

    private fun collectPosterFallbacks(
        excludeUrl: String,
        includeOtherDetails: Boolean = false,
    ): List<Pair<String, String?>> {
        val candidates = buildList {
            for (item in currentDetailSiteGroup) {
                add(item.posterUrl to (item.site.baseUrl + "/"))
            }
            if (includeOtherDetails) {
                for (detail in otherDetails) {
                    add(detail.posterUrl to (detail.site.baseUrl + "/"))
                }
            }
        }
        return candidates
            .filter { it.first.isNotBlank() && it.first != excludeUrl }
            .distinctBy { it.first }
            .take(2)
    }

    private suspend fun waitForOtherDetail(timeoutMs: Long = 4000L): VodDetail? {
        if (otherDetails.isEmpty()) {
            withTimeoutOrNull(timeoutMs) {
                loadingSources.first { it == 0 || otherDetails.isNotEmpty() }
            }
        }
        return otherDetails.firstOrNull()
    }

    private fun updatePlayerHeader(detail: VodDetail, episode: VodEpisode) {
        binding.tvPlayerTitle.text = getString(R.string.tv_pair, detail.title, episode.title)
        val lineLabel = getString(R.string.vod_line_numbered, currentPlaySourceIndex + 1)
        val sourceCountHint = if (currentPlaySources.size > 1) {
            " (${currentPlaySourceIndex + 1}/${currentPlaySources.size})"
        } else {
            ""
        }
        binding.btnPlayerCrossSite.text = if (currentDetailSiteGroup.size > 1)
            "切換備援（" + currentDetailSiteGroup.size + " 組）" else getString(R.string.vod_cross_site_fallback)
        binding.tvPlayerSubtitle.text = "$lineLabel$sourceCountHint"
    }

    private fun updatePrevNextButtons() {
        val episode = selectedEpisode ?: return
        val episodes = allEpisodes
        binding.btnPlayerPrevEp.alpha = if (VodRules.adjacentEpisode(episodes, episode, -1) != null) 1.0f else 0.4f
        binding.btnPlayerNextEp.alpha = if (VodRules.adjacentEpisode(episodes, episode, 1) != null) 1.0f else 0.4f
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
        if (screenMode != ScreenMode.PLAYER || episodeEnded || !playbackConfirmed || recovery.exhausted) return
        val detail = playingDetail ?: return
        val episode = currentPlayingEpisode ?: return
        episodeEnded = true
        currentResumeSec = 0
        repository.updateWatchProgress(detail.detailUrl, episode.playUrl, 0, 0, ended = true)
        if (drawers.isOpen || activeDialog?.isShowing == true) return
        fun next() = selectedEpisode?.let { VodRules.adjacentEpisode(allEpisodes, it, 1) }
        fun ready() = next()?.let { !VodRules.gap(episode, it) } == true
        autoNextJob?.cancel()
        autoNextJob = lifecycleScope.launch {
            if (!ready() && loadingSources.value > 0) {
                showPlayerStatusPill("正在確認下一集…", autoDismissMs = 8000L)
                withTimeoutOrNull(8000L) { loadingSources.first { it == 0 || ready() } }
            }
            if (!isActivityResumed || currentPlayingEpisode !== episode || drawers.isOpen || activeDialog?.isShowing == true) return@launch
            if (!ready()) {
                showPlayerControls()
                val later = next()
                if (later != null) showPlayerStatusPill("中間有缺集，已暫停連播。下一個可看的是 ${later.title}", 5500L)
                else hidePlayerStatusPill()
                if (isTvUi) binding.btnPlayerEpisodes.requestFocus()
                return@launch
            }
            showPlayerStatusPill(getString(R.string.vod_auto_next_toast), autoDismissMs = 2600L)
            delay(2500L)
            if (interaction.allowAutoNext(
                    isActivityResumed, screenMode == ScreenMode.PLAYER && currentPlayingEpisode === episode,
                    drawers.isOpen, activeDialog?.isShowing == true,
                )) {
                next()?.takeUnless { VodRules.gap(episode, it) }?.let { startPlayback(it) }
            }
        }
    }



    private fun showPlayerControls() {
        if (screenMode != ScreenMode.PLAYER || drawers.isOpen) return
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
        if (!controls.dragging && !controls.pending) {
            hidePlayerOsd()
        }
        if (!drawers.isOpen
        ) {
            playerController.setWebViewFocusable(true)
        }
    }

    private fun scheduleAutoHideControls() {
        hideControlsJob?.cancel()
        if (drawers.isOpen ||
            controls.dragging
        ) {
            return
        }
        hideControlsJob = lifecycleScope.launch {
            delay(6500L)
            if (screenMode == ScreenMode.PLAYER &&
                !controls.dragging &&
                !drawers.isOpen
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
                if (!controls.scrubbing) {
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
            if (!controls.dragging) {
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
            if (!controls.dragging &&
                !controls.pending &&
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
        val catalog = episodeCatalog ?: return
        val episode = selectedEpisode ?: return
        val episodes = allEpisodes
        val nextEp = VodRules.adjacentEpisode(episodes, episode, 1) ?: return
        val detail = catalog.find(nextEp.playUrl, nextEp.title)?.detail ?: return
        prefetchNextEpJob?.cancel()
        prefetchNextEpJob = lifecycleScope.launch {
            repository.prefetchNextEpisodeSources(detail.site, nextEp.playUrl)
        }
    }

    private fun saveCurrentPlaybackProgress(snapshot: VodPlaybackSnapshot) {
        if (episodeEnded || !playbackConfirmed) return
        if (snapshot.currentSec > 0) currentResumeSec = snapshot.currentSec
        val detail = playingDetail ?: return
        val episode = currentPlayingEpisode ?: return
        repository.updateWatchProgress(
            detailUrl = detail.detailUrl,
            playUrl = episode.playUrl,
            positionSec = snapshot.currentSec,
            durationSec = snapshot.durationSec,
        )
    }

    private fun captureAndSaveCurrentProgress(onCaptured: (() -> Unit)? = null) {
        if (screenMode != ScreenMode.PLAYER || episodeEnded || !playbackConfirmed) {
            onCaptured?.invoke()
            return
        }
        val detail = playingDetail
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
        // WebView may be destroyed before its asynchronous snapshot comes back.
        val lastKnown = playerController.lastKnownPositionSec
        if (lastKnown > 0) {
            val saved = repository.findHistoryForShow(detail.detailUrl)
            val duration = saved?.takeIf { it.playUrl == episode.playUrl }?.durationSec ?: 0
            repository.updateWatchProgress(detail.detailUrl, episode.playUrl, lastKnown, duration)
        }
        playerController.queryPlaybackSnapshot { snap ->
            if (episodeEnded || currentPlayingEpisode !== episode) return@queryPlaybackSnapshot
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
        if (screenMode != ScreenMode.PLAYER) return
        captureAndSaveCurrentProgress()
        startupPress.cancel()
        recovery.invalidate()
        currentActiveSource = null
        fallbackJob?.cancel()
        playSourcesJob?.cancel()
        streamExtractJob?.cancel()
        prefetchNextEpJob?.cancel()
        autoNextJob?.cancel()
        hideControlsJob?.cancel()
        controls.cancelRemoteScrub()
        hidePlayerStatusPill()
        hidePlayerOsd()
        switchScreen(ScreenMode.DETAIL)
        drawers.close(restoreTopBar = false)
        binding.playerTopBar.visibility = View.GONE
        binding.btnPlayerShowControls.visibility = View.GONE
        val returnedEpisode = currentPlayingEpisode
        val returnedPlayUrl = returnedEpisode?.let { ep ->
            episodeCatalog?.find(ep.playUrl, ep.title)?.episode?.playUrl ?: ep.playUrl
        }
        currentPlayingEpisode = null
        currentResumeSec = 0
        lastOsdDurationSec = 0
        nativePlayerController.stopAndRelease()
        playerController.stopAndRelease()
        isNativePlayerActive = false
        playingDetail = null
        val activeHistoryUrl = currentDetail?.let { detail ->
            detailHistory(detail)?.let {
                binding.btnDetailQuickPlay.text = getString(R.string.vod_continue_watch, it.episodeTitle)
                episodeCatalog?.find(it.playUrl, it.episodeTitle)?.episode?.playUrl ?: it.playUrl
            }
        }
        // 先以剛退出的集數定位完整清單所屬 40 集分頁，避免未確認起播時焦點被舊歷史紀錄拉回舊頁
        renderDetailEpisodes(autoSelectHistoryRange = true, preferredPlayUrl = returnedPlayUrl)
        if (isTvUi) {
            val targetIdx = detailEpisodeAdapter.indexOfPlayUrl(returnedPlayUrl)
                .takeIf { it >= 0 }
                ?: detailEpisodeAdapter.indexOfPlayUrl(activeHistoryUrl)
            if (targetIdx >= 0) {
                focusRecyclerPosition(binding.rvDetailEpisodes, targetIdx, ScreenMode.DETAIL)
            } else {
                binding.btnDetailQuickPlay.post {
                    if (screenMode == ScreenMode.DETAIL && currentDetail != null) {
                        binding.btnDetailQuickPlay.requestFocus()
                    }
                }
            }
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

    private fun confirmPlayback() {
        if (screenMode != ScreenMode.PLAYER || playbackConfirmed || episodeEnded || recovery.exhausted) return
        val detail = playingDetail ?: return
        val episode = currentPlayingEpisode ?: return
        val source = currentActiveSource ?: return
        playbackConfirmed = true
        recovery.record(true)
        val startupMs = if (playSourceStartNs > 0L) {
            ((System.nanoTime() - playSourceStartNs) / 1_000_000L).coerceAtLeast(1L)
        } else {
            1000L
        }
        repository.healthMonitor.recordLineSuccess(detail.site, source.label, startupMs)
        saveWatchHistory(detail, episode, source)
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
                positionSec = currentResumeSec,
                alternateSources = VodRules.alternates(detail.detailUrl, currentDetailSiteGroup),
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

    private fun restoreBrowsePosition() {
        if (returnToResume) {
            if (isTvUi) binding.btnResume.post {
                if (screenMode == ScreenMode.BROWSE && !binding.btnResume.requestFocus()) focusCatalogPosition(0)
            }
            return
        }
        val url = returnCardUrl ?: return
        catalogAdapter.afterCommit {
            if (screenMode != ScreenMode.BROWSE || catalogAdapter.currentCount() == 0) return@afterCommit
            val found = VodRules.indexOfCard(catalogAdapter.submitted, url)
            val target = if (found >= 0) found else lastFocusedCatalogPos.coerceIn(0, catalogAdapter.currentCount() - 1)
            val manager = binding.rvCatalog.layoutManager as GridLayoutManager
            manager.scrollToPositionWithOffset(target, returnCardOffset)
            if (isTvUi) binding.rvCatalog.postOnAnimation {
                if (screenMode == ScreenMode.BROWSE) focusCatalogPosition(target)
            }
        }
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
                    drawers.isOpen -> drawers.close()
                    playerController.isInCustomFullscreen -> playerController.exitCustomFullscreen()
                    binding.playerTopBar.visibility == View.VISIBLE -> hidePlayerControls(showSmallButton = true)
                    else -> closePlayerAndReturnToDetail()
                }
            }

            ScreenMode.DETAIL -> {
                detailJob?.cancel()
                pendingPlayJob?.cancel()
                otherDetailsJob?.cancel()
                switchScreen(ScreenMode.BROWSE)
                refreshCatalogActions()
                when (browseMode) {
                    BrowseMode.FAVORITES -> showFavorites()
                    BrowseMode.HISTORY -> showWatchHistory()
                    else -> Unit
                }
                restoreBrowsePosition()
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
                    val grid = binding.rvCatalog.layoutManager as? GridLayoutManager
                    val firstVis = grid?.findFirstVisibleItemPosition() ?: 0
                    val inCatalog = binding.rvCatalog.hasFocus()
                    if (firstVis > 0) {
                        grid?.scrollToPositionWithOffset(0, 0)
                        if (isTvUi) {
                            binding.rvCatalog.post { focusCatalogPosition(0) }
                        }
                        return
                    }
                    if (isTvUi && inCatalog) {
                        focusSelectedNavItem()
                        return
                    }
                    val now = System.currentTimeMillis()
                    if (now - lastBackExitMs < 2200L) {
                        finish()
                    } else {
                        lastBackExitMs = now
                        Toast.makeText(this, R.string.vod_press_back_again_exit, Toast.LENGTH_SHORT).show()
                        if (isTvUi) {
                            focusSelectedNavItem()
                        }
                    }
                }
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val okKey = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
            event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        if (event.action == KeyEvent.ACTION_UP && okKey && interaction.releaseOk(event.downTime)) return true
        if (screenMode == ScreenMode.PLAYER && event.action == KeyEvent.ACTION_UP) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                    KeyEvent.KEYCODE_MEDIA_PLAY,
                    KeyEvent.KEYCODE_MEDIA_PAUSE,
                    -> return true
            }
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            if (screenMode == ScreenMode.BROWSE && isTvUi && currentFocus == null &&
                (event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                    event.keyCode == KeyEvent.KEYCODE_ENTER)
            ) {
                focusSelectedNavItem()
                return true
            }
            if (screenMode == ScreenMode.BROWSE && isTvUi && handleBrowseDpadKey(event.keyCode)) {
                return true
            }
            if (screenMode == ScreenMode.DETAIL && isTvUi && handleDetailDpadKey(event.keyCode)) {
                return true
            }
            if (screenMode == ScreenMode.PLAYER) {
                val drawersClosed = !drawers.isOpen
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
                    if (event.repeatCount != 0) return true
                    if (drawers.isOpen) drawers.close(restoreTopBar = false)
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
                        val command = when (event.keyCode) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> PlaybackCommand.PLAY
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> PlaybackCommand.PAUSE
                            else -> PlaybackCommand.TOGGLE
                        }
                        if (event.repeatCount == 0) togglePlayback(remote = true, command = command)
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

                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (interaction.pressOk(event.downTime, event.repeatCount != 0, canTogglePlayWithOk)) {
                            if (event.repeatCount == 0) togglePlayback(remote = true)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_MEDIA_REWIND -> {
                        if (drawersClosed) {
                            controls.stepRemoteScrub(-1)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                        if (drawersClosed) {
                            controls.stepRemoteScrub(+1)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (overlaysHidden) {
                            controls.stepRemoteScrub(-1)
                            return true
                        }
                    }

                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (overlaysHidden) {
                            controls.stepRemoteScrub(+1)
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
                            drawers.toggle(PlayerDrawer.SOURCES)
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

    private fun selectedNavPosition(): Int = when (browseMode) {
        BrowseMode.FAVORITES -> 1 + VodMainSection.entries.size
        BrowseMode.HISTORY -> 2 + VodMainSection.entries.size
        else -> 1 + VodMainSection.entries.indexOf(selectedSection)
    }

    private fun focusSelectedNavItem() {
        val navIdx = selectedNavPosition()
        val item = binding.rvNavRail.findViewHolderForAdapterPosition(navIdx)?.itemView
            ?: binding.rvNavRail.findViewHolderForAdapterPosition(1)?.itemView
        item?.requestFocus()
    }

    private fun visibleTopBarButtons(): List<View> = listOf(
        binding.btnSearchClear,
        binding.btnClearHistory,
        binding.btnSearchOpen,
        binding.btnCatalogSort,
        binding.btnRefresh,
        binding.btnSettings,
    ).filter { it.visibility == View.VISIBLE && it.isFocusable }

    private fun isSubCategoryBarVisible(): Boolean =
        binding.subCategoryGroup.visibility == View.VISIBLE &&
            binding.rvSubCategories.visibility == View.VISIBLE &&
            subCategoryAdapter.itemCount > 0

    private fun isResumeBarVisible(): Boolean =
        binding.catalogActions.visibility == View.VISIBLE &&
            binding.btnResume.visibility == View.VISIBLE

    private fun focusSubCategoryTarget(preferLast: Boolean = false): Boolean {
        if (!isSubCategoryBarVisible()) return false
        val targetPos = if (preferLast) {
            (subCategoryAdapter.itemCount - 1).coerceAtLeast(0)
        } else {
            activeSubCategories.indexOf(selectedCategory).coerceIn(0, subCategoryAdapter.itemCount - 1)
        }
        focusRecyclerPosition(binding.rvSubCategories, targetPos, ScreenMode.BROWSE)
        return true
    }

    private fun focusCatalogTopVisible(): Boolean {
        if (catalogAdapter.itemCount <= 0) return false
        val grid = binding.rvCatalog.layoutManager as? GridLayoutManager ?: return false
        val first = grid.findFirstVisibleItemPosition().coerceAtLeast(0)
        focusCatalogPosition(first.coerceAtMost(catalogAdapter.itemCount - 1))
        return true
    }

    private fun handleBrowseDpadKey(keyCode: Int): Boolean {
        val focused = currentFocus ?: return false
        val topButtons = visibleTopBarButtons()
        val topIdx = topButtons.indexOfFirst { it === focused }
        if (topIdx >= 0) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (topIdx + 1 < topButtons.size) {
                        topButtons[topIdx + 1].requestFocus()
                    }
                    true
                }

                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (topIdx > 0) {
                        topButtons[topIdx - 1].requestFocus()
                    } else if (!focusSubCategoryTarget(preferLast = true)) {
                        focusSelectedNavItem()
                    }
                    true
                }

                KeyEvent.KEYCODE_DPAD_UP -> true

                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    when {
                        isSubCategoryBarVisible() -> focusSubCategoryTarget()
                        isResumeBarVisible() -> binding.btnResume.requestFocus()
                        else -> focusCatalogTopVisible()
                    }
                }

                else -> false
            }
        }

        val subView = binding.rvSubCategories.findContainingItemView(focused)
        if (subView != null) {
            val subPos = binding.rvSubCategories.getChildAdapterPosition(subView)
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> topButtons.firstOrNull()?.requestFocus() == true

                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (subPos >= 0 && subPos >= subCategoryAdapter.itemCount - 1) {
                        topButtons.firstOrNull()?.requestFocus() == true
                    } else {
                        false
                    }
                }

                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (subPos == 0) {
                        focusSelectedNavItem()
                        true
                    } else {
                        false
                    }
                }

                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    when {
                        isResumeBarVisible() -> binding.btnResume.requestFocus()
                        else -> focusCatalogTopVisible()
                    }
                }

                else -> false
            }
        }

        if (focused === binding.btnResume) {
            return when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    when {
                        isSubCategoryBarVisible() -> focusSubCategoryTarget()
                        else -> topButtons.firstOrNull()?.requestFocus() == true
                    }
                }

                KeyEvent.KEYCODE_DPAD_RIGHT -> topButtons.firstOrNull()?.requestFocus() == true

                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    focusSelectedNavItem()
                    true
                }

                KeyEvent.KEYCODE_DPAD_DOWN -> focusCatalogTopVisible()

                else -> false
            }
        }

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val fromNav = binding.rvNavRail.findContainingItemView(focused) != null
                val fromYear = binding.rvYearRail.findContainingItemView(focused) != null
                if (fromNav || fromYear) {
                    if (focusCatalogTopVisible()) return true
                    if (focusSubCategoryTarget()) return true
                    if (isResumeBarVisible()) {
                        binding.btnResume.requestFocus()
                        return true
                    }
                    if (topButtons.firstOrNull()?.requestFocus() == true) return true
                }
            }

            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (binding.rvYearRail.findContainingItemView(focused) != null) {
                    return true
                }
                val itemView = binding.rvCatalog.findContainingItemView(focused)
                if (itemView != null) {
                    val pos = binding.rvCatalog.getChildAdapterPosition(itemView)
                    if (pos >= 0 && catalogColumns > 0 && pos % catalogColumns == 0) {
                        val navItem = binding.rvNavRail.findViewHolderForAdapterPosition(selectedNavPosition())?.itemView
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
                    if (isResumeBarVisible()) {
                        binding.btnResume.requestFocus()
                        return true
                    }
                    if (isSubCategoryBarVisible() && (cols <= 2 || pos < 2)) {
                        return focusSubCategoryTarget()
                    }
                    return topButtons.firstOrNull()?.requestFocus() == true
                }
            }

            KeyEvent.KEYCODE_DPAD_DOWN -> {
                val yearView = binding.rvYearRail.findContainingItemView(focused)
                if (yearView != null) {
                    val yPos = binding.rvYearRail.getChildAdapterPosition(yearView)
                    val yTotal = yearRailAdapter.itemCount
                    if (yPos >= 0 && yTotal > 0 && yPos >= yTotal - 1) {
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
                        if (triggerLoadPos >= total - cols * 2 && !catalog.isLoadingMore && catalog.hasMore) {
                            catalog.loadMoreCatalog()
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
        catalog.releasePinTop()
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
            val railDp = if (isLargeTvDisplay) 164f else 142f
            val cardWidthDp = if (isLargeTvDisplay) 142f else 116f
            val contentWidthDp = (widthDp - railDp).coerceAtLeast(360f)
            (contentWidthDp / cardWidthDp).toInt().coerceIn(4, 6)
        } else {
            val isPortrait = resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT
            if (isPortrait) {
                (widthDp / 112f).toInt().coerceIn(2, 4)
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
        startupPress.cancel()
        isActivityResumed = false
        unregisterNetworkCallback()
        fallbackJob?.cancel()
        interaction.reset()
        autoNextJob?.cancel()
        captureAndSaveCurrentProgress()
        nativePlayerController.onPause()
        playerController.onPause()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        isActivityResumed = true
        registerNetworkCallback()
        binding.rvCatalog.setItemViewCacheSize(posterViewLimit)
        nativePlayerController.onResume()
        playerController.onResume()
        SystemUiUtils.hideSystemBars(window)
        updateController.onResume()
        refreshYearOptionsIfNeeded()
        if (screenMode == ScreenMode.BROWSE && browseMode == BrowseMode.CATEGORY) {
            catalog.refreshIncompleteCategoryInPlace()
        }
        if (warmupCompleted &&
            backgroundWarmupJob?.isActive != true &&
            System.currentTimeMillis() - lastWarmupCompletedAtMs >= repository.getCacheTtlMode().ttlMs
        ) {
            startBackgroundWarmup(initialDelayMs = 2000L)
        }
    }

    private fun registerNetworkCallback() {
        if (networkCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(request, networkCallback)
            networkCallbackRegistered = true
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkCallbackRegistered) return
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(networkCallback) }
        networkCallbackRegistered = false
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::imageLoader.isInitialized) return
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            binding.rvCatalog.setItemViewCacheSize(0)
            binding.rvCatalog.recycledViewPool.clear()
        }
        when {
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> {
                imageLoader.clearMemoryOnly()
                repository.clearMemoryCache()
            }

            level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> {
                imageLoader.trimMemory()
            }
        }
    }

    override fun onDestroy() {
        catalog.cancel()
        detailJob?.cancel()
        otherDetailsJob?.cancel()
        recovery.invalidate()
        playSourcesJob?.cancel()
        streamExtractJob?.cancel()
        prefetchNextEpJob?.cancel()
        autoNextJob?.cancel()
        hideControlsJob?.cancel()
        statusPillHideJob?.cancel()
        osdHideJob?.cancel()
        osdRefreshJob?.cancel()
        controls.cancelRemoteScrub()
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
