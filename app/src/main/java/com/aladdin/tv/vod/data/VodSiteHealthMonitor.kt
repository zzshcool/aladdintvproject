package com.aladdin.tv.vod.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import com.aladdin.tv.vod.model.VodSite
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong

enum class VodSiteHealthStatus(val id: String) {
    UNKNOWN("unknown"),
    HEALTHY("healthy"),
    HTML_CHANGED("html_changed"),
    CLOUDFLARE_BLOCKED("cloudflare"),
    HTTP_ERROR("http_error"),
    NETWORK_ERROR("network_error");

    companion object {
        fun fromId(id: String?): VodSiteHealthStatus =
            entries.firstOrNull { it.id == id } ?: UNKNOWN
    }
}

data class VodSiteHealthRecord(
    val site: VodSite,
    val status: VodSiteHealthStatus = VodSiteHealthStatus.UNKNOWN,
    val lastCheckedAt: Long = 0L,
    val lastSuccessAt: Long = 0L,
    val latencyMs: Long = 0L,
    val itemCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val cooldownUntilMs: Long = 0L,
    val detailMessage: String = "",
    val sampleUrl: String = "",
) {
    fun isInCooldown(nowMs: Long = System.currentTimeMillis()): Boolean =
        cooldownUntilMs > nowMs
}

data class VodLineHealthRecord(
    val siteId: String,
    val lineKey: String,
    val successCount: Int = 0,
    val failureCount: Int = 0,
    val consecutiveFailures: Int = 0,
    val avgLatencyMs: Long = 0L,
    val lastSuccessAt: Long = 0L,
    val lastFailedAt: Long = 0L,
)

/**
 * 追蹤各片源站點與個別播放線路的即時可用性、起播延遲、HTTP 失效與 HTML 改版狀態，
 * 並提供自動熔斷冷卻與線路動態排序依據。
 */
class VodSiteHealthMonitor(context: Context) {

    companion object {
        private const val PREFS_NAME = "aladdin_vod_prefs"
        private const val HEALTH_KEY = "site_health_v1"
        private const val LINE_HEALTH_KEY = "line_health_v1"
        private const val MAX_LINE_RECORDS = 200
        private const val LINE_FAILURE_DECAY_MS = 6L * 60L * 60L * 1000L
        private const val CIRCUIT_BREAKER_THRESHOLD = 3
        private const val CIRCUIT_BREAKER_COOLDOWN_MS = 10L * 60L * 1000L
        private const val MIN_HTML_BYTES_FOR_DRIFT = 1500
        private const val PERSIST_THROTTLE_MS = 3000L
        private val LINE_KEY_NOISE = Regex("""[\s()\[\]【】]+""")
    }

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val records = ConcurrentHashMap<VodSite, VodSiteHealthRecord>()
    private val lineRecords = HashMap<String, VodLineHealthRecord>()
    private val lineLock = Any()
    private val lastPersistAtMs = AtomicLong(0L)
    private val lastLinePersistAtMs = AtomicLong(0L)
    private val persistExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "vod-health-persist").apply { isDaemon = true }
    }

    init {
        loadFromPrefs()
        loadLineHealthFromPrefs()
    }

    @Suppress("DEPRECATION")
    fun isDeviceOnline(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return true
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val net = cm.activeNetwork ?: return@runCatching false
                val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } else {
                cm.activeNetworkInfo?.isConnected == true
            }
        }.getOrDefault(true)
    }

    fun getRecord(site: VodSite): VodSiteHealthRecord =
        records[site] ?: VodSiteHealthRecord(site = site)

    fun getAllRecords(): List<VodSiteHealthRecord> =
        VodSite.entries.map { getRecord(it) }

    fun isInCooldown(site: VodSite, nowMs: Long = System.currentTimeMillis()): Boolean =
        records[site]?.isInCooldown(nowMs) == true

    fun clearCooldowns() {
        val now = System.currentTimeMillis()
        for (site in VodSite.entries) {
            val cur = records[site] ?: continue
            if (cur.cooldownUntilMs > now || cur.consecutiveFailures > 0) {
                records[site] = cur.copy(cooldownUntilMs = 0L, consecutiveFailures = 0)
            }
        }
        persistToPrefs(force = true)
    }

    fun recordCatalogResult(
        site: VodSite,
        url: String,
        html: String,
        parsedItemCount: Int,
        latencyMs: Long,
        strictEmptyCheck: Boolean,
    ) {
        val now = System.currentTimeMillis()
        val prev = getRecord(site)

        val updated = if (parsedItemCount > 0) {
            VodSiteHealthRecord(
                site = site,
                status = VodSiteHealthStatus.HEALTHY,
                lastCheckedAt = now,
                lastSuccessAt = now,
                latencyMs = latencyMs,
                itemCount = parsedItemCount,
                consecutiveFailures = 0,
                cooldownUntilMs = 0L,
                detailMessage = "${latencyMs}ms · ${parsedItemCount} 部",
                sampleUrl = url,
            )
        } else if (!strictEmptyCheck) {
            // 年份過濾或關鍵字搜尋為 0 筆屬正常情況，只要不是驗證牆就不判定為改版故障
            if (isCloudflareChallenge(html)) {
                buildFailureRecord(
                    prev = prev,
                    status = VodSiteHealthStatus.CLOUDFLARE_BLOCKED,
                    now = now,
                    latencyMs = latencyMs,
                    detail = "觸發 Cloudflare 驗證牆",
                    url = url,
                )
            } else {
                prev.copy(
                    lastCheckedAt = now,
                    latencyMs = latencyMs,
                    sampleUrl = url,
                )
            }
        } else if (isCloudflareChallenge(html)) {
            buildFailureRecord(
                prev = prev,
                status = VodSiteHealthStatus.CLOUDFLARE_BLOCKED,
                now = now,
                latencyMs = latencyMs,
                detail = "觸發 Cloudflare 驗證牆",
                url = url,
            )
        } else if (site.isMacCmsApi) {
            buildFailureRecord(
                prev = prev,
                status = VodSiteHealthStatus.HTTP_ERROR,
                now = now,
                latencyMs = latencyMs,
                detail = "API 回傳 200 但無有效影片資料",
                url = url,
            )
        } else if (html.length >= MIN_HTML_BYTES_FOR_DRIFT) {
            val kb = (html.length / 1024).coerceAtLeast(1)
            buildFailureRecord(
                prev = prev,
                status = VodSiteHealthStatus.HTML_CHANGED,
                now = now,
                latencyMs = latencyMs,
                detail = "HTTP 200 但解析 0 筆（HTML ${kb}KB，疑似網頁改版）",
                url = url,
            )
        } else {
            buildFailureRecord(
                prev = prev,
                status = VodSiteHealthStatus.HTTP_ERROR,
                now = now,
                latencyMs = latencyMs,
                detail = "回應內容空白或過短（${html.length} bytes）",
                url = url,
            )
        }

        records[site] = updated
        persistToPrefs(force = prev.status != updated.status)
    }

    fun recordFetchFailure(
        site: VodSite,
        url: String,
        error: IOException,
        latencyMs: Long,
    ) {
        // 裝置本身斷網時不累計單站故障次數，避免連回網路後誤觸發 10 分鐘熔斷
        if (!isDeviceOnline()) return

        val now = System.currentTimeMillis()
        val prev = getRecord(site)
        val rawMsg = error.message.orEmpty().trim()
        val isHttp = rawMsg.startsWith("HTTP ", ignoreCase = true) ||
            rawMsg.contains("redirect", ignoreCase = true)
        val status = if (isHttp) VodSiteHealthStatus.HTTP_ERROR else VodSiteHealthStatus.NETWORK_ERROR
        val detail = when {
            rawMsg.startsWith("HTTP 403", ignoreCase = true) -> "HTTP 403（拒絕存取或防爬擋下）"
            rawMsg.startsWith("HTTP 404", ignoreCase = true) -> "HTTP 404（網址路徑已變更或失效）"
            rawMsg.startsWith("HTTP 5", ignoreCase = true) -> "$rawMsg（來源站點伺服器錯誤）"
            rawMsg.contains("cross-site redirect", ignoreCase = true) -> "網域異常跳轉（可能已換網域）"
            rawMsg.contains("timeout", ignoreCase = true) || rawMsg.contains("timed out", ignoreCase = true) ->
                "連線逾時（${latencyMs}ms）"
            rawMsg.isNotBlank() -> rawMsg.take(60)
            else -> error.javaClass.simpleName
        }
        val updated = buildFailureRecord(
            prev = prev,
            status = status,
            now = now,
            latencyMs = latencyMs,
            detail = detail,
            url = url,
        )
        records[site] = updated
        persistToPrefs(force = prev.status != updated.status || updated.isInCooldown(now))
    }

    fun flushToDisk() {
        persistToPrefs(force = true)
    }

    fun countSummary(): Triple<Int, Int, Int> {
        var healthy = 0
        var abnormal = 0
        var unknown = 0
        for (site in VodSite.entries) {
            when (getRecord(site).status) {
                VodSiteHealthStatus.HEALTHY -> healthy++
                VodSiteHealthStatus.UNKNOWN -> unknown++
                else -> abnormal++
            }
        }
        return Triple(healthy, abnormal, unknown)
    }

    private fun buildFailureRecord(
        prev: VodSiteHealthRecord,
        status: VodSiteHealthStatus,
        now: Long,
        latencyMs: Long,
        detail: String,
        url: String,
    ): VodSiteHealthRecord {
        val fails = prev.consecutiveFailures + 1
        val cooldown = if (fails >= CIRCUIT_BREAKER_THRESHOLD) {
            now + CIRCUIT_BREAKER_COOLDOWN_MS
        } else {
            prev.cooldownUntilMs
        }
        return prev.copy(
            status = status,
            lastCheckedAt = now,
            latencyMs = latencyMs,
            itemCount = 0,
            consecutiveFailures = fails,
            cooldownUntilMs = cooldown,
            detailMessage = detail,
            sampleUrl = url,
        )
    }

    internal fun isCloudflareChallenge(html: String): Boolean {
        val lower = html.take(6000).lowercase()
        return lower.contains("just a moment...") ||
            lower.contains("cf-browser-verification") ||
            lower.contains("attention required! | cloudflare") ||
            lower.contains("/cdn-cgi/challenge-platform") ||
            lower.contains("verify you are human") ||
            lower.contains("checking your browser before accessing")
    }

    private fun loadFromPrefs() {
        val raw = prefs.getString(HEALTH_KEY, null) ?: return
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val site = VodSite.fromId(obj.optString("siteId", "")) ?: continue
            records[site] = VodSiteHealthRecord(
                site = site,
                status = VodSiteHealthStatus.fromId(obj.optString("status", "")),
                lastCheckedAt = obj.optLong("lastCheckedAt", 0L),
                lastSuccessAt = obj.optLong("lastSuccessAt", 0L),
                latencyMs = obj.optLong("latencyMs", 0L),
                itemCount = obj.optInt("itemCount", 0),
                consecutiveFailures = obj.optInt("consecutiveFailures", 0),
                cooldownUntilMs = obj.optLong("cooldownUntilMs", 0L),
                detailMessage = obj.optString("detailMessage", ""),
                sampleUrl = obj.optString("sampleUrl", ""),
            )
        }
    }

    private fun persistToPrefs(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastPersistAtMs.get() < PERSIST_THROTTLE_MS) {
            return
        }
        lastPersistAtMs.set(now)
        val snapshot = VodSite.entries.mapNotNull { records[it] }
        persistExecutor.execute {
            val array = JSONArray()
            for (r in snapshot) {
                array.put(
                    JSONObject().apply {
                        put("siteId", r.site.id)
                        put("status", r.status.id)
                        put("lastCheckedAt", r.lastCheckedAt)
                        put("lastSuccessAt", r.lastSuccessAt)
                        put("latencyMs", r.latencyMs)
                        put("itemCount", r.itemCount)
                        put("consecutiveFailures", r.consecutiveFailures)
                        put("cooldownUntilMs", r.cooldownUntilMs)
                        put("detailMessage", r.detailMessage)
                        put("sampleUrl", r.sampleUrl)
                    }
                )
            }
            prefs.edit().putString(HEALTH_KEY, array.toString()).apply()
        }
    }

    private fun normalizeLineKey(lineName: String): String {
        val cleaned = lineName.substringAfter("·", lineName)
            .lowercase()
            .replace(LINE_KEY_NOISE, "")
            .trim()
        return cleaned.ifEmpty { "default" }
    }

    fun recordLineSuccess(site: VodSite, lineName: String, startupLatencyMs: Long) {
        val key = normalizeLineKey(lineName)
        val mapKey = "${site.id}|$key"
        val now = System.currentTimeMillis()
        val clampedLatency = startupLatencyMs.coerceIn(1L, 30_000L)
        synchronized(lineLock) {
            val prev = lineRecords[mapKey]
            val newAvg = if (prev == null || prev.avgLatencyMs <= 0L) {
                clampedLatency
            } else {
                ((prev.avgLatencyMs * 3L) + clampedLatency) / 4L
            }
            lineRecords[mapKey] = VodLineHealthRecord(
                siteId = site.id,
                lineKey = key,
                successCount = (prev?.successCount ?: 0) + 1,
                failureCount = prev?.failureCount ?: 0,
                consecutiveFailures = 0,
                avgLatencyMs = newAvg,
                lastSuccessAt = now,
                lastFailedAt = prev?.lastFailedAt ?: 0L,
            )
        }
        persistLineHealthToPrefs()
    }

    fun recordLineFailure(site: VodSite, lineName: String) {
        val key = normalizeLineKey(lineName)
        val mapKey = "${site.id}|$key"
        val now = System.currentTimeMillis()
        synchronized(lineLock) {
            val prev = lineRecords[mapKey]
            lineRecords[mapKey] = VodLineHealthRecord(
                siteId = site.id,
                lineKey = key,
                successCount = prev?.successCount ?: 0,
                failureCount = (prev?.failureCount ?: 0) + 1,
                consecutiveFailures = (prev?.consecutiveFailures ?: 0) + 1,
                avgLatencyMs = prev?.avgLatencyMs ?: 0L,
                lastSuccessAt = prev?.lastSuccessAt ?: 0L,
                lastFailedAt = now,
            )
        }
        persistLineHealthToPrefs()
    }

    /** 回傳線路實測穩定度調整分數（正值較穩優先，負值較不穩往後排）。 */
    fun lineScoreAdjustment(site: VodSite, lineName: String, nowMs: Long = System.currentTimeMillis()): Int {
        val key = normalizeLineKey(lineName)
        val rec = synchronized(lineLock) { lineRecords["${site.id}|$key"] } ?: return 0
        var score = 0
        val effectiveFails = if (rec.consecutiveFailures > 0 && nowMs - rec.lastFailedAt >= LINE_FAILURE_DECAY_MS) {
            rec.consecutiveFailures / 2
        } else {
            rec.consecutiveFailures
        }
        score -= when {
            effectiveFails >= 3 -> 140
            // 連敗兩次扣 100 分，確保即使滿額成功差額 (+25) 與延遲加分 (+10) 總分仍 <= -50 觸發降權
            effectiveFails == 2 -> 100
            effectiveFails == 1 -> 20
            else -> 0
        }
        score += ((rec.successCount - rec.failureCount) * 4).coerceIn(-25, 25)
        score += when {
            rec.avgLatencyMs in 1..2500 -> 10
            rec.avgLatencyMs > 6000 -> -10
            else -> 0
        }
        return score
    }

    private fun loadLineHealthFromPrefs() {
        val raw = prefs.getString(LINE_HEALTH_KEY, null) ?: return
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return
        synchronized(lineLock) {
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val siteId = obj.optString("siteId", "")
                val lineKey = obj.optString("lineKey", "")
                if (siteId.isEmpty() || lineKey.isEmpty()) continue
                lineRecords["$siteId|$lineKey"] = VodLineHealthRecord(
                    siteId = siteId,
                    lineKey = lineKey,
                    successCount = obj.optInt("successCount", 0),
                    failureCount = obj.optInt("failureCount", 0),
                    consecutiveFailures = obj.optInt("consecutiveFailures", 0),
                    avgLatencyMs = obj.optLong("avgLatencyMs", 0L),
                    lastSuccessAt = obj.optLong("lastSuccessAt", 0L),
                    lastFailedAt = obj.optLong("lastFailedAt", 0L),
                )
            }
        }
    }

    private fun persistLineHealthToPrefs() {
        val now = System.currentTimeMillis()
        if (now - lastLinePersistAtMs.get() < PERSIST_THROTTLE_MS) return
        lastLinePersistAtMs.set(now)
        persistExecutor.execute {
            val trimmed = synchronized(lineLock) {
                val sorted = lineRecords.values
                    .sortedByDescending { maxOf(it.lastSuccessAt, it.lastFailedAt) }
                    .take(MAX_LINE_RECORDS)
                if (lineRecords.size > MAX_LINE_RECORDS) {
                    val keepKeys = sorted.mapTo(HashSet()) { "${it.siteId}|${it.lineKey}" }
                    lineRecords.keys.retainAll(keepKeys)
                }
                sorted
            }
            val array = JSONArray()
            for (r in trimmed) {
                array.put(
                    JSONObject().apply {
                        put("siteId", r.siteId)
                        put("lineKey", r.lineKey)
                        put("successCount", r.successCount)
                        put("failureCount", r.failureCount)
                        put("consecutiveFailures", r.consecutiveFailures)
                        put("avgLatencyMs", r.avgLatencyMs)
                        put("lastSuccessAt", r.lastSuccessAt)
                        put("lastFailedAt", r.lastFailedAt)
                    }
                )
            }
            prefs.edit().putString(LINE_HEALTH_KEY, array.toString()).apply()
        }
    }
}
