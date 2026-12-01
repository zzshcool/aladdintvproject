package com.aladdin.tv.vod.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import com.aladdin.tv.vod.model.VodPlaySource
import com.aladdin.tv.vod.model.VodSite
import com.aladdin.tv.vod.network.VodHttpClient
import com.aladdin.tv.vod.parser.VodExtractedStream
import com.aladdin.tv.vod.parser.VodStreamExtractor
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale

data class VodPlaybackSnapshot(
    val isPaused: Boolean,
    val currentSec: Int,
    val durationSec: Int,
) {
    val progressPercent: Int
        get() = if (durationSec > 0) ((currentSec * 100L) / durationSec).toInt().coerceIn(0, 100) else 0

    fun formattedTime(): String {
        val cur = formatSeconds(currentSec)
        return if (durationSec > 0) "$cur / ${formatSeconds(durationSec)}" else cur
    }

    private fun formatSeconds(sec: Int): String {
        val s = sec.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val r = s % 60
        return if (h > 0) {
            String.format(Locale.US, "%d:%02d:%02d", h, m, r)
        } else {
            String.format(Locale.US, "%02d:%02d", m, r)
        }
    }
}

/**
 * 專責管理八大隨選站點的 WebView 播放器：
 * - 支援 tw.dramaq.io / dramasq.net.tw / dramasq.io / gimytw.cc / aigm.tv / dramasq.com.tr / dramaq.xyz / chinaq.net
 * - 劇院全螢幕樣式隔離、同源 iframe 穿透自動起播（Aliplayer / DPlayer / ArtPlayer）
 * - MacCMS 系站點改以 Cookie 傳遞 sid 並去除 fragment 避免重整迴圈
 * - dramaq.xyz / dramasq.io 強制改用 Hls.js 並清除重複掛載的 video 節點，切源免重整網頁
 * - 內建起播監測、倍速控制、快進退與播放結束自動偵測
 */
class VodWebPlayerController(
    private val context: Context,
    private val webHost: FrameLayout,
    private val fullscreenHost: FrameLayout,
    private val onProgressChanged: (Int) -> Unit,
    private val onFullscreenChanged: (Boolean) -> Unit,
    private val onSourceStalled: (reason: String) -> Unit = {},
    private val onPlaybackStarted: () -> Unit = {},
    private val onPlaybackEnded: () -> Unit = {},
    private val onPlaybackProgress: (VodPlaybackSnapshot) -> Unit = {},
    private val onPlaybackResumed: (Int) -> Unit = {},
    private val onStreamSniffed: (VodExtractedStream) -> Unit = {},
) {
    companion object {
        private const val TAG = "AladdinVod"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private var currentSite: VodSite? = null
    private var originalPageUrl: String? = null
    @Volatile
    private var currentLoadedUrl: String? = null
    private var unwrappedIframeHost: String? = null
    private var isUnwrappedIframe: Boolean = false
    private var unwrapAttemptedForToken: Boolean = false
    private var unwrapFailedForSource: Boolean = false
    private var pendingDirectStreamUrl: String? = null
    private var pendingResumeSec: Int = 0
    @Volatile
    private var playbackToken: Int = 0
    @Volatile
    private var sniffedToken: Int = -1
    @Volatile
    var sniffingEnabled: Boolean = false
    private var hooksAppliedToken: Int = -1
    private var watchdogTicks: Int = 0
    private var endMonitorTicks: Int = 0
    private var pageFinished: Boolean = false
    private var pageFinishedAtMs: Long = 0L
    private var autoTapAttempts: Int = 0
    private var playbackConfirmed: Boolean = false
    private var endedNotified: Boolean = false
    private var watchdogRunnable: Runnable? = null
    private var endMonitorRunnable: Runnable? = null
    private var pendingTapRunnable: Runnable? = null

    private val blockedUnwrapKeywords = listOf(
        "doubleclick",
        "googlesyndication",
        "googleadservices",
        "popads",
        "exoclick",
        "adsterra",
        "histats",
        "disqus",
        "facebook.com",
        "twitter.com",
        "challenges.cloudflare.com",
        "recaptcha",
        "hcaptcha",
        "turnstile",
    )

    var theaterMode: Boolean = true
        private set

    var playbackRate: Float = 1.0f
        private set

    private val blockedAdHostKeywords = listOf(
        "tagivi.com",
        "createlouisville.org",
        "sy.tempts",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google",
        "popads.net",
        "popcash.net",
        "exoclick.com",
        "juicyads.com",
        "propellerads.com",
        "adsterra.com",
        "highperformanceformat.com",
        "profitabledisplaynetwork.com",
        "trafficjunky.net",
        "histats.com",
    )

    val isInCustomFullscreen: Boolean
        get() = customFullscreenView != null

    fun play(site: VodSite, source: VodPlaySource, resumePositionSec: Int = 0) {
        val web = ensureWebView()
        if (web == null) {
            onSourceStalled("系統 WebView 無法啟動，請確認已啟用 Android System WebView")
            return
        }
        exitCustomFullscreen()
        stopWatchdog()
        stopEndMonitor()
        cancelPendingTap()

        playbackToken++
        hooksAppliedToken = -1
        autoTapAttempts = 0
        pageFinishedAtMs = 0L
        playbackConfirmed = false
        endedNotified = false
        pendingResumeSec = resumePositionSec.coerceAtLeast(0)

        val isMacCmsCookieSite = site == VodSite.DRAMASQ_TR ||
            site == VodSite.DRAMASQ_NET ||
            site == VodSite.CHINAQ_NET

        val isDirectHlsSite = site == VodSite.DRAMAQ_XYZ || site == VodSite.DRAMASQ_IO

        val cleanLoadUrl = if (isMacCmsCookieSite) {
            source.playUrl.substringBefore('#')
        } else {
            source.playUrl
        }

        if (isDirectHlsSite &&
            currentSite == site &&
            currentLoadedUrl == cleanLoadUrl &&
            pageFinished &&
            source.directStreamUrl.isNotBlank()
        ) {
            pendingDirectStreamUrl = source.directStreamUrl
            switchDirectHlsStream(web, source.directStreamUrl)
            startWatchdog(playbackToken)
            return
        }

        currentSite = site
        originalPageUrl = cleanLoadUrl
        currentLoadedUrl = cleanLoadUrl
        unwrappedIframeHost = null
        isUnwrappedIframe = false
        unwrapAttemptedForToken = false
        unwrapFailedForSource = false
        pageFinished = false
        pendingDirectStreamUrl = source.directStreamUrl.takeIf { it.isNotBlank() }

        if (isMacCmsCookieSite) {
            val sid = source.cookieSid.ifBlank { "1" }
            runCatching {
                val cm = CookieManager.getInstance()
                cm.setCookie(site.baseUrl, "sid=$sid; path=/")
                cm.flush()
            }
        }

        Log.d(TAG, "play site=${site.id} label=${source.label} url=$cleanLoadUrl sid=${source.cookieSid}")
        web.stopLoading()
        web.loadUrl(cleanLoadUrl)
        startWatchdog(playbackToken)
    }

    fun reload() {
        val url = originalPageUrl ?: currentLoadedUrl ?: return
        val web = webView ?: return
        exitCustomFullscreen()
        stopWatchdog()
        stopEndMonitor()
        cancelPendingTap()
        playbackToken++
        hooksAppliedToken = -1
        currentLoadedUrl = url
        unwrappedIframeHost = null
        isUnwrappedIframe = false
        unwrapAttemptedForToken = false
        unwrapFailedForSource = false
        pageFinished = false
        pageFinishedAtMs = 0L
        autoTapAttempts = 0
        playbackConfirmed = false
        endedNotified = false
        web.loadUrl(url)
        startWatchdog(playbackToken)
    }

    fun setPlaybackRate(rate: Float) {
        playbackRate = rate.coerceIn(0.5f, 2.5f)
        applyPlaybackRateJs()
    }

    fun setWebViewFocusable(focusable: Boolean) {
        webHost.descendantFocusability = if (focusable) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
        webView?.isFocusable = focusable
        webView?.isFocusableInTouchMode = focusable
    }

    fun seekTo(
        targetSeconds: Int,
        skipNearEnd: Boolean = false,
        onSnapshot: ((VodPlaybackSnapshot) -> Unit)? = null,
    ) {
        val web = webView ?: return
        val safeSec = targetSeconds.coerceAtLeast(0)
        val skipGuard = if (skipNearEnd) "if (hasDur && $safeSec >= dur - 15) return '';" else ""
        val maxTailMargin = if (skipNearEnd) 5 else 2
        val script = """
            (() => {
                const findVideo = (doc) => {
                    if (!doc) return null;
                    const v = doc.querySelector('video');
                    if (v) return v;
                    for (const f of doc.querySelectorAll('iframe')) {
                        try {
                            const iv = findVideo(f.contentDocument);
                            if (iv) return iv;
                        } catch (e) {}
                    }
                    return null;
                };
                const v = findVideo(document);
                if (!v || !isFinite(v.currentTime)) return '';
                const hasDur = isFinite(v.duration) && v.duration > 0;
                const dur = hasDur ? v.duration : ($safeSec + 3600);
                $skipGuard
                const next = Math.max(0, Math.min(Math.max(0, dur - $maxTailMargin), $safeSec));
                v.currentTime = next;
                return JSON.stringify({
                    paused: !!v.paused,
                    cur: Math.floor(next),
                    dur: hasDur ? Math.floor(v.duration) : 0
                });
            })()
        """.trimIndent()
        web.evaluateJavascript(script) { raw ->
            parseSnapshot(raw)?.let { onSnapshot?.invoke(it) }
        }
    }

    fun queryPlaybackSnapshot(onSnapshot: (VodPlaybackSnapshot) -> Unit) {
        val web = webView ?: return
        val script = """
            (() => {
                const findVideo = (doc) => {
                    if (!doc) return null;
                    const v = doc.querySelector('video');
                    if (v) return v;
                    for (const f of doc.querySelectorAll('iframe')) {
                        try {
                            const iv = findVideo(f.contentDocument);
                            if (iv) return iv;
                        } catch (e) {}
                    }
                    return null;
                };
                const v = findVideo(document);
                if (!v || !isFinite(v.currentTime)) return '';
                const hasDur = isFinite(v.duration) && v.duration > 0;
                return JSON.stringify({
                    paused: !!v.paused,
                    cur: Math.floor(v.currentTime || 0),
                    dur: hasDur ? Math.floor(v.duration) : 0
                });
            })()
        """.trimIndent()
        runCatching {
            web.evaluateJavascript(script) { raw ->
                parseSnapshot(raw)?.let(onSnapshot)
            }
        }
    }

    fun seekBy(deltaSeconds: Int, onSnapshot: ((VodPlaybackSnapshot) -> Unit)? = null) {
        val web = webView ?: return
        val script = """
            (() => {
                const findVideo = (doc) => {
                    if (!doc) return null;
                    const v = doc.querySelector('video');
                    if (v) return v;
                    for (const f of doc.querySelectorAll('iframe')) {
                        try {
                            const iv = findVideo(f.contentDocument);
                            if (iv) return iv;
                        } catch (e) {}
                    }
                    return null;
                };
                const v = findVideo(document);
                if (!v || !isFinite(v.currentTime)) return '';
                const hasDur = isFinite(v.duration) && v.duration > 0;
                const dur = hasDur ? v.duration : (v.currentTime + 3600);
                const next = Math.max(0, Math.min(dur - 0.5, v.currentTime + ($deltaSeconds)));
                v.currentTime = next;
                return JSON.stringify({
                    paused: !!v.paused,
                    cur: Math.floor(next),
                    dur: hasDur ? Math.floor(v.duration) : 0
                });
            })()
        """.trimIndent()
        web.evaluateJavascript(script) { raw ->
            parseSnapshot(raw)?.let { onSnapshot?.invoke(it) }
        }
    }

    fun setTheaterMode(enabled: Boolean) {
        theaterMode = enabled
        val web = webView ?: return
        val site = currentSite ?: return
        if (enabled) {
            injectTheaterEnhancement(web, site)
        } else {
            if (isUnwrappedIframe) {
                rollbackFromUnwrappedIframe(web)
                return
            }
            web.evaluateJavascript(
                """
                (() => {
                    const st = document.getElementById('aladdin-theater-css');
                    if (st) st.remove();
                    if (window.__aladdinPopupObserver) {
                        try { window.__aladdinPopupObserver.disconnect(); } catch (e) {}
                        window.__aladdinPopupObserver = null;
                    }
                    document.querySelectorAll('[data-aladdin-hidden="1"]').forEach((el) => {
                        el.style.removeProperty('display');
                        el.style.removeProperty('pointer-events');
                        el.removeAttribute('data-aladdin-hidden');
                    });
                    document.documentElement.style.overflow = '';
                    if (document.body) document.body.style.overflow = '';
                })()
                """.trimIndent(),
                null,
            )
        }
    }

    fun togglePlayPause(
        onSnapshot: ((VodPlaybackSnapshot) -> Unit)? = null,
        onFallbackTapped: ((String) -> Unit)? = null,
    ) {
        val web = webView ?: return
        val token = playbackToken
        web.evaluateJavascript(
            """
            (() => {
                const findVideo = (doc) => {
                    if (!doc) return null;
                    const v = doc.querySelector('video');
                    if (v) return v;
                    const frames = doc.querySelectorAll('iframe');
                    for (const f of frames) {
                        try {
                            const iv = findVideo(f.contentDocument);
                            if (iv) return iv;
                        } catch (e) {}
                    }
                    return null;
                };
                const findPlayBtnCoords = (doc, offsetX, offsetY) => {
                    if (!doc) return null;
                    const ctrlSel = '.dplayer-play-icon, .art-control-playAndPause, .prism-play-btn, .vjs-play-control, button[data-plyr="play"], .xgplayer-play, .jw-icon-playback, button[aria-label*="Play" i]';
                    const bigSel = '.prism-big-play-btn, .dplayer-mobile-play, .art-state, .art-icon-state, .vjs-big-play-button, .plyr__control--overlaid, .xgplayer-start, .jw-display-icon-container';
                    const btn = doc.querySelector(ctrlSel) || doc.querySelector(bigSel);
                    if (btn && btn.offsetParent !== null) {
                        const r = btn.getBoundingClientRect();
                        if (r.width > 4 && r.height > 4 && window.innerWidth > 0 && window.innerHeight > 0) {
                            return {
                                tapX: (offsetX + r.left + r.width / 2) / window.innerWidth,
                                tapY: (offsetY + r.top + r.height / 2) / window.innerHeight
                            };
                        }
                    }
                    for (const f of doc.querySelectorAll('iframe')) {
                        try {
                            const fr = f.getBoundingClientRect();
                            const res = findPlayBtnCoords(f.contentDocument, offsetX + fr.left, offsetY + fr.top);
                            if (res) return res;
                        } catch (e) {}
                    }
                    return null;
                };
                const v = findVideo(document);
                if (!v) {
                    const pt = findPlayBtnCoords(document, 0, 0);
                    return pt ? JSON.stringify(pt) : '';
                }
                if (v.paused && v.readyState === 0 && (v.currentTime || 0) <= 0.05) {
                    try { v.play().catch(() => {}); } catch (e) {}
                    const pt = findPlayBtnCoords(document, 0, 0);
                    return pt ? JSON.stringify(pt) : '';
                }
                let nowPaused = false;
                if (v.paused) {
                    v.play().catch(() => {});
                    nowPaused = false;
                } else {
                    v.pause();
                    nowPaused = true;
                }
                const hasDur = isFinite(v.duration) && v.duration > 0;
                return JSON.stringify({
                    paused: nowPaused,
                    cur: Math.floor(v.currentTime || 0),
                    dur: hasDur ? Math.floor(v.duration) : 0
                });
            })()
            """.trimIndent(),
        ) { raw ->
            if (token != playbackToken) return@evaluateJavascript
            val snap = parseSnapshot(raw)
            if (snap != null) {
                onSnapshot?.invoke(snap)
                return@evaluateJavascript
            }
            val tapPt = parseTapPoint(raw)
            if (tapPt != null && dispatchTapAtNormalized(tapPt.first, tapPt.second)) {
                onFallbackTapped?.invoke("已點擊播放器播放鍵")
            } else if (dispatchBottomLeftTap()) {
                onFallbackTapped?.invoke("已點擊左下角播放鍵（播放／暫停）")
            }
        }
    }

    /**
     * 派發真實觸控點擊事件至播放器左下角控制列「>」安全區（避開常見置中廣告覆蓋層）：
     * - 多數 HTML5 播放器（DPlayer / ArtPlayer / Aliplayer / Video.js / 原生 controls）播放鈕位於距左 ~26dp、距底 ~24dp
     * - 可穿透跨域 iframe 並滿足瀏覽器 isTrusted 使用者手勢起播限制
     */
    fun dispatchBottomLeftTap(): Boolean {
        val web = webView ?: return false
        val w = web.width
        val h = web.height
        if (w <= 0 || h <= 0) return false
        val density = context.resources.displayMetrics.density
        val x = (26f * density).coerceIn(12f, (w - 12f).coerceAtLeast(12f))
        val y = (h - 24f * density).coerceIn(12f, (h - 12f).coerceAtLeast(12f))
        return dispatchTapAt(x, y)
    }

    fun dispatchTapAtNormalized(nx: Float, ny: Float): Boolean {
        val web = webView ?: return false
        val w = web.width
        val h = web.height
        if (w <= 0 || h <= 0) return false
        val x = (w * nx).coerceIn(8f, (w - 8f).coerceAtLeast(8f))
        val y = (h * ny).coerceIn(8f, (h - 8f).coerceAtLeast(8f))
        return dispatchTapAt(x, y)
    }

    private fun dispatchTapAt(x: Float, y: Float): Boolean {
        val web = webView ?: return false
        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(
            downTime,
            downTime,
            MotionEvent.ACTION_DOWN,
            x,
            y,
            0,
        ).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }
        web.dispatchTouchEvent(down)
        down.recycle()

        cancelPendingTap()
        val upRunnable = Runnable {
            pendingTapRunnable = null
            val target = webView ?: return@Runnable
            val upTime = SystemClock.uptimeMillis()
            val up = MotionEvent.obtain(
                downTime,
                upTime,
                MotionEvent.ACTION_UP,
                x,
                y,
                0,
            ).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            target.dispatchTouchEvent(up)
            up.recycle()
        }
        pendingTapRunnable = upRunnable
        mainHandler.postDelayed(upRunnable, 55L)
        Log.d(TAG, "dispatchTapAt (${x.toInt()}, ${y.toInt()})")
        return true
    }

    private fun parseTapPoint(raw: String?): Pair<Float, Float>? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "\"\"") return null
        return runCatching {
            val unwrapped = JSONObject("{\"v\":$raw}").getString("v")
            if (unwrapped.isBlank()) return null
            val obj = JSONObject(unwrapped)
            if (!obj.has("tapX") || !obj.has("tapY")) return null
            val tx = obj.optDouble("tapX", -1.0).toFloat()
            val ty = obj.optDouble("tapY", -1.0).toFloat()
            if (tx in 0.01f..0.99f && ty in 0.01f..0.99f) Pair(tx, ty) else null
        }.getOrNull()
    }

    private fun cancelPendingTap() {
        pendingTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTapRunnable = null
    }

    private fun parseSnapshot(raw: String?): VodPlaybackSnapshot? {
        if (raw.isNullOrBlank() || raw == "null" || raw == "\"\"") return null
        return runCatching {
            val unwrapped = JSONObject("{\"v\":$raw}").getString("v")
            if (unwrapped.isBlank()) return null
            val obj = JSONObject(unwrapped)
            if (!obj.has("paused")) return null
            VodPlaybackSnapshot(
                isPaused = obj.optBoolean("paused", false),
                currentSec = obj.optInt("cur", 0),
                durationSec = obj.optInt("dur", 0),
            )
        }.getOrNull()
    }

    fun onPause() {
        stopWatchdog()
        stopEndMonitor()
        webView?.let { web ->
            runCatching {
                web.evaluateJavascript(
                    """
                    (() => {
                        const pauseDoc = (doc) => {
                            if (!doc) return;
                            doc.querySelectorAll('video').forEach((v) => { try { v.pause(); } catch (e) {} });
                            for (const f of doc.querySelectorAll('iframe')) {
                                try { pauseDoc(f.contentDocument); } catch (e) {}
                            }
                        };
                        pauseDoc(document);
                    })()
                    """.trimIndent(),
                    null,
                )
            }
            web.onPause()
        }
    }

    fun onResume() {
        webView?.onResume()
        if (playbackConfirmed && !endedNotified) {
            startEndMonitor(playbackToken)
        }
    }

    fun exitCustomFullscreen() {
        val view = customFullscreenView ?: return
        fullscreenHost.removeView(view)
        fullscreenHost.visibility = View.GONE
        customFullscreenView = null
        val cb = customFullscreenCallback
        customFullscreenCallback = null
        cb?.onCustomViewHidden()
        onFullscreenChanged(false)
    }

    fun stopAndRelease() {
        stopWatchdog()
        stopEndMonitor()
        cancelPendingTap()
        playbackToken++
        exitCustomFullscreen()
        val web = webView ?: return
        webView = null
        currentSite = null
        originalPageUrl = null
        currentLoadedUrl = null
        unwrappedIframeHost = null
        isUnwrappedIframe = false
        unwrapAttemptedForToken = false
        unwrapFailedForSource = false
        pendingDirectStreamUrl = null
        webHost.removeView(web)
        web.stopLoading()
        web.loadUrl("about:blank")
        web.clearHistory()
        web.destroy()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun ensureWebView(): WebView? {
        webView?.let { return it }

        val web = try {
            WebView(context).apply {
                setBackgroundColor(Color.BLACK)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    databaseEnabled = true
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                    allowFileAccess = false
                    allowContentAccess = false
                    setSupportMultipleWindows(true)
                    javaScriptCanOpenWindowsAutomatically = false
                    userAgentString = VodHttpClient.USER_AGENT
                }
            }
        } catch (err: Throwable) {
            Log.e(TAG, "Failed to initialize WebView", err)
            return null
        }

        runCatching {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            cm.setAcceptThirdPartyCookies(web, true)
        }

        web.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
                pageFinished = false
                onProgressChanged(15)
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                pageFinished = true
                if (pageFinishedAtMs == 0L) pageFinishedAtMs = SystemClock.uptimeMillis()
                applyPageHooks(view)
            }

            override fun onPageFinished(view: WebView, url: String) {
                pageFinished = true
                if (pageFinishedAtMs == 0L) pageFinishedAtMs = SystemClock.uptimeMillis()
                onProgressChanged(100)
                applyPageHooks(view)
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                return shouldBlockMainNavigation(request.url.toString())
            }

            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override fun shouldOverrideUrlLoading(view: WebView, url: String): Boolean =
                shouldBlockMainNavigation(url)

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                val urlStr = request.url.toString()
                val host = request.url.host?.lowercase() ?: return null
                if (blockedAdHostKeywords.any { host.contains(it) }) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                val token = playbackToken
                if (sniffingEnabled &&
                    sniffedToken != token &&
                    VodStreamExtractor.isProbableMediaStreamUrl(urlStr)
                ) {
                    sniffedToken = token
                    val reqHeaders = request.requestHeaders
                    val referer = reqHeaders?.entries
                        ?.firstOrNull { it.key.equals("Referer", ignoreCase = true) }
                        ?.value
                        ?.takeIf { it.isNotBlank() }
                        ?: currentLoadedUrl.orEmpty()
                    val cookie = runCatching { CookieManager.getInstance().getCookie(urlStr).orEmpty() }.getOrDefault("")
                    val stream = VodExtractedStream(
                        streamUrl = urlStr,
                        referer = referer,
                        cookie = cookie,
                    )
                    mainHandler.post {
                        if (token == playbackToken && sniffingEnabled) {
                            onStreamSniffed(stream)
                        }
                    }
                }
                return null
            }

            override fun onReceivedHttpError(
                view: WebView,
                request: WebResourceRequest,
                errorResponse: WebResourceResponse,
            ) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M &&
                    request.isForMainFrame &&
                    isUnwrappedIframe &&
                    errorResponse.statusCode >= 400
                ) {
                    Log.w(TAG, "Unwrapped iframe HTTP ${errorResponse.statusCode}, rolling back")
                    rollbackFromUnwrappedIframe(view)
                }
            }

            override fun onRenderProcessGone(
                view: WebView,
                detail: RenderProcessGoneDetail,
            ): Boolean {
                val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) detail.didCrash() else true
                Log.w(TAG, "WebView render process gone (didCrash=$crashed), recovering")
                val site = currentSite
                val url = currentLoadedUrl
                stopAndRelease()
                if (site != null && !url.isNullOrBlank()) {
                    onSourceStalled("播放器記憶體回收，嘗試恢復")
                }
                return true
            }
        }

        web.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(view: WebView, newProgress: Int) {
                onProgressChanged(newProgress)
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?,
            ): Boolean = false

            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (customFullscreenView != null || webView !== web) {
                    callback.onCustomViewHidden()
                    return
                }
                customFullscreenView = view
                customFullscreenCallback = callback
                fullscreenHost.removeAllViews()
                fullscreenHost.addView(
                    view,
                    FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    ),
                )
                fullscreenHost.visibility = View.VISIBLE
                onFullscreenChanged(true)
            }

            override fun onHideCustomView() {
                exitCustomFullscreen()
            }
        }

        webHost.removeAllViews()
        webHost.addView(web)
        webView = web
        return web
    }

    private fun applyPageHooks(web: WebView) {
        val site = currentSite ?: return
        val firstRunForPage = hooksAppliedToken != playbackToken
        hooksAppliedToken = playbackToken

        if (theaterMode) {
            injectTheaterEnhancement(web, site)
        }
        val directStream = pendingDirectStreamUrl
        if (firstRunForPage && (site == VodSite.DRAMAQ_XYZ || site == VodSite.DRAMASQ_IO)) {
            if (!directStream.isNullOrBlank()) {
                switchDirectHlsStream(web, directStream)
            } else {
                upgradeEmbeddedVideoToHls(web)
            }
        }
        if (playbackRate != 1.0f) {
            applyPlaybackRateJs()
        }
    }

    private fun applyPlaybackRateJs() {
        val web = webView ?: return
        val rateStr = String.format(Locale.US, "%.2f", playbackRate)
        val script = """
            (() => {
                const applyRate = (doc) => {
                    if (!doc) return;
                    doc.querySelectorAll('video').forEach((v) => {
                        try { v.playbackRate = $rateStr; } catch (e) {}
                    });
                    for (const f of doc.querySelectorAll('iframe')) {
                        try { applyRate(f.contentDocument); } catch (e) {}
                    }
                };
                applyRate(document);
            })()
        """.trimIndent()
        web.evaluateJavascript(script, null)
    }

    private fun injectTheaterEnhancement(web: WebView, site: VodSite) {
        val unwrapped = isUnwrappedIframe
        val selector = if (unwrapped) {
            "#dplayer, .dplayer, .art-video-player, .prism-player, .video-js, .plyr, .xgplayer, .jwplayer, #player, #video-wrap, #myplayer"
        } else {
            when (site) {
                VodSite.TW_DRAMAQ -> "#player-box, .sys-player-box"
                VodSite.DRAMASQ_NET, VodSite.DRAMASQ_TR, VodSite.CHINAQ_NET -> ".playbox"
                VodSite.DRAMASQ_IO -> "#video-wrap, #myplayer"
                VodSite.GIMY_TV -> ".embed-responsive"
                VodSite.AIGM_TV -> "#player-frame, .player-frame"
                VodSite.DRAMAQ_XYZ -> "#video-wrap"
            }
        }

        val css = if (unwrapped) {
            """
            html, body {
                background: #000 !important;
                margin: 0 !important;
                padding: 0 !important;
                width: 100vw !important;
                height: 100vh !important;
                overflow: hidden !important;
            }
            $selector {
                position: fixed !important;
                inset: 0 !important;
                width: 100vw !important;
                height: 100vh !important;
                max-width: 100vw !important;
                max-height: 100vh !important;
                padding: 0 !important;
                margin: 0 !important;
                background: #000 !important;
            }
            video {
                width: 100% !important;
                height: 100% !important;
                max-width: 100vw !important;
                max-height: 100vh !important;
                object-fit: contain !important;
            }
            """.trimIndent()
        } else {
            """
            html, body {
                background: #000 !important;
                margin: 0 !important;
                padding: 0 !important;
                overflow: hidden !important;
            }
            $selector {
                position: fixed !important;
                inset: 0 !important;
                top: 0 !important;
                left: 0 !important;
                width: 100vw !important;
                height: 100vh !important;
                max-width: 100vw !important;
                max-height: 100vh !important;
                padding: 0 !important;
                margin: 0 !important;
                z-index: 2147483647 !important;
                background: #000 !important;
            }
            $selector iframe,
            $selector video,
            $selector .sys-player-mount,
            $selector .art-video-player,
            $selector .dplayer {
                width: 100% !important;
                height: 100% !important;
                max-width: 100% !important;
                max-height: 100% !important;
            }
            """.trimIndent()
        }

        val cssLiteral = JSONObject.quote(css)
        val selLiteral = JSONObject.quote(selector)
        val rateStr = String.format(Locale.US, "%.2f", playbackRate)
        val unwrappedFlag = if (unwrapped) "true" else "false"

        val script = """
            (() => {
                let st = document.getElementById('aladdin-theater-css');
                if (!st) {
                    st = document.createElement('style');
                    st.id = 'aladdin-theater-css';
                    (document.head || document.documentElement).appendChild(st);
                }
                st.textContent = $cssLiteral;

                const cleanAdOverlays = (doc) => {
                    if (!doc || !doc.body) return;
                    const v = doc.querySelector('video');
                    const playerRoot = doc.querySelector('#dplayer, .dplayer, .art-video-player, .prism-player, .video-js, .plyr, .xgplayer, .jwplayer') || (v ? v.parentElement : null);
                    const ctrlSel = '.dplayer-controller, .dplayer-bar-wrap, .art-bottom, .art-controls, .prism-controlbar, .vjs-control-bar, .plyr__controls, .xgplayer-controls, .jw-controls';
                    const adSel = 'a[target="_blank"], [id*="ad-" i], [id*="adv" i], [id*="gg_" i], [class*="adv" i], [class*="ad-box" i], [class*="ad_box" i], [class*="ad-wrap" i], [class*="banner" i], [class*="pause-ad" i], [class*="pause_ad" i], [class*="popup" i], [class*="float-ad" i]';
                    doc.querySelectorAll(adSel).forEach((el) => {
                        if (el === doc.body || el === doc.documentElement) return;
                        if (v && (el === v || el.contains(v))) return;
                        if (playerRoot && (el === playerRoot || el.contains(playerRoot))) return;
                        if (el.closest && el.closest(ctrlSel)) return;
                        el.setAttribute('data-aladdin-hidden', '1');
                        el.style.setProperty('display', 'none', 'important');
                        el.style.setProperty('pointer-events', 'none', 'important');
                    });
                };

                const hideForeignPopups = () => {
                    if (!document.getElementById('aladdin-theater-css')) return;
                    if ($unwrappedFlag) {
                        cleanAdOverlays(document);
                        return;
                    }
                    const playerEl = document.querySelector($selLiteral);
                    if (!playerEl || !document.body) return;
                    Array.from(document.body.children).forEach((child) => {
                        if (child === playerEl || child.contains(playerEl)) return;
                        if (child.tagName === 'SCRIPT' || child.tagName === 'STYLE' || child.tagName === 'LINK') return;
                        child.setAttribute('data-aladdin-hidden', '1');
                        child.style.setProperty('display', 'none', 'important');
                    });
                };
                hideForeignPopups();
                if (!window.__aladdinPopupObserver && document.body) {
                    window.__aladdinPopupObserver = new MutationObserver(() => hideForeignPopups());
                    window.__aladdinPopupObserver.observe(document.body, { childList: true, subtree: $unwrappedFlag });
                }

                const pokePlayback = () => {
                    let triggered = false;
                    const tryDoc = (doc, win) => {
                        if (!doc) return;
                        try {
                            if (win && win.player && typeof win.player.play === 'function') {
                                const st = typeof win.player.getStatus === 'function' ? win.player.getStatus() : '';
                                if (st !== 'playing') win.player.play();
                            }
                            if (win && win.dp2 && typeof win.dp2.play === 'function') {
                                win.dp2.play();
                            }
                            if (win && win.s_dp && typeof win.s_dp.play === 'function') {
                                win.s_dp.play();
                            }
                        } catch (e) {}

                        const v = doc.querySelector('video');
                        if (v) {
                            v.setAttribute('playsinline', 'true');
                            v.setAttribute('webkit-playsinline', 'true');
                            try { v.playbackRate = $rateStr; } catch (e) {}
                            if (v.paused) {
                                v.play().catch(() => {});
                            }
                            if (v.currentTime > 0 && !v.paused) triggered = true;
                        }

                        if (!v || v.paused) {
                            const ctrlBtn = doc.querySelector('.dplayer-play-icon, .art-control-playAndPause, .prism-play-btn, .vjs-play-control, button[data-plyr="play"], .xgplayer-play, .jw-icon-playback');
                            const bigBtn = doc.querySelector('.prism-big-play-btn, .dplayer-mobile-play, .art-state, .art-icon-state, .vjs-big-play-button, .plyr__control--overlaid, .xgplayer-start, .jw-display-icon-container');
                            const targetBtn = (ctrlBtn && ctrlBtn.offsetParent !== null) ? ctrlBtn : ((bigBtn && bigBtn.offsetParent !== null) ? bigBtn : null);
                            if (targetBtn) targetBtn.click();
                        }

                        if ($unwrappedFlag || doc !== document) {
                            cleanAdOverlays(doc);
                        }

                        if (doc !== document && doc.body) {
                            const innerPlayer = doc.querySelector('#dplayer, #liryCN, .prism-player, video');
                            if (innerPlayer) {
                                Array.from(doc.body.children).forEach((child) => {
                                    if (child === innerPlayer || child.contains(innerPlayer)) return;
                                    if (child.tagName === 'SCRIPT' || child.tagName === 'STYLE' || child.tagName === 'LINK') return;
                                    child.style.setProperty('display', 'none', 'important');
                                });
                            }
                        }

                        const frames = doc.querySelectorAll('iframe');
                        for (const f of frames) {
                            try {
                                if (f.contentDocument) tryDoc(f.contentDocument, f.contentWindow);
                            } catch (e) {}
                        }
                    };
                    tryDoc(document, window);
                    return triggered;
                };

                const loop = (attempts) => {
                    if (pokePlayback() || attempts <= 0) return;
                    setTimeout(() => loop(attempts - 1), 400);
                };
                loop(25);
            })()
        """.trimIndent()

        web.evaluateJavascript(script, null)
    }

    private fun switchDirectHlsStream(web: WebView, streamUrl: String) {
        val urlLiteral = JSONObject.quote(streamUrl)
        val rateStr = String.format(Locale.US, "%.2f", playbackRate)
        val script = """
            (() => {
                const targetUrl = $urlLiteral;
                window.__aladdinFatalErr = '';
                window.play_m3u8 = function () {};
                try {
                    if (window.s_dp && typeof window.s_dp.destroy === 'function') {
                        window.s_dp.destroy();
                        window.s_dp = null;
                    }
                } catch (e) {}
                const cleanupForeignVideos = (keep) => {
                    document.querySelectorAll('video').forEach((v) => {
                        if (v !== keep) {
                            try { v.pause(); v.removeAttribute('src'); v.remove(); } catch (e) {}
                        }
                    });
                };
                const applySwitch = (attempts) => {
                    const wrap = document.getElementById('video-wrap') || document.getElementById('myplayer');
                    if (!wrap) {
                        if (attempts > 0) setTimeout(() => applySwitch(attempts - 1), 200);
                        return;
                    }
                    if (!(window.Hls && window.Hls.isSupported())) {
                        if (attempts > 0) {
                            setTimeout(() => applySwitch(attempts - 1), 250);
                            return;
                        }
                    }
                    let vd = document.getElementById('aladdin-direct-video');
                    if (!vd) {
                        wrap.innerHTML = '';
                        vd = document.createElement('video');
                        vd.id = 'aladdin-direct-video';
                        vd.controls = true;
                        vd.autoplay = true;
                        vd.preload = 'auto';
                        vd.setAttribute('playsinline', 'true');
                        vd.style.cssText = 'position:fixed;inset:0;width:100vw;height:100vh;background:#000;z-index:2147483645;';
                        wrap.appendChild(vd);
                    }
                    try { vd.playbackRate = $rateStr; } catch (e) {}
                    cleanupForeignVideos(vd);
                    if (!window.__aladdinVideoObserver) {
                        window.__aladdinVideoObserver = new MutationObserver(() => {
                            const mine = document.getElementById('aladdin-direct-video');
                            if (mine) cleanupForeignVideos(mine);
                        });
                        window.__aladdinVideoObserver.observe(wrap, { childList: true, subtree: true });
                    }
                    if (window.Hls && window.Hls.isSupported()) {
                        try {
                            if (window.__aladdinHls) {
                                window.__aladdinHls.destroy();
                            }
                            vd.removeAttribute('src');
                            vd.load();
                            const hls = new window.Hls({ enableWorker: true });
                            window.__aladdinHls = hls;
                            hls.on(window.Hls.Events.ERROR, (evt, data) => {
                                if (data && data.fatal) {
                                    window.__aladdinFatalErr = data.details || data.type || 'HLS_FATAL';
                                }
                            });
                            hls.loadSource(targetUrl);
                            hls.attachMedia(vd);
                            hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
                                try { vd.playbackRate = $rateStr; } catch (e) {}
                                vd.play().catch(() => {});
                            });
                            return;
                        } catch (e) {}
                    }
                    vd.src = targetUrl;
                    vd.play().catch(() => {});
                };
                applySwitch(30);
            })()
        """.trimIndent()
        web.evaluateJavascript(script, null)
    }

    private fun upgradeEmbeddedVideoToHls(web: WebView) {
        val script = """
            (() => {
                const check = (attempts) => {
                    const vd = document.querySelector('#video-wrap video, #myplayer video');
                    if (vd && vd.src && /\.m3u8/i.test(vd.src) && window.Hls && window.Hls.isSupported() && !window.__aladdinHls) {
                        const url = vd.src;
                        vd.removeAttribute('src');
                        vd.load();
                        const hls = new window.Hls({ enableWorker: true });
                        window.__aladdinHls = hls;
                        hls.loadSource(url);
                        hls.attachMedia(vd);
                        hls.on(window.Hls.Events.MANIFEST_PARSED, () => {
                            vd.play().catch(() => {});
                        });
                        return;
                    }
                    if (attempts > 0) setTimeout(() => check(attempts - 1), 350);
                };
                check(20);
            })()
        """.trimIndent()
        web.evaluateJavascript(script, null)
    }

    private fun startWatchdog(token: Int) {
        stopWatchdog()
        watchdogTicks = 0
        val runnable = object : Runnable {
            override fun run() {
                if (token != playbackToken || webView == null || playbackConfirmed) return
                if (pageFinished) {
                    watchdogTicks++
                    probePlaybackHealth(token, watchdogTicks)
                }
                if (watchdogTicks < 8) {
                    mainHandler.postDelayed(this, 2000L)
                }
            }
        }
        watchdogRunnable = runnable
        mainHandler.postDelayed(runnable, 2500L)
    }

    private fun stopWatchdog() {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        watchdogRunnable = null
    }

    private fun startEndMonitor(token: Int) {
        stopEndMonitor()
        endMonitorTicks = 0
        val runnable = object : Runnable {
            override fun run() {
                if (token != playbackToken || webView == null || endedNotified) return
                endMonitorTicks++
                probePlaybackEnd(token, reportProgress = (endMonitorTicks % 3 == 0))
                mainHandler.postDelayed(this, 4000L)
            }
        }
        endMonitorRunnable = runnable
        mainHandler.postDelayed(runnable, 5000L)
    }

    private fun stopEndMonitor() {
        endMonitorRunnable?.let { mainHandler.removeCallbacks(it) }
        endMonitorRunnable = null
    }

    private fun probePlaybackEnd(token: Int, reportProgress: Boolean) {
        val web = webView ?: return
        val rateStr = String.format(Locale.US, "%.2f", playbackRate)
        val js = """
            (() => {
                const inspect = (doc) => {
                    if (!doc) return null;
                    const v = doc.querySelector('video');
                    if (v) {
                        if (Math.abs((v.playbackRate || 1) - $rateStr) > 0.05) {
                            try { v.playbackRate = $rateStr; } catch (e) {}
                        }
                        const hasDur = isFinite(v.duration) && v.duration > 0;
                        return {
                            ended: !!(v.ended && hasDur && v.duration > 30),
                            paused: !!v.paused,
                            cur: isFinite(v.currentTime) ? Math.floor(v.currentTime) : 0,
                            dur: hasDur ? Math.floor(v.duration) : 0
                        };
                    }
                    for (const f of doc.querySelectorAll('iframe')) {
                        try {
                            const r = inspect(f.contentDocument);
                            if (r) return r;
                        } catch (e) {}
                    }
                    return null;
                };
                const res = inspect(document);
                return res ? JSON.stringify(res) : '';
            })()
        """.trimIndent()
        web.evaluateJavascript(js) { raw ->
            if (token != playbackToken || endedNotified) return@evaluateJavascript
            if (raw.isNullOrBlank() || raw == "null" || raw == "\"\"") return@evaluateJavascript
            val obj = runCatching {
                val unwrapped = JSONObject("{\"v\":$raw}").getString("v")
                if (unwrapped.isBlank()) null else JSONObject(unwrapped)
            }.getOrNull() ?: return@evaluateJavascript

            val ended = obj.optBoolean("ended", false)
            val cur = obj.optInt("cur", 0)
            val dur = obj.optInt("dur", 0)
            val paused = obj.optBoolean("paused", false)

            if (ended) {
                endedNotified = true
                stopEndMonitor()
                onPlaybackProgress(VodPlaybackSnapshot(isPaused = true, currentSec = dur, durationSec = dur))
                onPlaybackEnded()
            } else if (reportProgress && cur >= 5) {
                onPlaybackProgress(VodPlaybackSnapshot(isPaused = paused, currentSec = cur, durationSec = dur))
            }
        }
    }

    private fun probePlaybackHealth(token: Int, tick: Int) {
        val web = webView ?: return
        val rateStr = String.format(Locale.US, "%.2f", playbackRate)
        val probeJs = """
            (() => {
                if (window.__aladdinFatalErr) {
                    return JSON.stringify({ found: true, playing: false, ready: 0, time: 0, err: String(window.__aladdinFatalErr), crossOrigin: false, crossOriginSrc: '', playBtnX: -1, playBtnY: -1 });
                }
                const findPlayBtn = (doc, ox, oy) => {
                    const ctrlSel = '.dplayer-play-icon, .art-control-playAndPause, .prism-play-btn, .vjs-play-control, button[data-plyr="play"], .xgplayer-play, .jw-icon-playback, button[aria-label*="Play" i]';
                    const bigSel = '.prism-big-play-btn, .dplayer-mobile-play, .art-state, .art-icon-state, .vjs-big-play-button, .plyr__control--overlaid, .xgplayer-start, .jw-display-icon-container';
                    const btn = doc.querySelector(ctrlSel) || doc.querySelector(bigSel);
                    if (btn && btn.offsetParent !== null && window.innerWidth > 0 && window.innerHeight > 0) {
                        const r = btn.getBoundingClientRect();
                        if (r.width > 4 && r.height > 4) {
                            return {
                                x: (ox + r.left + r.width / 2) / window.innerWidth,
                                y: (oy + r.top + r.height / 2) / window.innerHeight
                            };
                        }
                    }
                    return null;
                };
                const inspect = (doc, ox, oy) => {
                    if (!doc) return { found: false, playing: false, ready: 0, time: 0, err: '', crossOrigin: false, crossOriginSrc: '', playBtnX: -1, playBtnY: -1 };
                    const tip = doc.querySelector('.sys-player-tip.is-error');
                    if (tip && !tip.hidden) {
                        return { found: true, playing: false, ready: 0, time: 0, err: tip.textContent.trim(), crossOrigin: false, crossOriginSrc: '', playBtnX: -1, playBtnY: -1 };
                    }
                    const v = doc.querySelector('video');
                    if (v) {
                        try { v.playbackRate = $rateStr; } catch (e) {}
                        if (v.paused && v.readyState >= 1) {
                            v.play().catch(() => {});
                        }
                        const ok = v.currentTime > 0.25 || (!v.paused && v.readyState >= 3);
                        const errCode = v.error ? ('VIDEO_ERR_' + v.error.code) : '';
                        const pt = ok ? null : findPlayBtn(doc, ox, oy);
                        return { found: true, playing: ok, ready: v.readyState, time: v.currentTime || 0, err: errCode, crossOrigin: false, crossOriginSrc: '', playBtnX: pt ? pt.x : -1, playBtnY: pt ? pt.y : -1 };
                    }
                    let hasCrossOrigin = false;
                    let bestSrc = '';
                    let bestArea = 0;
                    const frames = doc.querySelectorAll('iframe');
                    for (const f of frames) {
                        const rawSrc = (f.getAttribute('src') || f.src || '').trim();
                        const fr = f.getBoundingClientRect();
                        try {
                            const cdoc = f.contentDocument;
                            if (!cdoc) {
                                hasCrossOrigin = true;
                                if (/^https?:\/\//i.test(rawSrc) && fr.width >= 200 && fr.height >= 120) {
                                    const area = fr.width * fr.height;
                                    if (area > bestArea) {
                                        bestArea = area;
                                        bestSrc = rawSrc;
                                    }
                                }
                                continue;
                            }
                            const r = inspect(cdoc, ox + fr.left, oy + fr.top);
                            if (r.found) return r;
                            if (r.crossOrigin) {
                                hasCrossOrigin = true;
                                if (r.crossOriginSrc && !bestSrc) bestSrc = r.crossOriginSrc;
                            }
                        } catch (e) {
                            hasCrossOrigin = true;
                            if (/^https?:\/\//i.test(rawSrc) && fr.width >= 200 && fr.height >= 120) {
                                const area = fr.width * fr.height;
                                if (area > bestArea) {
                                    bestArea = area;
                                    bestSrc = rawSrc;
                                }
                            }
                        }
                    }
                    return { found: false, playing: false, ready: 0, time: 0, err: '', crossOrigin: hasCrossOrigin, crossOriginSrc: bestSrc, playBtnX: -1, playBtnY: -1 };
                };
                return JSON.stringify(inspect(document, 0, 0));
            })()
        """.trimIndent()

        web.evaluateJavascript(probeJs) { raw ->
            if (token != playbackToken || playbackConfirmed) return@evaluateJavascript
            val state = parseProbeResult(raw) ?: return@evaluateJavascript
            if (state.playing) {
                playbackConfirmed = true
                stopWatchdog()
                val resumeSec = pendingResumeSec
                pendingResumeSec = 0
                if (resumeSec >= 15) {
                    seekTo(resumeSec, skipNearEnd = true) { snap ->
                        if (snap.currentSec >= 10) {
                            onPlaybackResumed(snap.currentSec)
                        }
                    }
                }
                onPlaybackStarted()
                startEndMonitor(token)
                return@evaluateJavascript
            }
            if (state.err.isNotBlank()) {
                if (isUnwrappedIframe) {
                    rollbackFromUnwrappedIframe(web)
                    return@evaluateJavascript
                }
                stopWatchdog()
                onSourceStalled(state.err)
                return@evaluateJavascript
            }
            if (isUnwrappedIframe && tick >= 3 && !state.found && !state.crossOrigin) {
                rollbackFromUnwrappedIframe(web)
                return@evaluateJavascript
            }
            if (!state.found &&
                state.crossOrigin &&
                theaterMode &&
                !isUnwrappedIframe &&
                !unwrapAttemptedForToken &&
                !unwrapFailedForSource &&
                state.crossOriginSrc.isNotBlank() &&
                tryUnwrapCrossOriginIframe(web, state.crossOriginSrc)
            ) {
                return@evaluateJavascript
            }
            val sincePageFinished = if (pageFinishedAtMs > 0L) {
                SystemClock.uptimeMillis() - pageFinishedAtMs
            } else {
                0L
            }
            if (theaterMode && sincePageFinished >= 1200L) {
                if (state.found && autoTapAttempts < 2 && (tick == 1 || tick == 2)) {
                    autoTapAttempts++
                    if (state.playBtnX in 0.01f..0.99f && state.playBtnY in 0.01f..0.99f) {
                        dispatchTapAtNormalized(state.playBtnX, state.playBtnY)
                    } else {
                        dispatchBottomLeftTap()
                    }
                } else if (!state.found && state.crossOrigin && autoTapAttempts == 0) {
                    // 跨域 iframe 無法以 JS 檢查起播狀態，僅自動點擊左下角控制列「>」一次避免點到中間廣告或誤暫停
                    autoTapAttempts++
                    dispatchBottomLeftTap()
                }
            }
            if (!state.found && state.crossOrigin) {
                if (autoTapAttempts > 0 && tick >= 3) {
                    // 已對跨域播放器派發左下角起播點擊，結束看門狗並隱藏載入提示，避免誤判逾時切源
                    stopWatchdog()
                    onPlaybackStarted()
                }
                return@evaluateJavascript
            }
            if (tick >= 6 && state.time <= 0.05 && state.ready < 2) {
                if (isUnwrappedIframe) {
                    rollbackFromUnwrappedIframe(web)
                    return@evaluateJavascript
                }
                stopWatchdog()
                onSourceStalled("連線逾時無法起播")
            }
        }
    }

    /**
     * 方案 C 拆框同源化：偵測到跨域播放器 iframe 時，攜帶原頁面 Referer 直接以主頁載入，
     * 使原本跨域 iframe 轉為同源，即可去廣告浮層、精準點擊「>」並支援進度條／倍速／快進退控制。
     */
    private fun tryUnwrapCrossOriginIframe(web: WebView, iframeUrl: String): Boolean {
        val parsed = runCatching { iframeUrl.toHttpUrl() }.getOrNull() ?: return false
        if (!parsed.isHttps && parsed.scheme != "http") return false
        val lowerUrl = iframeUrl.lowercase()
        val host = parsed.host.removePrefix("www.").lowercase()
        if (blockedAdHostKeywords.any { host.contains(it) }) return false
        if (blockedUnwrapKeywords.any { lowerUrl.contains(it) }) return false
        val currentHost = currentLoadedUrl?.let { runCatching { it.toHttpUrl().host.removePrefix("www.").lowercase() }.getOrNull() }
        if (host == currentHost) return false

        unwrapAttemptedForToken = true
        isUnwrappedIframe = true
        unwrappedIframeHost = host

        stopWatchdog()
        stopEndMonitor()
        cancelPendingTap()
        playbackToken++
        hooksAppliedToken = -1
        currentLoadedUrl = iframeUrl
        pageFinished = false
        pageFinishedAtMs = 0L
        autoTapAttempts = 0
        playbackConfirmed = false
        endedNotified = false

        val headers = originalPageUrl?.takeIf { it.isNotBlank() }?.let { mapOf("Referer" to it) } ?: emptyMap()
        Log.d(TAG, "Unwrapping cross-origin player iframe host=$host url=$iframeUrl")
        web.stopLoading()
        web.loadUrl(iframeUrl, headers)
        startWatchdog(playbackToken)
        return true
    }

    private fun rollbackFromUnwrappedIframe(web: WebView) {
        val origUrl = originalPageUrl ?: return
        Log.w(TAG, "Rolling back from unwrapped iframe to original page: $origUrl")
        isUnwrappedIframe = false
        unwrappedIframeHost = null
        unwrapFailedForSource = true
        unwrapAttemptedForToken = true

        stopWatchdog()
        stopEndMonitor()
        cancelPendingTap()
        playbackToken++
        hooksAppliedToken = -1
        currentLoadedUrl = origUrl
        pageFinished = false
        pageFinishedAtMs = 0L
        autoTapAttempts = 0
        playbackConfirmed = false
        endedNotified = false

        web.stopLoading()
        web.loadUrl(origUrl)
        startWatchdog(playbackToken)
    }

    private data class ProbeState(
        val found: Boolean,
        val playing: Boolean,
        val ready: Int,
        val time: Double,
        val err: String,
        val crossOrigin: Boolean,
        val crossOriginSrc: String,
        val playBtnX: Float,
        val playBtnY: Float,
    )

    private fun parseProbeResult(raw: String?): ProbeState? {
        if (raw.isNullOrBlank() || raw == "null") return null
        return runCatching {
            val unwrapped = JSONObject("{\"v\":$raw}").getString("v")
            val obj = JSONObject(unwrapped)
            ProbeState(
                found = obj.optBoolean("found", false),
                playing = obj.optBoolean("playing", false),
                ready = obj.optInt("ready", 0),
                time = obj.optDouble("time", 0.0),
                err = obj.optString("err", ""),
                crossOrigin = obj.optBoolean("crossOrigin", false),
                crossOriginSrc = obj.optString("crossOriginSrc", ""),
                playBtnX = obj.optDouble("playBtnX", -1.0).toFloat(),
                playBtnY = obj.optDouble("playBtnY", -1.0).toFloat(),
            )
        }.getOrNull()
    }

    private fun shouldBlockMainNavigation(url: String): Boolean {
        val site = currentSite ?: return true
        val parsed = runCatching { url.toHttpUrl() }.getOrNull() ?: return true
        if (!parsed.isHttps && parsed.scheme != "http") return true
        val host = parsed.host.removePrefix("www.").lowercase()
        val allowedUnwrap = unwrappedIframeHost
        if (isUnwrappedIframe && !allowedUnwrap.isNullOrBlank() && host == allowedUnwrap) {
            return false
        }
        return when (site) {
            VodSite.TW_DRAMAQ -> host != "tw.dramaq.io" && host != "tw.kantv.app"
            VodSite.DRAMASQ_NET -> host != "dramasq.net.tw"
            VodSite.DRAMASQ_IO -> host != "dramasq.io"
            VodSite.GIMY_TV -> host != "gimytw.cc" && host != "gimytv.io"
            VodSite.AIGM_TV -> host != "aigm.tv"
            VodSite.DRAMASQ_TR -> host != "dramasq.com.tr"
            VodSite.DRAMAQ_XYZ -> host != "dramaq.xyz"
            VodSite.CHINAQ_NET -> host != "chinaq.net" && host != "chinaq.fun"
        }
    }
}
